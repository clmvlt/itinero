package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.status.StatusRegistry;
import com.graphhopper.GHRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Vrai GraphHopper sur une mini grille OSM : routage, rattachement, et cycle de vie pendant une mise a jour. */
class RoutingEngineTest {

    @TempDir
    Path dir;

    private RoutingEngine engine;
    private ExecutorService executor;

    @BeforeEach
    void setUp() throws Exception {
        Path osm = MiniOsm.write(dir);
        engine = new RoutingEngine(osm.toString(), dir.resolve("graph").toString(), "car", true, 1000,
                new StatusRegistry());
        engine.initialize();
        executor = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        engine.close();
    }

    @Test
    void routesAcrossTheGrid() {
        assertTrue(engine.isReady());
        double[] a = MiniOsm.node(0, 0);
        double[] b = MiniOsm.node(7, 7);
        RoutingEngine.Leg leg = engine.route(a[0], a[1], b[0], b[1]);
        // 7 pas en latitude (~3,9 km) + 7 en longitude (~2,6 km) au minimum.
        assertTrue(leg.distanceMeters() > 6000 && leg.distanceMeters() < 8000, "distance " + leg.distanceMeters());
        assertTrue(leg.durationSeconds() > 0);
        assertTrue(leg.geometry().length >= 2);
        assertEquals(leg.durationSeconds(), engine.travelTimeSeconds(a[0], a[1], b[0], b[1]));

        RoutingEngine.Leg through = engine.routeThrough(List.of(a, MiniOsm.node(0, 7), b));
        assertTrue(through.distanceMeters() >= leg.distanceMeters() - 1);
    }

    @Test
    void classifiesPointsByDistanceToTheNetwork() {
        double[] onRoad = MiniOsm.node(3, 3);
        assertEquals(RoutingEngine.PointStatus.OK, engine.checkPoint(onRoad[0], onRoad[1]).status());
        // ~2,2 km au nord de la grille : rattachable mais au-dela du seuil de 1000 m.
        RoutingEngine.PointCheck far = engine.checkPoint(MiniOsm.LAT0 + 7 * MiniOsm.STEP + 0.02, MiniOsm.LON0);
        assertEquals(RoutingEngine.PointStatus.TOO_FAR, far.status());
        assertTrue(far.snapDistanceMeters() > 1000);
    }

    @Test
    void graphStaysOpenForInFlightRequestsDuringReload() throws Exception {
        double[] a = MiniOsm.node(0, 0);
        double[] b = MiniOsm.node(5, 6);
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);

        Future<Long> inFlight = executor.submit(() -> engine.withGraph(g -> {
            inside.countDown();
            try {
                proceed.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            // Le graphe a ete retire du service pendant l'attente : il doit rester utilisable jusqu'au bout.
            return g.hopper().route(new GHRequest(a[0], a[1], b[0], b[1]).setProfile("car")).getBest().getTime();
        }));
        assertTrue(inside.await(10, TimeUnit.SECONDS));

        Future<?> reload = executor.submit(() -> engine.reload(false));
        Thread.sleep(300);
        assertFalse(reload.isDone(), "le rechargement attend la fin des requetes en cours");
        assertFalse(engine.isReady(), "pendant la reconstruction, le routing repond 503");
        assertThrows(RoutingEngine.RoutingException.class, () -> engine.travelTimeSeconds(a[0], a[1], b[0], b[1]));

        proceed.countDown();
        assertTrue(inFlight.get(10, TimeUnit.SECONDS) > 0);
        reload.get(30, TimeUnit.SECONDS);
        assertTrue(engine.isReady());
        assertTrue(engine.travelTimeSeconds(a[0], a[1], b[0], b[1]) > 0);
    }

    @Test
    void concurrentRequestsDuringReimportOnlySeeUnavailability() throws Exception {
        double[] a = MiniOsm.node(1, 1);
        double[] b = MiniOsm.node(6, 2);
        CountDownLatch stop = new CountDownLatch(1);
        List<Future<Integer>> workers = List.of(executor.submit(() -> hammer(a, b, stop)),
                executor.submit(() -> hammer(a, b, stop)));
        Thread.sleep(100);
        engine.reload(true);
        Thread.sleep(100);
        stop.countDown();
        for (Future<Integer> worker : workers) {
            assertTrue(worker.get(30, TimeUnit.SECONDS) > 0, "des requetes ont abouti");
        }
        assertTrue(engine.isReady());
    }

    @Test
    void matrixMatchesPairwiseRoutingWithContractionHierarchies() {
        assertMatrixMatchesPairwiseRouting(engine);
    }

    @Test
    void matrixMatchesPairwiseRoutingWithoutContractionHierarchies() throws Exception {
        Path osm = MiniOsm.write(java.nio.file.Files.createDirectories(dir.resolve("noch")));
        RoutingEngine flexible = new RoutingEngine(osm.toString(), dir.resolve("noch-graph").toString(), "car", false,
                1000, new StatusRegistry());
        flexible.initialize();
        try {
            assertMatrixMatchesPairwiseRouting(flexible);
        } finally {
            flexible.close();
        }
    }

    /**
     * La matrice calculee directement sur le graphe (un rattachement par point, un graphe de requete commun, cases
     * en parallele) doit donner EXACTEMENT les valeurs du routage case par case qu'elle remplace.
     */
    private static void assertMatrixMatchesPairwiseRouting(RoutingEngine routing) {
        // Points pas exactement sur les intersections : les rattachements tombent au milieu des aretes.
        List<double[]> points = List.of(MiniOsm.node(0, 0), MiniOsm.node(7, 7), new double[]{48.1012, -1.6893},
                new double[]{48.1231, -1.6812}, MiniOsm.node(3, 5), MiniOsm.node(3, 5), new double[]{48.1102, -1.6704});
        ForkJoinPool pool = new ForkJoinPool(3);
        try {
            MatrixService.Matrix matrix = routing.matrix(points, pool);
            for (int i = 0; i < points.size(); i++) {
                for (int j = 0; j < points.size(); j++) {
                    double[] a = points.get(i);
                    double[] b = points.get(j);
                    if (i == j) {
                        assertEquals(0, matrix.durations()[i][j]);
                        continue;
                    }
                    RoutingEngine.Leg leg = routing.travel(a[0], a[1], b[0], b[1]);
                    assertEquals(leg.durationSeconds(), matrix.durations()[i][j], "duree " + i + " -> " + j);
                    assertEquals(leg.distanceMeters(), matrix.distances()[i][j], 0.01, "distance " + i + " -> " + j);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void matrixRejectsAPointWithoutRoadAsNoRoute() {
        ForkJoinPool pool = new ForkJoinPool(2);
        try {
            // En plein ocean, loin de la grille : aucun rattachement possible.
            List<double[]> points = List.of(MiniOsm.node(0, 0), new double[]{10.0, -40.0});
            assertThrows(RoutingEngine.NoRouteException.class, () -> engine.matrix(points, pool));
        } finally {
            pool.shutdownNow();
        }
    }

    /** Route en boucle ; seule l'indisponibilite (503) est toleree, toute autre exception fait echouer le test. */
    private int hammer(double[] a, double[] b, CountDownLatch stop) {
        int ok = 0;
        while (stop.getCount() > 0) {
            try {
                engine.travelTimeSeconds(a[0], a[1], b[0], b[1]);
                ok++;
            } catch (RoutingEngine.RoutingException unavailable) {
                Thread.onSpinWait();
            }
        }
        return ok;
    }
}
