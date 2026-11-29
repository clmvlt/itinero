package bzh.stackbzh.org;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.geocoding.GeoKind;
import bzh.stackbzh.org.routing.MatrixService;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.status.StatusRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Mesures reproductibles des chemins chauds, HORS de la suite normale (tag {@code benchmark}, exclu par defaut) :
 * <pre>
 * mvn test -Dtest.excludedGroups= -Dgroups=benchmark -Dtest=PerformanceBenchmarkTest
 * </pre>
 * Les donnees de {@code data/} ne sont jamais modifiees : le graphe d'Andorre est construit dans un dossier
 * temporaire, et l'index d'adresses France est ouvert en lecture seule (sans fichier BAN : aucune reconstruction
 * possible). Chaque mesure est sautee si ses donnees sont absentes.
 */
@Tag("benchmark")
class PerformanceBenchmarkTest {

    private static final Path ANDORRA = Path.of("data/test-andorra.osm.pbf");
    private static final Path BAN = Path.of("data/adresses-france.csv.gz");
    /** Index propre au benchmark, construit au premier passage (~7 min) puis reutilise ; supprime par mvn clean. */
    private static final Path BENCH_INDEX = Path.of("target/bench-address-index");

    @TempDir
    Path dir;

    /**
     * Matrice : routage case par case ({@code travel}, l'ancien calcul) contre la matrice calculee sur le graphe
     * (un rattachement par point, un graphe de requete commun). Memes valeurs exigees.
     */
    @Test
    void matrix() {
        assumeTrue(Files.exists(ANDORRA), "extrait d'Andorre absent");
        RoutingEngine engine = new RoutingEngine(ANDORRA.toString(), dir.resolve("graph").toString(), "car", true,
                1000, new StatusRegistry());
        engine.initialize();
        assumeTrue(engine.isReady(), "graphe d'Andorre non construit");
        ForkJoinPool pool = new ForkJoinPool(Runtime.getRuntime().availableProcessors());
        try {
            for (int n : new int[]{50, 100, 300}) {
                List<double[]> points = andorraPoints(engine, n);
                // Echauffement (JIT, caches du graphe).
                engine.matrix(points.subList(0, 10), pool);

                long t0 = System.nanoTime();
                long[][] pairwise = new long[n][n];
                IntStream.range(0, n).parallel().forEach(i -> {
                    for (int j = 0; j < n; j++) {
                        if (i != j) {
                            double[] a = points.get(i);
                            double[] b = points.get(j);
                            pairwise[i][j] = engine.travel(a[0], a[1], b[0], b[1]).durationSeconds();
                        }
                    }
                });
                long pairwiseMs = (System.nanoTime() - t0) / 1_000_000;

                long t1 = System.nanoTime();
                MatrixService.Matrix matrix = engine.matrix(points, pool);
                long matrixMs = (System.nanoTime() - t1) / 1_000_000;

                int differing = 0;
                for (int i = 0; i < n; i++) {
                    for (int j = 0; j < n; j++) {
                        // A la seconde pres : un graphe de requete commun decoupe une arete portant plusieurs
                        // rattachements en plus d'aretes virtuelles, dont les millisecondes s'arrondissent autrement.
                        assertTrue(Math.abs(pairwise[i][j] - matrix.durations()[i][j]) <= 1, i + " -> " + j);
                        differing += pairwise[i][j] != matrix.durations()[i][j] ? 1 : 0;
                    }
                }
                System.out.printf(Locale.ROOT, "BENCH matrice %d points : case par case %d ms, matrice %d ms (x%.1f), "
                        + "%d cases a 1 s pres%n", n, pairwiseMs, matrixMs, (double) pairwiseMs / Math.max(1, matrixMs),
                        differing);
            }
        } finally {
            pool.shutdownNow();
            engine.close();
        }
    }

    /** Points aleatoires (graine fixe) rattachables au reseau d'Andorre. */
    private static List<double[]> andorraPoints(RoutingEngine engine, int n) {
        Random random = new Random(42);
        List<double[]> points = new ArrayList<>();
        while (points.size() < n) {
            double lat = 42.43 + random.nextDouble() * 0.20;
            double lon = 1.42 + random.nextDouble() * 0.30;
            if (engine.checkPoint(lat, lon).status() == RoutingEngine.PointStatus.OK) {
                points.add(new double[]{lat, lon});
            }
        }
        return points;
    }

    /**
     * Sequence de frappe typique sur l'index France : temps p50 / p95 par requete. L'index est construit depuis le
     * fichier BAN de {@code data/} (lu seulement) dans {@code target/}, jamais dans {@code data/address-index}.
     */
    @Test
    void geocodingTyping() throws Exception {
        assumeTrue(Files.exists(BAN), "fichier BAN absent");
        // Sans cache : chaque requete mesuree est un vrai calcul. Le cache est mesure a part, plus bas.
        AddressSearchService search = new AddressSearchService(BAN.toString(), BENCH_INDEX.toString(), false, 10000,
                dir.resolve("absent.osm.pbf").toString(), false, dir.resolve("poi").toString(), 1, 0,
                new StatusRegistry());
        long t = System.nanoTime();
        search.initialize();
        System.out.printf(Locale.ROOT, "BENCH index d'adresses pret en %d s (%d documents)%n",
                (System.nanoTime() - t) / 1_000_000_000L, search.documentCount());
        assumeTrue(search.isReady(), "index d'adresses non construit");
        try {
            String[] typing = {"r", "re", "ren", "renn", "renne", "rennes", "1", "12", "12 r", "12 ru", "12 rue",
                    "12 rue d", "12 rue du", "12 rue du b", "12 rue du bo", "12 rue du boc", "12 rue du bocage",
                    "12 rue du bocage r", "12 rue du bocage re", "carefour", "carrefour ren", "gare de lyon",
                    "boulangerie", "mairie de nantes", "8 rue du 8 mai 1945"};
            EnumSet<GeoKind> kinds = EnumSet.allOf(GeoKind.class);
            for (String q : typing) {
                search.search(q, 10, null, null, kinds); // echauffement
            }
            for (String mode : new String[]{"sans position", "avec position"}) {
                Double lat = mode.equals("sans position") ? null : 48.1173;
                Double lon = mode.equals("sans position") ? null : -1.6778;
                List<Long> micros = new ArrayList<>();
                for (int round = 0; round < 5; round++) {
                    for (String q : typing) {
                        // Variation infime de la position : chaque passage est un calcul complet, jamais une reponse
                        // deja calculee.
                        Double l = lat == null ? null : lat + round * 1e-7;
                        long t0 = System.nanoTime();
                        search.search(q, 10, l, lon, kinds);
                        micros.add((System.nanoTime() - t0) / 1000);
                    }
                }
                micros.sort(Long::compare);
                System.out.printf(Locale.ROOT, "BENCH geocoding %s : p50 %.1f ms, p95 %.1f ms, max %.1f ms (%d requetes)%n",
                        mode, micros.get(micros.size() / 2) / 1000.0, micros.get(micros.size() * 95 / 100) / 1000.0,
                        micros.get(micros.size() - 1) / 1000.0, micros.size());
            }
        } finally {
            search.close();
        }

        AddressSearchService cached = new AddressSearchService(BAN.toString(), BENCH_INDEX.toString(), false, 10000,
                dir.resolve("absent.osm.pbf").toString(), false, dir.resolve("poi").toString(), 1, 100_000,
                new StatusRegistry());
        cached.initialize();
        try {
            EnumSet<GeoKind> kinds = EnumSet.allOf(GeoKind.class);
            cached.search("ren", 10, null, null, kinds);
            long t0 = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                cached.search("ren", 10, null, null, kinds);
            }
            System.out.printf(Locale.ROOT, "BENCH geocoding reponse en cache : %.3f ms%n",
                    (System.nanoTime() - t0) / 1000 / 1000.0 / 1000);
        } finally {
            cached.close();
        }
    }
}
