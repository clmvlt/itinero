package bzh.stackbzh.org.optimization;

import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.solver.SolverConfig;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import bzh.stackbzh.org.common.InvalidRequestException;
import bzh.stackbzh.org.optimization.domain.Vehicle;
import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import bzh.stackbzh.org.optimization.domain.Visit;
import bzh.stackbzh.org.optimization.dto.DispatchRequest;
import bzh.stackbzh.org.optimization.dto.DispatchResponse;
import bzh.stackbzh.org.optimization.dto.OptimizeRequest;
import bzh.stackbzh.org.optimization.dto.OptimizeResponse;
import bzh.stackbzh.org.optimization.dto.RouteDto;
import bzh.stackbzh.org.optimization.dto.ShipmentDto;
import bzh.stackbzh.org.optimization.dto.SkipReason;
import bzh.stackbzh.org.optimization.dto.SkippedVisitDto;
import bzh.stackbzh.org.optimization.dto.StopDto;
import bzh.stackbzh.org.optimization.dto.TimeWindowStatus;
import bzh.stackbzh.org.optimization.dto.VisitDto;
import bzh.stackbzh.org.optimization.solver.VehicleRoutingConstraintProvider;
import bzh.stackbzh.org.routing.MatrixService;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.routing.dto.Coordinate;
import bzh.stackbzh.org.routing.dto.GeometryFormat;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Le pipeline complet de {@link OptimizationService}, sans Spring ni GraphHopper : routage et matrice simules
 * (distance a vol d'oiseau, memes valeurs des deux cotes), vrai solveur Timefold avec un budget court, horloge figee.
 */
class OptimizationServiceTest {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    /** 06:00 UTC le 15 juin = 08:00 a Paris : heure de depart par defaut des tournees. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-15T06:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime EIGHT = LocalDateTime.of(2026, 6, 15, 8, 0);
    private static final Coordinate DEPOT = new Coordinate(48.0, -1.0);
    private static final RoutingEngine.PointCheck OK = new RoutingEngine.PointCheck(RoutingEngine.PointStatus.OK, 5);

    private static SolverManager<VehicleRoutePlan> manager;

    private final RoutingEngine engine = mock(RoutingEngine.class);
    private final MatrixService matrices = mock(MatrixService.class);
    private final List<Object> events = new ArrayList<>();
    private OptimizationService service;

    @BeforeAll
    static void startSolver() {
        // Budget global court (= celui de /optimize sans mission) : les problemes de ces tests sont minuscules.
        SolverConfig config = new SolverConfig()
                .withSolutionClass(VehicleRoutePlan.class)
                .withEntityClasses(Vehicle.class, Visit.class)
                .withConstraintProviderClass(VehicleRoutingConstraintProvider.class)
                .withTerminationConfig(new TerminationConfig()
                        .withSpentLimit(Duration.ofSeconds(1))
                        .withUnimprovedSpentLimit(Duration.ofMillis(200)));
        manager = SolverManager.create(SolverFactory.create(config));
    }

    @AfterAll
    static void stopSolver() {
        manager.close();
    }

    @BeforeEach
    void setUp() {
        when(engine.checkPoint(anyDouble(), anyDouble())).thenReturn(OK);
        when(matrices.matrix(anyList())).thenAnswer(inv -> matrix(inv.getArgument(0)));
        when(engine.route(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenAnswer(inv -> leg(
                inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3)));
        TimeAxis axis = new TimeAxis(CLOCK, PARIS);
        OptimizationProperties properties = new OptimizationProperties(3600, PARIS, 4,
                new OptimizationProperties.Budget(1, 1), new OptimizationProperties.ShipmentsBudget(1, 2));
        service = new OptimizationService(new PointScreening(engine, axis, events::add), new ProblemFactory(matrices),
                new SolverRunner(manager), new RouteAssembler(engine, axis), properties);
    }

    // ------------------------------------------------------------------ /optimize

    @Test
    void optimizeServesEveryVisitWithConsistentTimesAndGeometry() {
        OptimizeResponse r = service.optimize(optimize(GeometryFormat.POINTS,
                List.of(visit("A", -1.1), visit("B", -1.2), visit("C", -1.3)), null));

        assertTrue(r.feasible());
        assertNull(r.solvingBudgetSeconds(), "sans mission ni budget demande : terminaison globale");
        assertTrue(r.solvingDurationMillis() > 0);
        assertEquals(1, r.routes().size());
        RouteDto route = r.routes().get(0);
        assertEquals(Set.of("A", "B", "C"), route.stops().stream().map(StopDto::id).collect(Collectors.toSet()));
        assertEquals(EIGHT, route.departureTime(), "depart par defaut = maintenant, dans le fuseau configure");

        LocalDateTime clock = route.departureTime();
        long driving = 0;
        for (StopDto stop : route.stops()) {
            driving += stop.legFromPrevious().durationSeconds();
            assertEquals(clock.plusSeconds(stop.legFromPrevious().durationSeconds()), stop.arrivalTime());
            assertEquals(driving, stop.cumulativeDrivingSeconds());
            assertEquals(TimeWindowStatus.OK, stop.timeWindowStatus());
            assertNotNull(stop.legFromPrevious().geometry());
            assertNotNull(stop.legFromPrevious().geometryPolyline());
            clock = stop.departureTime();
        }
        assertEquals(driving + route.returnLeg().durationSeconds(), route.drivingTimeSeconds());
        assertEquals(route.drivingTimeSeconds(), r.totalDrivingTimeSeconds());
        assertNotNull(route.geometry());
        assertNotNull(route.geometryPolyline());
    }

    @Test
    void withoutGeometryNothingIsRoutedAgain() {
        OptimizeResponse r = service.optimize(optimize(GeometryFormat.NONE,
                List.of(visit("A", -1.1), visit("B", -1.2)), null));

        verify(engine, never()).route(anyDouble(), anyDouble(), anyDouble(), anyDouble());
        RouteDto route = r.routes().get(0);
        assertNull(route.geometry());
        assertNull(route.geometryPolyline());
        // Segments lus dans la matrice : memes valeurs qu'un routage.
        assertEquals(2 * 0.2 * 111_000, route.distanceMeters(), 1.0);
        assertEquals(2 * 0.2 * 10_000, route.drivingTimeSeconds(), 2);
    }

    @Test
    void unroutableDepotIsABadRequestAndIsReported() {
        when(engine.checkPoint(eq(DEPOT.lat()), eq(DEPOT.lon())))
                .thenReturn(new RoutingEngine.PointCheck(RoutingEngine.PointStatus.UNROUTABLE, Double.NaN));

        assertThrows(InvalidRequestException.class,
                () -> service.optimize(optimize(GeometryFormat.NONE, List.of(visit("A", -1.1)), null)));
        assertEquals(1, events.size());
        assertInstanceOf(OptimizationNotice.DepotRejected.class, events.get(0));
    }

    @Test
    void aShipmentWithOneUnreachableEndIsSkippedEntirely() {
        when(engine.checkPoint(eq(48.0), eq(-1.5)))
                .thenReturn(new RoutingEngine.PointCheck(RoutingEngine.PointStatus.TOO_FAR, 1500));
        ShipmentDto shipment = new ShipmentDto("M1", null, visit("P", -1.2), visit("D", -1.5));

        OptimizeResponse r = service.optimize(optimize(GeometryFormat.NONE, List.of(visit("A", -1.1)),
                List.of(shipment)));

        assertEquals(List.of("A"), r.routes().get(0).stops().stream().map(StopDto::id).toList());
        assertEquals(2, r.skippedVisits().size());
        SkippedVisitDto delivery = r.skippedVisits().stream().filter(s -> s.id().equals("D")).findFirst().orElseThrow();
        assertEquals(SkipReason.TOO_FAR, delivery.reason());
        assertEquals(1500.0, delivery.snapDistanceMeters());
        SkippedVisitDto pickup = r.skippedVisits().stream().filter(s -> s.id().equals("P")).findFirst().orElseThrow();
        assertEquals(SkipReason.PAIRED_POINT_SKIPPED, pickup.reason());
        assertEquals("M1", pickup.shipmentId());
        assertInstanceOf(OptimizationNotice.VisitsSkipped.class, events.get(0));
        // Une mission dans la requete : budget de mission (defaut 1 s ici), meme ecartee.
        assertEquals(1, r.solvingBudgetSeconds());
    }

    @Test
    void whenEveryPointIsSkippedTheAnswerIsEmptyButValid() {
        when(engine.checkPoint(eq(48.0), eq(-1.1)))
                .thenReturn(new RoutingEngine.PointCheck(RoutingEngine.PointStatus.UNROUTABLE, Double.NaN));

        OptimizeResponse r = service.optimize(optimize(GeometryFormat.NONE, List.of(visit("A", -1.1)), null));

        assertTrue(r.feasible());
        assertTrue(r.routes().isEmpty());
        assertEquals(SkipReason.UNROUTABLE, r.skippedVisits().get(0).reason());
        assertNull(r.skippedVisits().get(0).snapDistanceMeters());
    }

    @Test
    void anUnreachableTimeWindowIsAResultNotAnError() {
        // Fenetre close a 08:05, trajet de 1000 s : arrivee 08:16:40, donc en retard.
        VisitDto late = new VisitDto("L", null, 48.0, -1.1, null, null, null, EIGHT.plusMinutes(5));

        OptimizeResponse r = service.optimize(optimize(GeometryFormat.NONE, List.of(late), null));

        assertFalse(r.feasible());
        assertEquals(1, r.timeWindowViolations());
        StopDto stop = r.routes().get(0).stops().get(0);
        assertEquals(TimeWindowStatus.LATE, stop.timeWindowStatus());
        assertEquals(1000 - 300, stop.lateSeconds());
    }

    // ------------------------------------------------------------------ /dispatch

    @Test
    void dispatchSplitsTheVisitsAndReportsTheBalance() {
        List<VisitDto> visits = List.of(visit("W1", -1.10), visit("W2", -1.11), visit("W3", -1.12),
                new VisitDto("E1", null, 48.0, -0.90, null, null, null, null),
                new VisitDto("E2", null, 48.0, -0.89, null, null, null, null),
                new VisitDto("E3", null, 48.0, -0.88, null, null, null, null));
        DispatchRequest request = new DispatchRequest(DEPOT, 2, null, null, null, 99, GeometryFormat.NONE, visits,
                null);

        DispatchResponse r = service.dispatch(request);

        assertEquals(1, r.solvingBudgetSeconds(), "99 s demandees, plafonnees a la config (1 s)");
        assertEquals(2, r.routes().size());
        assertEquals(2, r.usedVehicleCount());
        long sum = r.routes().stream().mapToLong(RouteDto::durationSeconds).sum();
        assertEquals(sum, r.totalDurationSeconds());
        assertEquals(r.balance().longestRouteSeconds() - r.balance().shortestRouteSeconds(),
                r.balance().spreadSeconds());
        assertEquals(6, r.routes().stream().mapToInt(route -> route.stops().size()).sum());
    }

    // ------------------------------------------------------------------ regles de budget

    @Test
    void budgetAndWaitingRules() {
        assertNull(service.resolveOptimizeSolvingSeconds(null, false));
        assertEquals(1, service.resolveOptimizeSolvingSeconds(null, true));
        assertEquals(2, service.resolveOptimizeSolvingSeconds(50, false));
        assertEquals(1, service.resolveSolvingSeconds(null));
        assertEquals(3600, service.resolveMaxWaitingSeconds(null));
        assertNull(service.resolveMaxWaitingSeconds(0), "0 = attente illimitee");
        assertEquals(60, service.resolveMaxWaitingSeconds(60));
    }

    // ------------------------------------------------------------------ outils

    private static OptimizeRequest optimize(GeometryFormat format, List<VisitDto> visits, List<ShipmentDto> shipments) {
        return new OptimizeRequest(DEPOT, 1, null, null, null, format, null, visits, shipments);
    }

    private static VisitDto visit(String id, double lon) {
        return new VisitDto(id, "Client " + id, 48.0, lon, null, null, null, null);
    }

    /** 0,1 degre = 1000 s et 11,1 km : meme formule pour la matrice et pour les segments routes. */
    private static long seconds(double lat1, double lon1, double lat2, double lon2) {
        return Math.round(Math.hypot(lat2 - lat1, lon2 - lon1) * 10_000);
    }

    private static double meters(double lat1, double lon1, double lat2, double lon2) {
        return Math.hypot(lat2 - lat1, lon2 - lon1) * 111_000;
    }

    private static MatrixService.Matrix matrix(List<double[]> points) {
        int n = points.size();
        long[][] durations = new long[n][n];
        double[][] distances = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double[] a = points.get(i);
                double[] b = points.get(j);
                durations[i][j] = seconds(a[0], a[1], b[0], b[1]);
                distances[i][j] = meters(a[0], a[1], b[0], b[1]);
            }
        }
        return new MatrixService.Matrix(durations, distances);
    }

    private static RoutingEngine.Leg leg(double lat1, double lon1, double lat2, double lon2) {
        return new RoutingEngine.Leg(meters(lat1, lon1, lat2, lon2), seconds(lat1, lon1, lat2, lon2),
                new double[][]{{lat1, lon1}, {lat2, lon2}});
    }
}
