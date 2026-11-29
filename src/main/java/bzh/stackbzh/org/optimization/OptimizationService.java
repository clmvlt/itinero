package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import bzh.stackbzh.org.optimization.dto.DispatchRequest;
import bzh.stackbzh.org.optimization.dto.DispatchResponse;
import bzh.stackbzh.org.optimization.dto.OptimizeRequest;
import bzh.stackbzh.org.optimization.dto.OptimizeResponse;
import bzh.stackbzh.org.optimization.dto.RoutingProblemRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Orchestration de {@code /optimize} et {@code /dispatch}, qui partagent le meme pipeline :
 * <ol>
 *   <li>{@link VisitSpec#of} : visites + missions aplaties, identifiants definitifs (400 si doublon) ;</li>
 *   <li>{@link PointScreening} : depot verifie (400), points non rattachables ecartes, visites du solveur ;</li>
 *   <li>{@link ProblemFactory} : matrices temps + distances, vehicules ;</li>
 *   <li>{@link SolverRunner} : resolution Timefold, budget global ou surcharge pour le job ;</li>
 *   <li>{@link RouteAssembler} : tournees, heures reelles, compteurs de contraintes violees.</li>
 * </ol>
 * Les deux modes ne different que par l'objectif ({@code balanceDuration} des vehicules), le budget et le DTO de
 * sortie :
 * <ul>
 *   <li>{@code /optimize} : temps total minimal (avec plusieurs vehicules sans capacite, tout finit sur un seul) ;
 *   budget = terminaison globale, sauf missions appairees ou {@code maxSolvingSeconds} ;</li>
 *   <li>{@code /dispatch} : K tournees EQUILIBREES en duree ; budget par requete, plafonne par la config.</li>
 * </ul>
 * Sans {@code shipments}, le comportement est strictement celui d'avant les missions, budget compris.
 */
@Service
public class OptimizationService {

    private static final Logger log = LoggerFactory.getLogger(OptimizationService.class);

    private final PointScreening screening;
    private final ProblemFactory problemFactory;
    private final SolverRunner solverRunner;
    private final RouteAssembler routeAssembler;
    private final OptimizationProperties properties;

    public OptimizationService(PointScreening screening, ProblemFactory problemFactory, SolverRunner solverRunner,
                               RouteAssembler routeAssembler, OptimizationProperties properties) {
        this.screening = screening;
        this.problemFactory = problemFactory;
        this.solverRunner = solverRunner;
        this.routeAssembler = routeAssembler;
        this.properties = properties;
    }

    // ------------------------------------------------------------------ /optimize

    public OptimizeResponse optimize(OptimizeRequest request) {
        // Sans mission appairee et sans budget demande, on garde la terminaison globale du serveur :
        // le comportement des requetes historiques est inchange, a la seconde pres.
        Integer solvingSeconds = resolveOptimizeSolvingSeconds(request.maxSolvingSeconds(),
                request.hasPairedShipment());
        PreparedProblem p = prepare(request);
        if (p.visits().isEmpty()) {
            return new OptimizeResponse("n/a", true, 0, 0, 0, p.maxWaiting(), solvingSeconds, 0, 0, 0,
                    new ArrayList<>(), p.skipped());
        }
        VehicleRoutePlan problem = problemFactory.build(p, request.resolvedVehicleCount(), request.vehicleCapacity(),
                false);
        SolverRunner.Solved solved = solverRunner.solve(problem,
                solvingSeconds == null ? null : Duration.ofSeconds(solvingSeconds));
        RouteAssembler.AssembledRoutes r = routeAssembler.assemble(solved.solution(), p,
                request.resolvedGeometryFormat());
        return new OptimizeResponse(r.score(), r.feasible(), r.timeWindowViolations(), r.pairingViolations(),
                r.capacityViolations(), p.maxWaiting(), solvingSeconds, solved.durationMillis(), r.totalDriving(),
                r.totalDistance(), r.routes(), p.skipped());
    }

    // ------------------------------------------------------------------ /dispatch

    public DispatchResponse dispatch(DispatchRequest request) {
        int solvingSeconds = resolveSolvingSeconds(request.maxSolvingSeconds());
        int vehicleCount = request.resolvedVehicleCount();
        PreparedProblem p = prepare(request);
        if (p.visits().isEmpty()) {
            DispatchStatistics stats = DispatchStatistics.EMPTY;
            return new DispatchResponse("n/a", true, 0, 0, 0, p.maxWaiting(), solvingSeconds, 0, vehicleCount,
                    stats.usedVehicleCount(), 0, 0, stats.totalDurationSeconds(), stats.balance(),
                    new ArrayList<>(), p.skipped());
        }
        VehicleRoutePlan problem = problemFactory.build(p, vehicleCount, request.vehicleCapacity(), true);
        SolverRunner.Solved solved = solverRunner.solve(problem, Duration.ofSeconds(solvingSeconds));
        log.info("Dispatch : {} visites reparties en {} tournees en {} ms (budget {} s), score {}",
                p.visits().size(), vehicleCount, solved.durationMillis(), solvingSeconds,
                solved.solution().getScore());
        RouteAssembler.AssembledRoutes r = routeAssembler.assemble(solved.solution(), p,
                request.resolvedGeometryFormat());
        DispatchStatistics stats = DispatchStatistics.of(r.routes());
        return new DispatchResponse(r.score(), r.feasible(), r.timeWindowViolations(), r.pairingViolations(),
                r.capacityViolations(), p.maxWaiting(), solvingSeconds, solved.durationMillis(), vehicleCount,
                stats.usedVehicleCount(), r.totalDriving(), r.totalDistance(), stats.totalDurationSeconds(),
                stats.balance(), r.routes(), p.skipped());
    }

    // ------------------------------------------------------------------ pipeline commun

    private PreparedProblem prepare(RoutingProblemRequest request) {
        List<VisitSpec> specs = VisitSpec.of(request.resolvedVisits(), request.resolvedShipments());
        return screening.screen(request.depot(), specs, request.departureTime(),
                resolveMaxWaitingSeconds(request.maxWaitingSeconds()));
    }

    /** Budget de resolution effectif de /dispatch : requete sinon defaut serveur, plafonne par la config. */
    int resolveSolvingSeconds(Integer requested) {
        OptimizationProperties.Budget b = properties.dispatch();
        return OptimizationProperties.clamp(requested, b.defaultSolvingSeconds(), b.maxSolvingSeconds());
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
        OptimizationProperties.ShipmentsBudget b = properties.shipments();
        return OptimizationProperties.clamp(requested, b.defaultSolvingSeconds(), b.maxSolvingSeconds());
    }

    /** Limite d'attente effective : valeur de la requete, sinon defaut serveur ; null si desactivee (<= 0). */
    Integer resolveMaxWaitingSeconds(Integer requested) {
        int v = requested != null ? requested : properties.maxWaitingSeconds();
        return v <= 0 ? null : v;
    }
}
