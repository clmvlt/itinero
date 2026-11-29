package bzh.stackbzh.org.data;

import bzh.stackbzh.org.status.DataUpdateState;
import bzh.stackbzh.org.data.DataDownloadService.DownloadResult;
import bzh.stackbzh.org.data.DataDownloadService.RemoteInfo;
import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.notification.DiscordNotifier;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.status.StatusRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pipeline de mise a jour, sans reseau ni moteur reel : la regle importante est qu'un fichier ne passe pour « a jour »
 * qu'une fois sa nouvelle version EN SERVICE. Avant, la date de publication etait posee des le telechargement : un
 * graphe ou un index en echec n'etait plus jamais retente, et le compte rendu pouvait etre vert sur un index refuse.
 */
class DataUpdateServiceTest {

    private static final String OSM_URL = "https://example.invalid/france.osm.pbf";
    private static final String BAN_URL = "https://example.invalid/ban.csv.gz";
    private static final Instant OLD = Instant.parse("2026-09-01T04:00:00Z");
    private static final Instant PUBLISHED = Instant.parse("2026-09-08T04:00:00Z");

    @TempDir
    Path dir;

    private Path osm;
    private Path ban;
    private final DataDownloadService downloads = mock(DataDownloadService.class);
    private final RoutingEngine routing = mock(RoutingEngine.class);
    private final AddressSearchService search = mock(AddressSearchService.class);
    private final DiscordNotifier notifier = mock(DiscordNotifier.class);
    private final StatusRegistry status = new StatusRegistry();
    private final DataLock lock = new DataLock();
    private DataUpdateService service;

    @BeforeEach
    void setUp() throws IOException {
        osm = dir.resolve("france.osm.pbf");
        ban = dir.resolve("ban.csv.gz");
        for (Path file : new Path[]{osm, ban}) {
            Files.writeString(file, "ancienne version");
            Files.setLastModifiedTime(file, FileTime.from(OLD));
        }
        when(routing.isReady()).thenReturn(true);
        when(search.isReady()).thenReturn(true);
        when(downloads.head(OSM_URL)).thenReturn(remote(OSM_URL, OLD));
        when(downloads.head(BAN_URL)).thenReturn(remote(BAN_URL, OLD));
        service = new DataUpdateService(true, true, OSM_URL, osm.toString(), BAN_URL, ban.toString(), downloads,
                routing, search, status, notifier, lock);
    }

    private static RemoteInfo remote(String url, Instant lastModified) {
        return new RemoteInfo(url, url, lastModified, "\"etag\"", 100);
    }

    /** La prochaine version de {@code file} est publiee : le telechargement ecrit le fichier (mtime = maintenant). */
    private void newVersionPublished(String url, Path file) {
        when(downloads.head(url)).thenReturn(remote(url, PUBLISHED));
        when(downloads.download(eq(url), eq(file), anyBoolean())).thenAnswer(invocation -> {
            Files.writeString(file, "nouvelle version, plus longue");
            return new DownloadResult(file, Files.size(file), PUBLISHED, Duration.ofSeconds(3));
        });
    }

    @Test
    void nothingIsDownloadedWhenEverythingIsUpToDate() {
        service.run(UpdateTrigger.SCHEDULED);
        verify(downloads, never()).download(any(), any(), anyBoolean());
        assertEquals(DataUpdateState.UP_TO_DATE, status.lastDataUpdate().state());
        verify(notifier).notify(any(), any(), eq(DiscordNotifier.Level.INFO));
    }

    @Test
    void successfulRebuildStampsThePublicationDate() {
        newVersionPublished(BAN_URL, ban);
        service.run(UpdateTrigger.SCHEDULED);
        verify(downloads).download(BAN_URL, ban, false); // jamais tamponne par le telechargement lui-meme
        verify(search).reload();
        assertEquals(PUBLISHED, DataDownloadService.localVersion(ban));
        assertEquals(DataUpdateState.SUCCESS, status.lastDataUpdate().state());
    }

    @Test
    void refusedIndexIsAFailureAndTheFileWillBeRetried() {
        newVersionPublished(BAN_URL, ban);
        doThrow(new AddressSearchService.IndexBuildException("Index d'adresses non reconstruit",
                new IOException("colonne manquante : nom_voie"))).when(search).reload();

        service.run(UpdateTrigger.SCHEDULED);

        // Le geocoding reste pret (ancien index) : avant, ce cas etait rapporte « mis a jour ».
        assertEquals(DataUpdateState.PARTIAL, status.lastDataUpdate().state());
        assertTrue(status.lastDataUpdate().summary().contains("ancienne version conservee"),
                status.lastDataUpdate().summary());
        assertTrue(status.lastDataUpdate().summary().contains("nom_voie"), status.lastDataUpdate().summary());
        assertEquals(OLD, DataDownloadService.localVersion(ban), "le fichier garde la date de l'ancienne version");
        verify(notifier).notify(any(), any(), eq(DiscordNotifier.Level.WARNING));
    }

    @Test
    void unavailableGraphAfterReloadIsAFailure() {
        newVersionPublished(OSM_URL, osm);
        when(routing.isReady()).thenReturn(false);

        service.run(UpdateTrigger.SCHEDULED);

        assertEquals(DataUpdateState.PARTIAL, status.lastDataUpdate().state());
        assertTrue(status.lastDataUpdate().summary().contains("moteur indisponible"));
        assertEquals(OLD, DataDownloadService.localVersion(osm));
        verify(search, never()).rebuildPoiIndex();
    }

    @Test
    void poiFailureAfterASuccessfulGraphIsReportedNotSwallowed() {
        newVersionPublished(OSM_URL, osm);
        doThrow(new AddressSearchService.IndexBuildException("Index des points d'interet non reconstruit", null))
                .when(search).rebuildPoiIndex();

        service.run(UpdateTrigger.SCHEDULED);

        verify(routing).reload(true);
        assertEquals(DataUpdateState.PARTIAL, status.lastDataUpdate().state(), "orange : le graphe est a jour, pas les POI");
        assertEquals(PUBLISHED, DataDownloadService.localVersion(osm), "le graphe, couteux, n'est pas refait");
        verify(notifier).notify(any(), contains("points d'interet"), eq(DiscordNotifier.Level.WARNING));
    }

    @Test
    void updateIsSkippedWhileAnotherDataTaskHoldsTheLock() throws InterruptedException {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread init = new Thread(() -> {
            lock.tryAcquire("chargement initial des donnees");
            held.countDown();
            try {
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                lock.release();
            }
        });
        init.start();
        assertTrue(held.await(5, TimeUnit.SECONDS));

        service.run(UpdateTrigger.SCHEDULED);

        verify(downloads, never()).head(any());
        verify(notifier).notify(any(), contains("chargement initial"), eq(DiscordNotifier.Level.WARNING));
        done.countDown();
        init.join();
    }

    @Test
    void theStartupThreadReentersItsOwnLock() {
        // L'orchestrateur tient le verrou pendant l'initialisation puis enchaine sur la verification des mises a jour.
        assertTrue(lock.tryAcquire("chargement initial des donnees"));
        try {
            service.runOnStartup(null, null);
            assertEquals(DataUpdateState.UP_TO_DATE, status.lastDataUpdate().state());
            assertEquals("chargement initial des donnees", lock.holder());
        } finally {
            lock.release();
        }
        assertEquals(null, lock.holder());
    }

    @Test
    void unexpectedErrorIsRecordedEvenForErrors() {
        // Throwable : une OutOfMemoryError laissait l'etat RUNNING pour toujours.
        when(downloads.head(OSM_URL)).thenThrow(new StackOverflowError("simulee"));
        service.run(UpdateTrigger.SCHEDULED);
        assertEquals(DataUpdateState.FAILED, status.lastDataUpdate().state());
        assertTrue(!lock.isHeld(), "le verrou est rendu");
    }
}
