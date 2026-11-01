package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.common.DataPaths;
import bzh.stackbzh.org.status.ComponentState;
import bzh.stackbzh.org.status.StatusRegistry;
import com.graphhopper.GHRequest;
import com.graphhopper.GHResponse;
import com.graphhopper.GraphHopper;
import com.graphhopper.ResponsePath;
import com.graphhopper.config.CHProfile;
import com.graphhopper.config.Profile;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.Subnetwork;
import com.graphhopper.routing.util.DefaultSnapFilter;
import com.graphhopper.routing.util.EdgeFilter;
import com.graphhopper.routing.weighting.Weighting;
import com.graphhopper.storage.BaseGraph;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
public class RoutingEngine {

    private static final Logger log = LoggerFactory.getLogger(RoutingEngine.class);
    public static final String COMPONENT = "Routing";

    private final String osmFile;
    private final String graphCache;
    private final String profile;
    private final boolean useCh;
    private final double maxSnapDistanceMeters;
    private final StatusRegistry status;

    private final Object lock = new Object();
    private volatile GraphHopper hopper;
    private volatile GraphHopper snapFilterHopper;
    private volatile EdgeFilter snapFilter;

    public RoutingEngine(
            @Value("${app.routing.osm-file}") String osmFile,
            @Value("${app.routing.graph-cache}") String graphCache,
            @Value("${app.routing.profile}") String profile,
            @Value("${app.routing.use-ch}") boolean useCh,
            @Value("${app.routing.max-snap-distance-meters:1000}") double maxSnapDistanceMeters,
            StatusRegistry status) {
        this.osmFile = osmFile;
        this.graphCache = graphCache;
        this.profile = profile;
        this.useCh = useCh;
        this.maxSnapDistanceMeters = maxSnapDistanceMeters;
        this.status = status;
    }

    public void initialize() {
        synchronized (lock) {
            this.hopper = buildOrNull(false);
        }
    }

    public void reload(boolean reimport) {
        synchronized (lock) {
            GraphHopper old = this.hopper;
            this.hopper = null;
            if (old != null) {
                old.close();
            }
            if (reimport) {
                deleteDirectory(Path.of(graphCache));
            }
            this.hopper = buildOrNull(true);
        }
    }

    private GraphHopper buildOrNull(boolean isReload) {
        Path osm = Path.of(osmFile);
        Path cache = Path.of(graphCache);
        boolean hasCache = DataPaths.isNonEmptyDirectory(cache);

        if (!Files.exists(osm) && !hasCache) {
            String msg = "Fichier OSM absent (" + osm.toAbsolutePath() + "). Voir data/README.md.";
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

            status.setComponent(COMPONENT, ComponentState.READY, "Graphe routier pret (profil " + profile + ").");
            log.info("GraphHopper pret.");
            return gh;
        } catch (Exception e) {
            log.error("Echec de l'initialisation de GraphHopper : routing desactive.", e);
            status.setComponent(COMPONENT, ComponentState.ERROR, "Echec : " + e.getMessage());
            return null;
        }
    }

    public boolean isReady() {
        return hopper != null;
    }

    public String profileName() {
        return profile;
    }

    /** Taille du graphe charge (noeuds / aretes), ou null si le routing n'est pas pret. Sert au compte rendu de mise a jour. */
    public GraphStats graphStats() {
        GraphHopper gh = hopper;
        if (gh == null) {
            return null;
        }
        try {
            BaseGraph graph = gh.getBaseGraph();
            return new GraphStats(graph.getNodes(), graph.getEdges());
        } catch (Exception e) {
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
        return bestPath(fromLat, fromLon, toLat, toLon, false).getTime() / 1000L;
    }

    private ResponsePath bestPath(double fromLat, double fromLon, double toLat, double toLon, boolean withPoints) {
        GraphHopper gh = ensureReady();
        GHRequest req = new GHRequest(fromLat, fromLon, toLat, toLon).setProfile(profile);
        // Les instructions de navigation ne sont jamais exposees : inutile de les calculer.
        req.putHint(Parameters.Routing.INSTRUCTIONS, false);
        req.putHint(Parameters.Routing.CALC_POINTS, withPoints);
        GHResponse rsp = gh.route(req);
        if (rsp.hasErrors()) {
            throw toRoutingFailure(rsp.getErrors());
        }
        return rsp.getBest();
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
        GraphHopper gh = ensureReady();
        Snap snap = gh.getLocationIndex().findClosest(lat, lon, snapFilter(gh));
        if (snap == null || !snap.isValid()) {
            return new PointCheck(PointStatus.UNROUTABLE, Double.NaN);
        }
        double distance = snap.getQueryDistance();
        if (maxSnapDistanceMeters > 0 && distance > maxSnapDistanceMeters) {
            return new PointCheck(PointStatus.TOO_FAR, distance);
        }
        return new PointCheck(PointStatus.OK, distance);
    }

    private EdgeFilter snapFilter(GraphHopper gh) {
        if (snapFilterHopper != gh) {
            synchronized (lock) {
                if (snapFilterHopper != gh) {
                    Weighting weighting = gh.createWeighting(gh.getProfile(profile), new PMap());
                    BooleanEncodedValue inSubnetwork =
                            gh.getEncodingManager().getBooleanEncodedValue(Subnetwork.key(profile));
                    snapFilter = new DefaultSnapFilter(weighting, inSubnetwork);
                    snapFilterHopper = gh;
                }
            }
        }
        return snapFilter;
    }

    private GraphHopper ensureReady() {
        GraphHopper gh = hopper;
        if (gh == null) {
            throw new RoutingException("Moteur de routing indisponible : "
                    + "fichier OSM manquant ou graphe non construit (voir data/README.md).");
        }
        return gh;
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
    void close() {
        if (hopper != null) {
            hopper.close();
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
