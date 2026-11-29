package bzh.stackbzh.org.optimization;

import ai.timefold.solver.core.api.solver.SolverConfigOverride;
import ai.timefold.solver.core.api.solver.SolverJob;
import ai.timefold.solver.core.api.solver.SolverJobBuilder;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

/**
 * Lance le solveur Timefold et attend sa solution. Un budget explicite surcharge la terminaison pour CE job
 * seulement ({@link SolverConfigOverride}) : la configuration globale du {@link SolverManager}
 * ({@code timefold.solver.termination.*}) reste celle de {@code /optimize}.
 */
@Component
public class SolverRunner {

    /** Plancher de l'arret anticipe d'un job a budget surcharge (cf. {@link #unimprovedLimit}). */
    static final long MIN_UNIMPROVED_SECONDS = 2;

    /** Solution et duree de resolution mesuree. */
    record Solved(VehicleRoutePlan solution, long durationMillis) {
    }

    private final SolverManager<VehicleRoutePlan> solverManager;

    public SolverRunner(SolverManager<VehicleRoutePlan> solverManager) {
        this.solverManager = solverManager;
    }

    /**
     * @param spentLimit null = terminaison de la configuration globale ; sinon surchargee pour ce job
     */
    Solved solve(VehicleRoutePlan problem, Duration spentLimit) {
        SolverJobBuilder<VehicleRoutePlan> builder = solverManager.solveBuilder()
                .withProblemId(UUID.randomUUID())
                .withProblem(problem);
        if (spentLimit != null) {
            builder.withConfigOverride(new SolverConfigOverride()
                    .withTerminationConfig(new TerminationConfig()
                            .withSpentLimit(spentLimit)
                            .withUnimprovedSpentLimit(unimprovedLimit(spentLimit))));
        }
        long t0 = System.nanoTime();
        Timer.Sample sample = Timer.start();
        SolverJob<VehicleRoutePlan> job = builder.run();
        try {
            VehicleRoutePlan solution = job.getFinalBestSolution();
            return new Solved(solution, (System.nanoTime() - t0) / 1_000_000);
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
}
