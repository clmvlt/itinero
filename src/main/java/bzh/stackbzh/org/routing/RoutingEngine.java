package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.common.DataPaths;
import bzh.stackbzh.org.common.Errors;
import bzh.stackbzh.org.status.ComponentState;
import bzh.stackbzh.org.status.StatusRegistry;
import com.graphhopper.GHRequest;
import com.graphhopper.GHResponse;
import com.graphhopper.GraphHopper;
import com.graphhopper.ResponsePath;
import com.graphhopper.config.CHProfile;
import com.graphhopper.config.Profile;
import com.graphhopper.routing.AlgorithmOptions;
import com.graphhopper.routing.RoutingAlgorithm;
import com.graphhopper.routing.RoutingAlgorithmFactorySimple;
import com.graphhopper.routing.ch.CHRoutingAlgorithmFactory;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.Subnetwork;
import com.graphhopper.routing.querygraph.QueryGraph;
import com.graphhopper.routing.util.DefaultSnapFilter;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.routing.util.TraversalMode;
import com.graphhopper.routing.weighting.Weighting;
import com.graphhopper.storage.BaseGraph;
import com.graphhopper.storage.RoutingCHGraph;
import com.graphhopper.storage.index.Snap;
import com.graphhopper.util.CustomModel;
import com.graphhopper.util.GHUtility;
import com.graphhopper.util.PMap;
import com.graphhopper.util.Parameters;
import com.graphhopper.util.PointList;
import com.graphhopper.util.exceptions.ConnectionNotFoundException;
import com.graphhopper.util.exceptions.PointNotFoundException;
import com.graphhopper.util.exceptions.PointOutOfBoundsException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Moteur de routing GraphHopper embarque.
 *
 * <p><b>Cycle de vie du graphe.</b> Le graphe en service est un {@link LoadedGraph} a compteur de references :
 * chaque operation le prend ({@link #withGraph}) puis le rend, et une mise a jour ({@link #reload}) ne le ferme
 * qu'une fois la derniere requete terminee. Avant, {@code reload()} fermait le graphe sous les requetes en cours
 * (une {@code /dispatch} de 60 s lancee juste avant la bascule hebdomadaire finissait en 500). Les lectures ne
 * prennent jamais le verrou des ecritures : une reconstruction de plusieurs minutes ne bloque aucun thread HTTP,
 * elle les fait repondre 503.</p>
 */
@Component
public class RoutingEngine {

    private static final Logger log = LoggerFactory.getLogger(RoutingEngine.class);
    public static final String COMPONENT = "Routing";

    /** Duree maximale d'attente des requetes en cours avant de supprimer le cache d'un graphe remplace. */
    private static final long DRAIN_TIMEOUT_SECONDS = 180;

    private final String osmFile;
    private final String graphCache;
    private final String profile;
    private final boolean useCh;
    private final double maxSnapDistanceMeters;
    private final StatusRegistry status;

    /** Serialise initialisation, rechargement et arret. Les operations de routage ne le prennent jamais. */
    private final Object lock = new Object();
    /** Graphe en service ; null = pas de donnees, construction en cours ou echec. */
    private volatile LoadedGraph current;

    @Autowired
    public RoutingEngine(RoutingProperties properties, StatusRegistry status) {
        this(properties.osmFile(), properties.graphCache(), properties.profile(), properties.useCh(),
                properties.maxSnapDistanceMeters(), status);
    }

    public RoutingEngine(String osmFile, String graphCache, String profile, boolean useCh,
                         double maxSnapDistanceMeters, StatusRegistry status) {
        this.osmFile = osmFile;
        this.graphCache = graphCache;
        this.profile = profile;
        this.useCh = useCh;
        this.maxSnapDistanceMeters = maxSnapDistanceMeters;
        this.status = status;
    }

    public void initialize() {
        synchronized (lock) {
            current = buildOrNull(false);
        }
    }

    /**
     * Reconstruit le graphe (mise a jour des donnees). Le routing repond 503 pendant la reconstruction : garder
     * l'ancien graphe en service doublerait la RAM (deux graphes France). L'ancien graphe n'est ferme qu'une fois
     * les requetes en cours terminees ; on les attend (borne {@value #DRAIN_TIMEOUT_SECONDS} s) avant de supprimer
     * son cache.
     */
    public void reload(boolean reimport) {
        synchronized (lock) {
            LoadedGraph old = current;
            current = null;
            if (old != null) {
                old.release();
                if (!old.awaitClosed(DRAIN_TIMEOUT_SECONDS)) {
                    log.warn("Des requetes utilisent encore l'ancien graphe apres {} s : il sera ferme a leur fin.",
                            DRAIN_TIMEOUT_SECONDS);
                }
            }
            if (reimport) {
                deleteDirectory(Path.of(graphCache));
            }
            current = buildOrNull(true);
        }
    }

    private LoadedGraph buildOrNull(boolean isReload) {
        Path osm = Path.of(osmFile);
        Path cache = Path.of(graphCache);
        boolean hasCache = DataPaths.isNonEmptyDirectory(cache);

        if (!Files.exists(osm) && !hasCache) {
            String msg = "Fichier OSM absent (" + osm + "). Voir data/README.md.";
            log.warn("Routing DESACTIVE : {}", msg);
            status.setComponent(COMPONENT, ComponentState.DISABLED, msg);
            return null;
        }
        try {
            String phase = hasCache && !isReload
                    ? "Chargement du graphe routier en RAM..."
                    : "Construction du graphe routier (peut prendre plusieurs minutes)...";
            log.info("GraphHopper : {}", phase);
            status.setComponent(COMPONENT, ComponentState.INITIALIZING, phase);

            GraphHopper gh = new GraphHopper();
            gh.setOSMFile(osmFile);
            gh.setGraphHopperLocation(graphCache);
            gh.setEncodedValuesString("car_access, car_average_speed");
            CustomModel customModel = GHUtility.loadCustomModelFromJar(profile + ".json");
            gh.setProfiles(new Profile(profile).setCustomModel(customModel));
            if (useCh) {
                gh.getCHPreparationHandler().setCHProfiles(new CHProfile(profile));
            }
            gh.importOrLoad();
            LoadedGraph graph = new LoadedGraph(gh, createSnapFilter(gh));

            status.setComponent(COMPONENT, ComponentState.READY, "Graphe routier pret (profil " + profile + ").");
            log.info("GraphHopper pret.");
            return graph;
        } catch (Exception e) {
            log.error("Echec de l'initialisation de GraphHopper : routing desactive.", e);
            status.setComponent(COMPONENT, ComponentState.ERROR, "Echec : " + Errors.describe(e));
            return null;
        }
    }

    public boolean isReady() {
        return current != null;
    }

    public String profileName() {
        return profile;
    }

    /** Taille du graphe charge (noeuds / aretes), ou null si le routing n'est pas pret. Sert au compte rendu de mise a jour. */
    public GraphStats graphStats() {
        try {
            return withGraph(g -> {
                BaseGraph graph = g.hopper().getBaseGraph();
                return new GraphStats(graph.getNodes(), graph.getEdges());
            });
        } catch (RuntimeException e) {
            return null;
        }
    }

    public Leg route(double fromLat, double fromLon, double toLat, double toLon) {
        ResponsePath path = bestPath(fromLat, fromLon, toLat, toLon, true);
        return new Leg(path.getDistance(), path.getTime() / 1000L, toGeometry(path.getPoints()));
    }

    /** Itineraire passant par tous les points dans l'ordre : distances et durees cumulees, trace continue. */
    public Leg routeThrough(List<double[]> waypoints) {
        double distance = 0;
        long duration = 0;
        List<double[]> geometry = new ArrayList<>();
        for (int i = 0; i + 1 < waypoints.size(); i++) {
            double[] from = waypoints.get(i);
            double[] to = waypoints.get(i + 1);
            Leg leg = route(from[0], from[1], to[0], to[1]);
            distance += leg.distanceMeters();
            duration += leg.durationSeconds();
            GeometryEncoder.appendSkippingJunction(geometry, leg.geometry());
        }
        return new Leg(distance, duration, geometry.toArray(new double[0][]));
    }

    public long travelTimeSeconds(double fromLat, double fromLon, double toLat, double toLon) {
        return travel(fromLat, fromLon, toLat, toLon).durationSeconds();
    }

    /** Duree ET distance d'un trajet, sans geometrie (le meme calcul fournit les deux : matrice des distances gratuite). */
    public Leg travel(double fromLat, double fromLon, double toLat, double toLon) {
        ResponsePath path = bestPath(fromLat, fromLon, toLat, toLon, false);
        return new Leg(path.getDistance(), path.getTime() / 1000L, new double[0][]);
    }

    /**
     * Matrices N x N des durees (s) et distances (m), calculees directement sur le graphe.
     *
     * <p>Avant, chaque case passait par {@code GraphHopper.route()} : chaque point etait rattache au reseau ~2N fois
     * (20 400 recherches spatiales pour 100 visites au lieu de 101) et un graphe de requete etait reconstruit par
     * case. Ici : un rattachement par point ({@code LocationIndex.findClosest}, meme filtre que le routage), UN
     * {@link QueryGraph} commun a toutes les cases (lu en parallele, jamais modifie), puis un algorithme
     * point-a-point par case (CH si active, Dijkstra bidirectionnel sinon). Les valeurs sont celles de
     * {@link #travel} (meme profil, memes rattachements) a la seconde pres : une arete portant plusieurs
     * rattachements est decoupee en plus d'aretes virtuelles que dans un calcul isole, et leurs millisecondes
     * s'arrondissent autrement (mesure sur l'Andorre : quelques cases sur 90 000).</p>
     *
     * @param pool executeur des lignes (dedie et borne : le pool commun est partage avec tout le processus)
     * @throws NoRouteException un point n'a aucune route a proximite, ou deux points ne sont relies par aucune route
     */
    public MatrixService.Matrix matrix(List<double[]> points, ForkJoinPool pool) {
        return withGraph(g -> {
            GraphHopper gh = g.hopper();
            int n = points.size();
            List<Snap> snaps = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                double[] p = points.get(i);
                // Meme refus que GraphHopper.route() (PointOutOfBoundsException) pour un point hors de l'emprise.
                if (!gh.getBaseGraph().getBounds().contains(p[0], p[1])) {
                    throw new NoRouteException("Aucun itineraire possible : point " + i + " (" + p[0] + ", " + p[1]
                            + ") hors de la zone couverte.");
                }
                Snap snap = gh.getLocationIndex().findClosest(p[0], p[1], g.snapFilter());
                if (snap == null || !snap.isValid()) {
                    throw new NoRouteException("Aucun itineraire possible : point " + i + " (" + p[0] + ", " + p[1]
                            + ") sans route a proximite.");
                }
                snaps.add(snap);
            }
            // Cree les noeuds virtuels des rattachements : apres cet appel, getClosestNode() designe ces noeuds.
            QueryGraph queryGraph = QueryGraph.create(gh.getBaseGraph(), snaps);
            int[] nodes = snaps.stream().mapToInt(Snap::getClosestNode).toArray();
            Supplier<RoutingAlgorithm> algorithms = algorithmFactory(gh, queryGraph);

            long[][] durations = new long[n][n];
            double[][] distances = new double[n][n];
            Runnable rows = () -> IntStream.range(0, n).parallel().forEach(i -> {
                for (int j = 0; j < n; j++) {
                    if (i == j || nodes[i] == nodes[j]) {
                        continue;
                    }
                    // Un algorithme GraphHopper ne sert qu'a un seul calcul.
                    com.graphhopper.routing.Path path = algorithms.get().calcPath(nodes[i], nodes[j]);
                    if (!path.isFound()) {
                        throw new NoRouteException("Aucun itineraire possible entre le point " + i
                                + " et le point " + j + ".");
                    }
                    durations[i][j] = path.getTime() / 1000L;
                    distances[i][j] = path.getDistance();
                }
            });
            try {
                pool.submit(rows).get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RoutingException("Calcul de matrice interrompu");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new RoutingException("Calcul de matrice impossible : " + Errors.describe(e.getCause()));
            }
            return new MatrixService.Matrix(durations, distances);
        });
    }

    /** Fabrique d'algorithmes point-a-point sur le graphe de requete : CH si prepare, sinon Dijkstra bidirectionnel. */
    private Supplier<RoutingAlgorithm> algorithmFactory(GraphHopper gh, QueryGraph queryGraph) {
        RoutingCHGraph ch = useCh ? gh.getCHGraphs().get(profile) : null;
        if (ch != null) {
            CHRoutingAlgorithmFactory factory = new CHRoutingAlgorithmFactory(ch, queryGraph);
            return () -> factory.createAlgo(new PMap());
        }
        Weighting weighting = queryGraph.wrapWeighting(gh.createWeighting(gh.getProfile(profile), new PMap()));
        AlgorithmOptions options = new AlgorithmOptions()
                .setAlgorithm(Parameters.Algorithms.DIJKSTRA_BI)
                .setTraversalMode(TraversalMode.NODE_BASED);
        RoutingAlgorithmFactorySimple factory = new RoutingAlgorithmFactorySimple();
        return () -> factory.createAlgo(queryGraph, weighting, options);
    }

    private ResponsePath bestPath(double fromLat, double fromLon, double toLat, double toLon, boolean withPoints) {
        return withGraph(g -> {
            GHRequest req = new GHRequest(fromLat, fromLon, toLat, toLon).setProfile(profile);
            // Les instructions de navigation ne sont jamais exposees : inutile de les calculer.
            req.putHint(Parameters.Routing.INSTRUCTIONS, false);
            req.putHint(Parameters.Routing.CALC_POINTS, withPoints);
            GHResponse rsp = g.hopper().route(req);
            if (rsp.hasErrors()) {
                throw toRoutingFailure(rsp.getErrors());
            }
            return rsp.getBest();
        });
    }

    /**
     * Un point en mer ou deux points sans route entre eux sont une limite de la REQUETE, pas une panne du service :
     * ces cas ne doivent pas ressembler a un 503, ni alerter l'exploitant.
     */
    private static RuntimeException toRoutingFailure(List<Throwable> errors) {
        boolean noRoute = errors.stream().anyMatch(e -> e instanceof PointNotFoundException
                || e instanceof PointOutOfBoundsException || e instanceof ConnectionNotFoundException);
        String detail = errors.stream().map(Throwable::getMessage).collect(Collectors.joining(" ; "));
        return noRoute
                ? new NoRouteException("Aucun itineraire possible : " + detail)
                : new RoutingException("Calcul d'itineraire impossible : " + detail);
    }

    public PointCheck checkPoint(double lat, double lon) {
        return withGraph(g -> {
            Snap snap = g.hopper().getLocationIndex().findClosest(lat, lon, g.snapFilter());
            if (snap == null || !snap.isValid()) {
                return new PointCheck(PointStatus.UNROUTABLE, Double.NaN);
            }
            double distance = snap.getQueryDistance();
            if (maxSnapDistanceMeters > 0 && distance > maxSnapDistanceMeters) {
                return new PointCheck(PointStatus.TOO_FAR, distance);
            }
            return new PointCheck(PointStatus.OK, distance);
        });
    }

    /** Meme filtre que le routage : un point rattache a un ilot deconnecte (sous-reseau) est refuse. */
    private EdgeFilter createSnapFilter(GraphHopper gh) {
        Weighting weighting = gh.createWeighting(gh.getProfile(profile), new PMap());
        BooleanEncodedValue inSubnetwork = gh.getEncodingManager().getBooleanEncodedValue(Subnetwork.key(profile));
        return new DefaultSnapFilter(weighting, inSubnetwork);
    }

    /**
     * Execute {@code work} sur le graphe en service, garde ouvert pendant tout l'appel meme si une mise a jour le
     * remplace entre-temps.
     *
     * @throws RoutingException si aucun graphe n'est charge (503)
     */
    <T> T withGraph(Function<LoadedGraph, T> work) {
        LoadedGraph graph = acquire();
        try {
            return work.apply(graph);
        } finally {
            graph.release();
        }
    }

    private LoadedGraph acquire() {
        while (true) {
            LoadedGraph graph = current;
            if (graph == null) {
                throw new RoutingException("Moteur de routing indisponible : "
                        + "fichier OSM manquant ou graphe non construit (voir data/README.md).");
            }
            if (graph.tryAcquire()) {
                return graph;
            }
            // Ce graphe est en cours de fermeture, `current` a donc deja change : on relit.
            Thread.onSpinWait();
        }
    }

    private static double[][] toGeometry(PointList points) {
        double[][] geometry = new double[points.size()][2];
        for (int i = 0; i < points.size(); i++) {
            geometry[i][0] = points.getLat(i);
            geometry[i][1] = points.getLon(i);
        }
        return geometry;
    }

    private static void deleteDirectory(Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("Impossible de supprimer {}", p, e);
                }
            });
        } catch (IOException e) {
            log.warn("Impossible de nettoyer le cache du graphe {}", dir, e);
        }
    }

    @PreDestroy
    public void close() {
        synchronized (lock) {
            LoadedGraph graph = current;
            current = null;
            if (graph != null) {
                graph.release();
            }
        }
    }

    /**
     * Un graphe charge, son filtre de rattachement, et un compteur de references : 1 pour le moteur tant que ce
     * graphe est en service, +1 par operation en cours. Le graphe est ferme quand le compteur tombe a 0.
     */
    static final class LoadedGraph {
        private final GraphHopper hopper;
        private final EdgeFilter snapFilter;
        private final AtomicInteger refs = new AtomicInteger(1);
        private final CountDownLatch closed = new CountDownLatch(1);

        LoadedGraph(GraphHopper hopper, EdgeFilter snapFilter) {
            this.hopper = hopper;
            this.snapFilter = snapFilter;
        }

        GraphHopper hopper() {
            return hopper;
        }

        EdgeFilter snapFilter() {
            return snapFilter;
        }

        boolean tryAcquire() {
            while (true) {
                int count = refs.get();
                if (count <= 0) {
                    return false;
                }
                if (refs.compareAndSet(count, count + 1)) {
                    return true;
                }
            }
        }

        void release() {
            if (refs.decrementAndGet() == 0) {
                try {
                    hopper.close();
                } finally {
                    closed.countDown();
                }
            }
        }

        boolean awaitClosed(long timeoutSeconds) {
            try {
                return closed.await(timeoutSeconds, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        boolean isClosed() {
            return closed.getCount() == 0;
        }
    }

    public record Leg(double distanceMeters, long durationSeconds, double[][] geometry) {
    }

    public record GraphStats(int nodes, int edges) {
    }

    public enum PointStatus {
        OK, TOO_FAR, UNROUTABLE
    }

    public record PointCheck(PointStatus status, double snapDistanceMeters) {
    }

    public static class RoutingException extends RuntimeException {
        public RoutingException(String message) {
            super(message);
        }
    }

    /** Le moteur fonctionne, mais aucun itineraire ne relie les points demandes. */
    public static class NoRouteException extends RuntimeException {
        public NoRouteException(String message) {
            super(message);
        }
    }
}
