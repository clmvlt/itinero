package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.common.InvalidRequestException;
import ai.timefold.solver.core.api.solver.SolverConfigOverride;
import ai.timefold.solver.core.api.solver.SolverJob;
import ai.timefold.solver.core.api.solver.SolverJobBuilder;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import bzh.stackbzh.org.notification.DiscordNotifier;
import bzh.stackbzh.org.optimization.domain.Location;
import bzh.stackbzh.org.optimization.domain.StopType;
import bzh.stackbzh.org.optimization.domain.Vehicle;
import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import bzh.stackbzh.org.optimization.domain.Visit;
import bzh.stackbzh.org.optimization.dto.DispatchRequest;
import bzh.stackbzh.org.optimization.dto.DispatchResponse;
import bzh.stackbzh.org.optimization.dto.OptimizeRequest;
import bzh.stackbzh.org.optimization.dto.OptimizeResponse;
import bzh.stackbzh.org.optimization.dto.ShipmentDto;
import bzh.stackbzh.org.optimization.dto.SkipReason;
import bzh.stackbzh.org.optimization.dto.TimeWindowStatus;
import bzh.stackbzh.org.optimization.dto.VisitDto;
import bzh.stackbzh.org.routing.GeometryEncoder;
import bzh.stackbzh.org.routing.MatrixService;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.routing.dto.Coordinate;
import bzh.stackbzh.org.routing.dto.GeometryFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.ExecutionException;
import java.util.stream.IntStream;

/**
 * Deux modes partagent le meme pipeline (verification des points, matrice de temps, solveur, reponse enrichie) :
 * <ul>
 *   <li>{@link #optimize(OptimizeRequest)} : ordre de passage optimal, objectif = temps total minimal
 *   (avec plusieurs vehicules sans capacite, tout finit sur un seul vehicule) ; temps de resolution =
 *   {@code timefold.solver.termination.spent-limit}.</li>
 *   <li>{@link #dispatch(DispatchRequest)} : repartition de N points en K tournees EQUILIBREES en duree
 *   (vehicules {@code balanceDuration = true} -> contrainte souple {@code balanceTourDurations}) ; temps de
 *   resolution choisi par requete ({@code maxSolvingSeconds}, borne par la config), applique via
 *   {@link SolverConfigOverride} sans toucher a la configuration globale du {@link SolverManager}.</li>
 * </ul>
 *
 * <p>Les deux acceptent, en plus des arrets simples {@code visits}, des MISSIONS APPAIREES
 * {@code shipments} (chargement -> enlevement). Chaque mission est aplatie en un ou deux points
 * ({@code toSpecs}) dont les {@code Visit} sont relies entre eux : les contraintes dures du solveur
 * garantissent alors meme vehicule et chargement en premier. Une mission dont une extremite n'est pas
 * rattachable au reseau routier est ecartee EN ENTIER (motif {@code PAIRED_POINT_SKIPPED}). Sans
 * {@code shipments}, le comportement est strictement celui d'avant, y compris le budget de resolution.
 */
@Service
public class OptimizationService {

    private static final Logger log = LoggerFactory.getLogger(OptimizationService.class);

    /** Plancher de l'arret anticipe d'un job a budget surcharge (cf. {@link #unimprovedLimit}). */
    static final long MIN_UNIMPROVED_SECONDS = 2;
    private static final int UNLIMITED_CAPACITY = Integer.MAX_VALUE / 2;

    private final MatrixService matrixService;
    private final RoutingEngine routingEngine;
    private final SolverManager<VehicleRoutePlan> solverManager;
    private final DiscordNotifier notifier;
    /** Attente max (s) par defaut devant une fenetre horaire ; <= 0 = illimitee. */
    private final int defaultMaxWaitingSeconds;
    /** /dispatch : temps de resolution (s) par defaut et plafond. */
    private final int dispatchDefaultSolvingSeconds;
    private final int dispatchMaxSolvingSeconds;
    /** /optimize avec missions appairees : temps de resolution (s) par defaut et plafond. */
    private final int shipmentsDefaultSolvingSeconds;
    private final int shipmentsMaxSolvingSeconds;
    /**
     * Fuseau des heures echangees ({@code departureTime}, fenetres horaires, heures de la reponse, toutes en
     * {@code LocalDateTime} sans offset). Sert a la valeur par defaut de {@code departureTime} (avant : fuseau de
     * la JVM, donc decalage de 1 a 2 h sur un serveur en UTC) et aux durees qui traversent un changement d'heure.
     */
    private final ZoneId zone;

    public OptimizationService(MatrixService matrixService,
                               RoutingEngine routingEngine,
                               SolverManager<VehicleRoutePlan> solverManager,
                               DiscordNotifier notifier,
                               @Value("${app.optimization.max-waiting-seconds:3600}") int defaultMaxWaitingSeconds,
                               @Value("${app.optimization.dispatch.default-solving-seconds:10}") int dispatchDefaultSolvingSeconds,
                               @Value("${app.optimization.dispatch.max-solving-seconds:60}") int dispatchMaxSolvingSeconds,
                               @Value("${app.optimization.shipments.default-solving-seconds:5}") int shipmentsDefaultSolvingSeconds,
                               @Value("${app.optimization.shipments.max-solving-seconds:60}") int shipmentsMaxSolvingSeconds,
                               @Value("${app.optimization.zone:Europe/Paris}") String zone) {
        this.matrixService = matrixService;
        this.routingEngine = routingEngine;
        this.solverManager = solverManager;
        this.notifier = notifier;
        this.defaultMaxWaitingSeconds = defaultMaxWaitingSeconds;
        this.dispatchDefaultSolvingSeconds = Math.max(1, dispatchDefaultSolvingSeconds);
        this.dispatchMaxSolvingSeconds = Math.max(this.dispatchDefaultSolvingSeconds, dispatchMaxSolvingSeconds);
        this.shipmentsDefaultSolvingSeconds = Math.max(1, shipmentsDefaultSolvingSeconds);
        this.shipmentsMaxSolvingSeconds = Math.max(this.shipmentsDefaultSolvingSeconds, shipmentsMaxSolvingSeconds);
        this.zone = ZoneId.of(zone);
    }

    // ------------------------------------------------------------------ /optimize

    public OptimizeResponse optimize(OptimizeRequest request) {
        List<VisitSpec> specs = toSpecs(request.resolvedVisits(), request.resolvedShipments());
        // Sans mission appairee et sans budget demande, on garde la terminaison globale du serveur :
        // le comportement des requetes historiques est inchange, a la seconde pres.
        Integer solvingSeconds = resolveOptimizeSolvingSeconds(request.maxSolvingSeconds(),
                hasPairedShipment(request.resolvedShipments()));
        Prepared p = prepare(request.depot(), specs, request.departureTime(), request.maxWaitingSeconds());
        if (p.visits().isEmpty()) {
            return new OptimizeResponse("n/a", true, 0, 0, 0, p.maxWaiting(), solvingSeconds, 0, 0, 0,
                    new ArrayList<>(), p.skipped());
        }
        VehicleRoutePlan problem = buildProblem(p, request.resolvedVehicleCount(), request.vehicleCapacity(), false);
        long t0 = System.nanoTime();
        VehicleRoutePlan solution = solve(problem,
                solvingSeconds == null ? null : Duration.ofSeconds(solvingSeconds));
        long solvingMillis = (System.nanoTime() - t0) / 1_000_000;
        Routes r = buildRoutes(solution, p, request.resolvedGeometryFormat());
        return new OptimizeResponse(r.score(), r.feasible(), r.violations(), r.pairingViolations(),
                r.capacityViolations(), p.maxWaiting(), solvingSeconds, solvingMillis, r.totalDriving(),
                r.totalDistance(), r.routes(), p.skipped());
    }

    // ------------------------------------------------------------------ /dispatch

    public DispatchResponse dispatch(DispatchRequest request) {
        int solvingSeconds = resolveSolvingSeconds(request.maxSolvingSeconds());
        int vehicleCount = request.vehicleCount();
        List<VisitSpec> specs = toSpecs(request.resolvedVisits(), request.resolvedShipments());
        Prepared p = prepare(request.depot(), specs, request.departureTime(), request.maxWaitingSeconds());
        if (p.visits().isEmpty()) {
            return new DispatchResponse("n/a", true, 0, 0, 0, p.maxWaiting(), solvingSeconds, 0, vehicleCount, 0, 0,
                    0, 0, new DispatchResponse.BalanceDto(0, 0, 0, 0), new ArrayList<>(), p.skipped());
        }
        VehicleRoutePlan problem = buildProblem(p, vehicleCount, request.vehicleCapacity(), true);
        long t0 = System.nanoTime();
        VehicleRoutePlan solution = solve(problem, Duration.ofSeconds(solvingSeconds));
        long solvingMillis = (System.nanoTime() - t0) / 1_000_000;
        log.info("Dispatch : {} visites reparties en {} tournees en {} ms (budget {} s), score {}",
                p.visits().size(), vehicleCount, solvingMillis, solvingSeconds, solution.getScore());
        Routes r = buildRoutes(solution, p, request.resolvedGeometryFormat());

        long longest = 0;
        long shortest = Long.MAX_VALUE;
        long sumUsed = 0;
        long totalDuration = 0;
        int used = 0;
        for (OptimizeResponse.RouteDto route : r.routes()) {
            totalDuration += route.durationSeconds();
            if (route.stops().isEmpty()) {
                continue;
            }
            used++;
            sumUsed += route.durationSeconds();
            longest = Math.max(longest, route.durationSeconds());
            shortest = Math.min(shortest, route.durationSeconds());
        }
        DispatchResponse.BalanceDto balance = used == 0
                ? new DispatchResponse.BalanceDto(0, 0, 0, 0)
                : new DispatchResponse.BalanceDto(longest, shortest, Math.round((double) sumUsed / used), longest - shortest);

        return new DispatchResponse(r.score(), r.feasible(), r.violations(), r.pairingViolations(),
                r.capacityViolations(), p.maxWaiting(), solvingSeconds, solvingMillis, vehicleCount, used,
                r.totalDriving(), r.totalDistance(), totalDuration, balance, r.routes(), p.skipped());
    }

    /** Budget de resolution effectif de /dispatch : requete sinon defaut serveur, plafonne par la config. */
    int resolveSolvingSeconds(Integer requested) {
        return resolveSolvingSeconds(requested, dispatchDefaultSolvingSeconds, dispatchMaxSolvingSeconds);
    }

    /**
     * Budget de resolution de /optimize. {@code null} = terminaison globale du serveur
     * ({@code timefold.solver.termination.spent-limit}), c'est-a-dire le comportement historique : c'est le cas
     * d'une tournee sans mission appairee dont la requete ne demande pas de budget particulier. Des qu'il y a
     * des missions, le probleme est plus difficile (l'heuristique de construction ignore la precedence, le
     * solveur doit d'abord la reparer) et un budget plus long est applique.
     */
    Integer resolveOptimizeSolvingSeconds(Integer requested, boolean hasPairedShipments) {
        if (requested == null && !hasPairedShipments) {
            return null;
        }
        return resolveSolvingSeconds(requested, shipmentsDefaultSolvingSeconds, shipmentsMaxSolvingSeconds);
    }

    private static int resolveSolvingSeconds(Integer requested, int defaultSeconds, int maxSeconds) {
        int v = requested != null ? requested : defaultSeconds;
        return Math.max(1, Math.min(v, maxSeconds));
    }

    // ------------------------------------------------------------------ pipeline commun

    /** Donnees preparees avant resolution : depot, visites routables, visites ecartees, origine des temps. */
    private record Prepared(Location depot, List<Visit> visits, Map<String, VisitDto> dtoById,
                            List<OptimizeResponse.SkippedVisitDto> skipped,
                            LocalDateTime departureTime, Integer maxWaiting) {
    }

    /** Sortie commune de la construction des tournees. */
    private record Routes(String score, boolean feasible, int violations, int pairingViolations,
                          int capacityViolations, long totalDriving, double totalDistance,
                          List<OptimizeResponse.RouteDto> routes) {
    }

    /**
     * Un point a visiter avant verification : son identifiant definitif, son DTO, et son appairage eventuel
     * ({@code shipmentId} / {@code stopType} / identifiant de l'autre extremite, tous null pour un arret simple).
     */
    record VisitSpec(String id, VisitDto dto, String shipmentId, StopType stopType, String pairedId) {
    }

    /**
     * Aplatit les arrets simples et les missions appairees en une seule liste de points, en attribuant les
     * identifiants definitifs (ceux fournis, sinon auto-generes) et en reliant les deux extremites d'une mission.
     * Une mission a une seule extremite ne cree qu'un point, sans appairage : l'autre bout est le depot, qui
     * encadre deja la tournee.
     */
    static List<VisitSpec> toSpecs(List<VisitDto> visitDtos, List<ShipmentDto> shipmentDtos) {
        // Identifiants fournis par le client : un identifiant genere ne doit jamais en heurter un (avant, une
        // visite nommee "v1" suivie d'une visite sans identifiant donnait un 400 « duplique » incomprehensible).
        Set<String> taken = new HashSet<>();
        for (VisitDto dto : visitDtos) {
            addIfPresent(taken, dto.id());
        }
        for (ShipmentDto shipment : shipmentDtos) {
            addIfPresent(taken, shipment.id());
            if (shipment.pickup() != null) {
                addIfPresent(taken, shipment.pickup().id());
            }
            if (shipment.delivery() != null) {
                addIfPresent(taken, shipment.delivery().id());
            }
        }
        List<VisitSpec> specs = new ArrayList<>();
        int idx = 0;
        for (VisitDto dto : visitDtos) {
            specs.add(new VisitSpec(dto.id() != null ? dto.id() : generateId("v" + idx, taken), dto, null, null, null));
            idx++;
        }
        int shipmentIdx = 0;
        for (ShipmentDto shipment : shipmentDtos) {
            String shipmentId = shipment.id() != null ? shipment.id() : generateId("s" + shipmentIdx, taken);
            shipmentIdx++;
            String pickupId = endpointId(shipment.pickup(), shipmentId, "pickup", taken);
            String deliveryId = endpointId(shipment.delivery(), shipmentId, "delivery", taken);
            if (shipment.pickup() != null) {
                specs.add(new VisitSpec(pickupId, shipment.pickup(), shipmentId, StopType.PICKUP, deliveryId));
            }
            if (shipment.delivery() != null) {
                specs.add(new VisitSpec(deliveryId, shipment.delivery(), shipmentId, StopType.DELIVERY, pickupId));
            }
        }
        checkUniqueIds(specs);
        return specs;
    }

    private static String endpointId(VisitDto endpoint, String shipmentId, String suffix, Set<String> taken) {
        if (endpoint == null) {
            return null;
        }
        return endpoint.id() != null ? endpoint.id() : generateId(shipmentId + "-" + suffix, taken);
    }

    private static void addIfPresent(Set<String> ids, String id) {
        if (id != null) {
            ids.add(id);
        }
    }

    /** {@code base}, ou {@code base~2}, {@code base~3}... si deja pris ; l'identifiant retenu est reserve. */
    private static String generateId(String base, Set<String> taken) {
        String id = base;
        for (int n = 2; !taken.add(id); n++) {
            id = base + "~" + n;
        }
        return id;
    }

    /**
     * Les missions sont reliees PAR IDENTIFIANT et la matrice des temps est indexee par identifiant de
     * location : un doublon relierait la mauvaise extremite et fausserait silencieusement les temps de trajet,
     * mission ou pas (constate : une tournee renvoyee 200 avec une distance fausse de 25 %).
     */
    private static void checkUniqueIds(List<VisitSpec> specs) {
        Set<String> seen = new HashSet<>();
        for (VisitSpec spec : specs) {
            if (!seen.add(spec.id())) {
                throw new InvalidRequestException("Identifiant de point duplique : '" + spec.id()
                        + "'. Chaque visite et chaque extremite de mission doit avoir un identifiant unique.");
            }
        }
    }

    /** true si au moins une mission a REELLEMENT deux extremites (donc impose un ordre au solveur). */
    private static boolean hasPairedShipment(List<ShipmentDto> shipments) {
        return shipments.stream().anyMatch(ShipmentDto::isPaired);
    }

    private Prepared prepare(Coordinate depotCoord, List<VisitSpec> specs,
                             LocalDateTime requestedDeparture, Integer requestedMaxWaiting) {
        RoutingEngine.PointCheck depotCheck = routingEngine.checkPoint(depotCoord.lat(), depotCoord.lon());
        if (depotCheck.status() != RoutingEngine.PointStatus.OK) {
            String message = depotMessage(depotCheck);
            notifier.notifyError("Optimisation refusee : depot non rattachable (400)",
                    message + "\nDepot : (" + depotCoord.lat() + ", " + depotCoord.lon() + ")");
            throw new InvalidRequestException(message);
        }

        // Origine des temps de la tournee : heure de depart estimee (ou maintenant). Toutes les
        // fenetres horaires sont converties en offsets (secondes) par rapport a cet instant.
        LocalDateTime departureTime = resolveDepartureTime(requestedDeparture);
        // Attente max toleree devant une fenetre : requete, sinon defaut serveur ; 0 = desactive (null).
        Integer maxWaiting = resolveMaxWaitingSeconds(requestedMaxWaiting);
        Long maxWaitingLong = maxWaiting == null ? null : maxWaiting.longValue();

        Location depot = new Location("depot", depotCoord.lat(), depotCoord.lon());

        // Passe 1 : rattachement de chaque point au reseau routier.
        Map<String, VisitSpec> routable = new LinkedHashMap<>();
        Map<String, OptimizeResponse.SkippedVisitDto> skippedById = new LinkedHashMap<>();
        for (VisitSpec spec : specs) {
            RoutingEngine.PointCheck check = routingEngine.checkPoint(spec.dto().lat(), spec.dto().lon());
            if (check.status() == RoutingEngine.PointStatus.OK) {
                routable.put(spec.id(), spec);
            } else {
                skippedById.put(spec.id(), toSkipped(spec, check));
            }
        }

        // Passe 2 : une mission est ecartee EN ENTIER ou pas du tout. Garder une extremite orpheline
        // rendrait la contrainte dure d'appairage insatisfiable et toute la tournee infaisable.
        for (VisitSpec spec : specs) {
            if (spec.pairedId() != null && skippedById.containsKey(spec.pairedId())
                    && routable.remove(spec.id()) != null) {
                skippedById.put(spec.id(), newSkipped(spec, SkipReason.PAIRED_POINT_SKIPPED, null));
            }
        }

        // Passe 3 : construction des visites retenues, puis cablage croise des paires.
        List<Visit> visits = new ArrayList<>();
        Map<String, VisitDto> dtoById = new HashMap<>();
        Map<String, Visit> visitById = new HashMap<>();
        for (VisitSpec spec : routable.values()) {
            VisitDto dto = spec.dto();
            Location loc = new Location("loc-" + spec.id(), dto.lat(), dto.lon());
            Visit visit = new Visit(spec.id(), dto.name(), loc, dto.resolvedDemand(),
                    dto.resolvedServiceDurationSeconds(),
                    offsetSeconds(departureTime, dto.timeWindowStart()),
                    offsetSeconds(departureTime, dto.timeWindowEnd()),
                    maxWaitingLong);
            visit.setShipment(spec.shipmentId(), spec.stopType());
            dtoById.put(spec.id(), dto);
            visitById.put(spec.id(), visit);
            visits.add(visit);
        }
        for (VisitSpec spec : routable.values()) {
            if (spec.pairedId() != null) {
                visitById.get(spec.id()).setPairedVisit(visitById.get(spec.pairedId()));
            }
        }

        List<OptimizeResponse.SkippedVisitDto> skipped = new ArrayList<>(skippedById.values());
        if (!skipped.isEmpty()) {
            notifier.notifyError("Optimisation : " + skipped.size() + " visite(s) ecartee(s)",
                    skippedDetails(skipped));
        }
        return new Prepared(depot, visits, dtoById, skipped, departureTime, maxWaiting);
    }

    /**
     * Calcule les matrices des temps et des distances (depot + visites), les partage entre les locations (lecture
     * par indice dans le solveur) et cree les vehicules.
     */
    private VehicleRoutePlan buildProblem(Prepared p, int vehicleCount, Integer vehicleCapacity, boolean balance) {
        List<Location> locations = new ArrayList<>();
        locations.add(p.depot());
        for (Visit visit : p.visits()) {
            locations.add(visit.getLocation());
        }
        List<double[]> coords = locations.stream()
                .map(l -> new double[]{l.getLat(), l.getLon()})
                .toList();
        MatrixService.Matrix matrix = matrixService.matrix(coords);
        for (int i = 0; i < locations.size(); i++) {
            locations.get(i).setTravelMatrix(i, matrix.durations(), matrix.distances());
        }

        int capacity = vehicleCapacity != null ? vehicleCapacity : UNLIMITED_CAPACITY;
        List<Vehicle> vehicles = new ArrayList<>();
        for (int v = 0; v < Math.max(1, vehicleCount); v++) {
            vehicles.add(new Vehicle("vehicle-" + v, capacity, p.depot(), 0L, balance));
        }
        return new VehicleRoutePlan(vehicles, p.visits());
    }

    /** Limite d'attente effective : valeur de la requete, sinon defaut serveur ; null si desactivee (<= 0). */
    private Integer resolveMaxWaitingSeconds(Integer requested) {
        int v = requested != null ? requested : defaultMaxWaitingSeconds;
        return v <= 0 ? null : v;
    }

    /**
     * Heure de depart de la tournee, tronquee a la seconde (les offsets sont en secondes entieres). Par defaut :
     * maintenant, dans le fuseau {@code app.optimization.zone} (et non celui de la JVM).
     */
    private LocalDateTime resolveDepartureTime(LocalDateTime requested) {
        LocalDateTime t = requested != null ? requested : LocalDateTime.now(zone);
        return t.truncatedTo(ChronoUnit.SECONDS);
    }

    /**
     * Offset (s) d'un instant par rapport a l'origine ; null si l'instant est absent. Peut etre negatif. Calcule en
     * heure du fuseau : une tournee qui traverse le changement d'heure garde des durees reelles.
     */
    private Long offsetSeconds(LocalDateTime origin, LocalDateTime instant) {
        return instant == null ? null : secondsBetween(origin, instant);
    }

    private long secondsBetween(LocalDateTime from, LocalDateTime to) {
        return Duration.between(from.atZone(zone), to.atZone(zone)).getSeconds();
    }

    /** {@code t} + {@code seconds} de temps reel, exprime en heure locale du fuseau. */
    private LocalDateTime plusSeconds(LocalDateTime t, long seconds) {
        return t.atZone(zone).plusSeconds(seconds).toLocalDateTime();
    }

    private static String depotMessage(RoutingEngine.PointCheck check) {
        if (check.status() == RoutingEngine.PointStatus.TOO_FAR) {
            return "Depot trop eloigne du reseau routier ("
                    + Math.round(check.snapDistanceMeters())
                    + " m de la route la plus proche). Optimisation impossible.";
        }
        return "Depot non routable : aucune route a proximite (coordonnees en mer, "
                + "hors de la zone couverte, ou reseau deconnecte). Optimisation impossible.";
    }

    private static String skippedDetails(List<OptimizeResponse.SkippedVisitDto> skipped) {
        StringBuilder sb = new StringBuilder(
                "Points non rattachables au reseau routier, exclus de la tournee :\n");
        for (OptimizeResponse.SkippedVisitDto s : skipped) {
            sb.append("- ").append(s.name() != null ? s.name() : s.id())
                    .append(" (").append(s.lat()).append(", ").append(s.lon()).append(") : ")
                    .append(s.reason());
            if (s.snapDistanceMeters() != null) {
                sb.append(" — route la plus proche a ")
                        .append(Math.round(s.snapDistanceMeters())).append(" m");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static OptimizeResponse.SkippedVisitDto toSkipped(VisitSpec spec, RoutingEngine.PointCheck check) {
        SkipReason reason = check.status() == RoutingEngine.PointStatus.TOO_FAR
                ? SkipReason.TOO_FAR : SkipReason.UNROUTABLE;
        Double distance = Double.isNaN(check.snapDistanceMeters()) ? null : check.snapDistanceMeters();
        return newSkipped(spec, reason, distance);
    }

    private static OptimizeResponse.SkippedVisitDto newSkipped(VisitSpec spec, SkipReason reason, Double distance) {
        VisitDto dto = spec.dto();
        return new OptimizeResponse.SkippedVisitDto(spec.id(), dto.name(), dto.lat(), dto.lon(), reason, distance,
                spec.shipmentId(), spec.stopType());
    }

    /**
     * Resout le probleme. {@code spentLimit} null = terminaison de la configuration globale
     * ({@code timefold.solver.termination.spent-limit}) ; sinon la limite est surchargee pour CE job uniquement.
     */
    private VehicleRoutePlan solve(VehicleRoutePlan problem, Duration spentLimit) {
        UUID problemId = UUID.randomUUID();
        SolverJobBuilder<VehicleRoutePlan> builder = solverManager.solveBuilder()
                .withProblemId(problemId)
                .withProblem(problem);
        if (spentLimit != null) {
            builder.withConfigOverride(new SolverConfigOverride()
                    .withTerminationConfig(new TerminationConfig()
                            .withSpentLimit(spentLimit)
                            .withUnimprovedSpentLimit(unimprovedLimit(spentLimit))));
        }
        Timer.Sample sample = Timer.start();
        SolverJob<VehicleRoutePlan> job = builder.run();
        try {
            return job.getFinalBestSolution();
        } catch (InterruptedException e) {
            // Thread HTTP interrompu (arret du serveur) : le solveur ne doit pas continuer seul jusqu'a son budget.
            job.terminateEarly();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Optimisation interrompue", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Echec de l'optimisation", e);
        } finally {
            sample.stop(Metrics.timer("itinero.optimization.solve", "budget",
                    spentLimit == null ? "global" : "override"));
            Metrics.summary("itinero.optimization.visits").record(problem.getVisits().size());
        }
    }

    /**
     * Arret anticipe d'un job a budget surcharge : sans amelioration pendant 20 % du budget (au moins
     * {@value #MIN_UNIMPROVED_SECONDS} s), le solveur s'arrete. Un {@code /dispatch} de 5 points convergeait en
     * quelques millisecondes puis tournait a vide jusqu'au bout de ses 10 s ; un gros probleme, qui s'ameliore sans
     * cesse, n'est pas concerne.
     */
    static Duration unimprovedLimit(Duration spentLimit) {
        Duration fraction = spentLimit.dividedBy(5);
        Duration floor = Duration.ofSeconds(MIN_UNIMPROVED_SECONDS);
        Duration limit = fraction.compareTo(floor) < 0 ? floor : fraction;
        return limit.compareTo(spentLimit) > 0 ? spentLimit : limit;
    }

    private Routes buildRoutes(VehicleRoutePlan solution, Prepared p, GeometryFormat geometryFormat) {
        List<OptimizeResponse.RouteDto> routes = new ArrayList<>();
        int violations = 0;
        int capacityViolations = 0;
        long grandTotalDriving = 0;
        double grandTotalDistance = 0;

        for (Vehicle vehicle : solution.getVehicles()) {
            OptimizeResponse.RouteDto route = buildRoute(vehicle, p, geometryFormat);
            routes.add(route);
            violations += (int) route.stops().stream()
                    .filter(s -> s.timeWindowStatus() != TimeWindowStatus.OK).count();
            if (vehicle.getTotalDemand() > vehicle.getCapacity()) {
                capacityViolations++;
            }
            grandTotalDriving += route.drivingTimeSeconds();
            grandTotalDistance += route.distanceMeters();
        }

        int pairingViolations = countPairingViolations(solution);
        boolean hardOk = solution.getScore() != null && solution.getScore().hardScore() == 0;
        boolean feasible = hardOk && violations == 0 && pairingViolations == 0 && capacityViolations == 0;
        String score = solution.getScore() != null ? solution.getScore().toString() : "n/a";
        return new Routes(score, feasible, violations, pairingViolations, capacityViolations, grandTotalDriving,
                grandTotalDistance, routes);
    }

    private OptimizeResponse.RouteDto buildRoute(Vehicle vehicle, Prepared p, GeometryFormat geometryFormat) {
        LocalDateTime departureTime = p.departureTime();
        List<Visit> visits = vehicle.getVisits();
        RoutingEngine.Leg[] rawLegs = routeVehicleLegs(visits, p.depot(), geometryFormat);

        List<OptimizeResponse.StopDto> stops = new ArrayList<>();
        List<double[]> geometry = new ArrayList<>();
        double distance = 0;
        long driving = 0;
        long serviceTotal = 0;
        long waitingTotal = 0;
        LocalDateTime clock = departureTime;

        for (int k = 0; k < visits.size(); k++) {
            Visit visit = visits.get(k);
            VisitDto dto = p.dtoById().get(visit.getId());
            OptimizeResponse.LegDto leg = toLegDto(rawLegs[k], geometryFormat);
            GeometryEncoder.appendSkippingJunction(geometry, rawLegs[k].geometry());
            distance += leg.distanceMeters();
            driving += leg.durationSeconds();

            OptimizeResponse.StopDto stop = buildStop(visit, dto, leg, clock, p.maxWaiting(), distance, driving);
            stops.add(stop);
            serviceTotal += visit.getServiceDurationSeconds();
            waitingTotal += stop.waitingSeconds();
            clock = stop.departureTime();
        }

        OptimizeResponse.LegDto returnLeg = new OptimizeResponse.LegDto(0, 0, null, null);
        LocalDateTime returnTime = departureTime;
        if (!visits.isEmpty()) {
            RoutingEngine.Leg rawReturn = rawLegs[visits.size()];
            returnLeg = toLegDto(rawReturn, geometryFormat);
            GeometryEncoder.appendSkippingJunction(geometry, rawReturn.geometry());
            distance += returnLeg.distanceMeters();
            driving += returnLeg.durationSeconds();
            returnTime = plusSeconds(clock, returnLeg.durationSeconds());
        }

        double[][] fullGeometry = geometry.toArray(new double[0][]);
        return new OptimizeResponse.RouteDto(
                vehicle.getId(), departureTime, returnTime,
                driving, serviceTotal, waitingTotal, driving + serviceTotal + waitingTotal,
                distance, vehicle.getTotalDemand(), stops, returnLeg,
                geometryFormat == GeometryFormat.POINTS ? fullGeometry : null,
                geometryFormat == GeometryFormat.NONE ? null : GeometryEncoder.encodePolyline(fullGeometry));
    }

    /**
     * Heures reelles d'un arret (durees de trajet issues du routage segment par segment) avec la meme regle que le
     * solveur : attente si en avance sur la fenetre, retard si au-dela.
     */
    private OptimizeResponse.StopDto buildStop(Visit visit, VisitDto dto, OptimizeResponse.LegDto leg,
                                                      LocalDateTime clock, Integer maxWaiting,
                                                      double cumulativeDistance, long cumulativeDriving) {
        LocalDateTime windowStart = dto.timeWindowStart();
        LocalDateTime windowEnd = dto.timeWindowEnd();
        LocalDateTime arrival = plusSeconds(clock, leg.durationSeconds());
        LocalDateTime serviceStart = windowStart != null && arrival.isBefore(windowStart) ? windowStart : arrival;
        long waiting = secondsBetween(arrival, serviceStart);
        long late = windowEnd != null && arrival.isAfter(windowEnd) ? secondsBetween(windowEnd, arrival) : 0;
        long excessiveWaiting = maxWaiting != null ? Math.max(0, waiting - maxWaiting) : 0;
        TimeWindowStatus status = late > 0 ? TimeWindowStatus.LATE
                : excessiveWaiting > 0 ? TimeWindowStatus.WAITING_TOO_LONG : TimeWindowStatus.OK;
        Location location = visit.getLocation();
        return new OptimizeResponse.StopDto(
                visit.getId(), visit.getName(), location.getLat(), location.getLon(),
                leg, cumulativeDistance, cumulativeDriving,
                arrival, serviceStart, plusSeconds(serviceStart, visit.getServiceDurationSeconds()),
                windowStart, windowEnd, waiting, excessiveWaiting, late,
                status, visit.getDemand(), visit.getShipmentId(), visit.getStopType());
    }

    /**
     * Missions appairees cassees dans la solution renvoyee, recomptees sur l'ordre reel des tournees
     * (independamment du score) : en parcourant une tournee, un enlevement dont le chargement n'a pas encore
     * ete rencontre signale soit une extremite restee sur un autre vehicule, soit un ordre inverse.
     * Les missions a une seule extremite ne comptent jamais : elles n'imposent aucun ordre.
     */
    private static int countPairingViolations(VehicleRoutePlan solution) {
        int violations = 0;
        for (Vehicle vehicle : solution.getVehicles()) {
            Set<String> loaded = new HashSet<>();
            for (Visit visit : vehicle.getVisits()) {
                if (visit.isPickup()) {
                    loaded.add(visit.getShipmentId());
                } else if (visit.isDelivery() && visit.isPaired() && !loaded.contains(visit.getShipmentId())) {
                    violations++;
                }
            }
        }
        return violations;
    }

    /**
     * Segments depot -> arrets -> depot. Sans geometrie demandee ({@code NONE}), aucun nouveau routage : durees et
     * distances sont lues dans la matrice deja calculee (memes valeurs). Sinon chaque segment est route une fois,
     * en parallele, pour sa trace.
     */
    private RoutingEngine.Leg[] routeVehicleLegs(List<Visit> visits, Location depot, GeometryFormat geometryFormat) {
        if (visits.isEmpty()) {
            return new RoutingEngine.Leg[0];
        }
        List<Location> path = new ArrayList<>();
        path.add(depot);
        visits.forEach(v -> path.add(v.getLocation()));
        path.add(depot);

        RoutingEngine.Leg[] legs = new RoutingEngine.Leg[path.size() - 1];
        if (geometryFormat == GeometryFormat.NONE) {
            for (int k = 0; k < legs.length; k++) {
                Location from = path.get(k);
                Location to = path.get(k + 1);
                double distance = from.getDistanceMetersTo(to);
                legs[k] = new RoutingEngine.Leg(Double.isNaN(distance) ? 0 : distance, from.getDrivingTimeTo(to),
                        new double[0][]);
            }
            return legs;
        }
        IntStream.range(0, legs.length).parallel().forEach(k -> {
            Location from = path.get(k);
            Location to = path.get(k + 1);
            legs[k] = routingEngine.route(from.getLat(), from.getLon(), to.getLat(), to.getLon());
        });
        return legs;
    }

    private static OptimizeResponse.LegDto toLegDto(RoutingEngine.Leg leg, GeometryFormat format) {
        double[][] points = format == GeometryFormat.POINTS ? leg.geometry() : null;
        // Meme regle que /v1/routing/route : polyligne pour POINTS et POLYLINE, rien pour NONE.
        String polyline = format == GeometryFormat.NONE ? null : GeometryEncoder.encodePolyline(leg.geometry());
        return new OptimizeResponse.LegDto(leg.distanceMeters(), leg.durationSeconds(), points, polyline);
    }
}
