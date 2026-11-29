package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.status.ComponentState;
import bzh.stackbzh.org.status.StatusRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Un fichier source anormal ne doit jamais remplacer un index valide : avant, un CSV BAN au format change produisait
 * un index vide publie a la place du bon (composant « pret », recherche en 503 jusqu'a la mise a jour suivante).
 */
class IndexRobustnessTest {

    private static final Set<GeoKind> ALL = EnumSet.allOf(GeoKind.class);
    private static final String HEADER = "id;numero;rep;nom_voie;code_postal;code_insee;nom_commune;nom_ancienne_commune;lon;lat;nom_ld";

    @TempDir
    Path dir;

    private Path ban;
    private StatusRegistry status;
    private AddressSearchService service;

    @BeforeEach
    void setUp() throws IOException {
        ban = dir.resolve("ban.csv.gz");
        writeBan(HEADER, rows(10));
        status = new StatusRegistry();
        service = new AddressSearchService(ban.toString(), dir.resolve("addresses").toString(), false, 10000,
                dir.resolve("absent.osm").toString(), false, dir.resolve("pois").toString(), 1, status);
        service.initialize();
        assertEquals(10, service.documentCount());
    }

    @AfterEach
    void tearDown() throws IOException {
        service.close();
    }

    @Test
    void renamedColumnKeepsThePreviousIndex() throws IOException {
        writeBan(HEADER.replace("nom_voie", "voie"), rows(10));
        AddressSearchService.IndexBuildException error = assertThrows(AddressSearchService.IndexBuildException.class,
                service::reload, "l'appelant doit savoir que la nouvelle version n'est pas en service");
        assertTrue(error.getMessage().contains("colonne"), error.getMessage());
        assertEquals(10, service.documentCount(), "l'index precedent reste en service");
        assertFalse(service.search("rue numero 3", 5, null, null, ALL).isEmpty());
        assertEquals(ComponentState.READY, componentState());
        assertTrue(componentDetail().contains("ancienne version conservee"), componentDetail());
        assertTrue(componentDetail().contains("colonne"), componentDetail());
    }

    @Test
    void emptySourceKeepsThePreviousIndex() throws IOException {
        writeBan(HEADER, "");
        assertThrows(AddressSearchService.IndexBuildException.class, service::reload);
        assertEquals(10, service.documentCount());
    }

    @Test
    void sharpDropKeepsThePreviousIndex() throws IOException {
        writeBan(HEADER, rows(5));
        assertThrows(AddressSearchService.IndexBuildException.class, service::reload);
        assertEquals(10, service.documentCount(), "-50 % : fichier tronque ou anormal, refuse");

        writeBan(HEADER, rows(9));
        service.reload();
        assertEquals(9, service.documentCount(), "-10 % : variation normale, acceptee");
    }

    @Test
    void truncatedGzipKeepsThePreviousIndex() throws IOException {
        writeBan(HEADER, rows(50));
        byte[] full = Files.readAllBytes(ban);
        Files.write(ban, java.util.Arrays.copyOf(full, full.length / 2));
        assertThrows(AddressSearchService.IndexBuildException.class, service::reload);
        assertEquals(10, service.documentCount());
    }

    @Test
    void invalidCoordinatesAreSkippedInsteadOfFailingTheWholeBuild() throws IOException {
        writeBan(HEADER, rows(10)
                + "x1;1;;Rue Perdue;35000;35238;Rennes;;NaN;48.1;\n"
                + "x2;2;;Rue Perdue;35000;35238;Rennes;;-1.6;95;\n"
                + "x3;3;;Rue Perdue;35000;35238;Rennes;;abc;48.1;\n");
        service.reload();
        assertEquals(10, service.documentCount());
        assertTrue(service.search("rue perdue", 5, null, null, ALL).stream()
                .noneMatch(r -> r.label().contains("Perdue")), "aucune ligne invalide indexee");
    }

    @Test
    void closeDoesNotWaitForTheBuildLockForever() throws Exception {
        // Avant : close() attendait la fin d'une indexation (5 a 7 min en production) sur le verrou de construction.
        java.util.concurrent.CountDownLatch inBuild = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.lang.reflect.Field lockField = AddressSearchService.class.getDeclaredField("buildLock");
        lockField.setAccessible(true);
        java.util.concurrent.locks.ReentrantLock lock = (java.util.concurrent.locks.ReentrantLock) lockField.get(service);
        Thread builder = new Thread(() -> {
            lock.lock();
            try {
                inBuild.countDown();
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                lock.unlock();
            }
        });
        builder.start();
        inBuild.await();
        long start = System.nanoTime();
        Thread closer = new Thread(() -> {
            try {
                service.close();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        closer.start();
        Thread.sleep(200);
        // Les recherches cessent aussitot (vue retiree), sans attendre la construction.
        assertEquals(-1, service.documentCount());
        release.countDown();
        closer.join(5000);
        builder.join(5000);
        assertFalse(closer.isAlive());
        assertTrue(System.nanoTime() - start < java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
    }

    @Test
    void parseCoordinateRejectsNonFiniteAndOutOfRangeValues() {
        assertEquals(48.1, BanIndexBuilder.parseCoordinate("48.1", 90));
        assertNull(BanIndexBuilder.parseCoordinate("NaN", 90));
        assertNull(BanIndexBuilder.parseCoordinate("Infinity", 90));
        assertNull(BanIndexBuilder.parseCoordinate("91", 90));
        assertNull(BanIndexBuilder.parseCoordinate("", 90));
    }

    @Test
    void guardRules() {
        assertThrows(IOException.class, () -> IndexGuard.checkBeforeCommit("adresses", 0, 0));
        assertThrows(IOException.class, () -> IndexGuard.checkBeforeCommit("adresses", 79, 100));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> IndexGuard.checkBeforeCommit("adresses", 80, 100));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> IndexGuard.checkBeforeCommit("adresses", 5, 0));
    }

    private ComponentState componentState() {
        return component().state();
    }

    private String componentDetail() {
        return component().detail();
    }

    private StatusRegistry.ComponentInfo component() {
        return status.components().stream().filter(c -> c.name().equals(AddressSearchService.COMPONENT))
                .findFirst().orElseThrow();
    }

    /** {@code n} adresses numerotees de la meme voie, a Rennes. */
    private static String rows(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            sb.append("r").append(i).append(';').append(i).append(";;Rue Numero ").append(i % 3)
                    .append(";35000;35238;Rennes;;-1.68;48.11;\n");
        }
        return sb.toString();
    }

    private void writeBan(String header, String rows) throws IOException {
        try (Writer out = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(ban)), StandardCharsets.UTF_8)) {
            out.write(header + "\n" + rows);
        }
    }
}
