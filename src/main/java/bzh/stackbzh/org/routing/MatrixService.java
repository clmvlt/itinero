package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.common.InvalidRequestException;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;

/**
 * Matrices de temps et de distances. Le calcul (cf. {@link RoutingEngine#matrix}) tourne sur un pool DEDIE et
 * borne ({@code app.routing.matrix-threads}, defaut = nombre de coeurs) : avant, il occupait le pool commun de la
 * JVM, partage avec tout le reste (flux paralleles de l'optimisation, etc.).
 */
@Service
public class MatrixService {

    private final RoutingEngine engine;
    /** Le cout est quadratique : 1000 points representent un million de routages. */
    private final int maxPoints;
    private final ForkJoinPool pool;

    @Autowired
    public MatrixService(RoutingEngine engine,
                         @Value("${app.routing.max-matrix-points:300}") int maxPoints,
                         @Value("${app.routing.matrix-threads:0}") int threads) {
        this.engine = engine;
        this.maxPoints = maxPoints;
        int parallelism = threads > 0 ? threads : Runtime.getRuntime().availableProcessors();
        this.pool = new ForkJoinPool(parallelism, p -> {
            ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(p);
            t.setName("matrix-" + t.getPoolIndex());
            t.setDaemon(true);
            return t;
        }, null, false);
    }

    /** Constructeur de test : pool a la taille de la machine. */
    public MatrixService(RoutingEngine engine, int maxPoints) {
        this(engine, maxPoints, 0);
    }

    /**
     * Matrices N x N des durees (s) et des distances (m) : {@code durations[i][j]} = trajet i -> j. Le meme routage
     * fournit les deux, les distances ne coutent donc rien de plus.
     */
    public record Matrix(long[][] durations, double[][] distances) {
    }

    public Matrix matrix(List<double[]> points) {
        int n = points.size();
        if (n > maxPoints) {
            throw new InvalidRequestException("Trop de points pour une matrice de temps : " + n
                    + " (maximum " + maxPoints + ", app.routing.max-matrix-points).");
        }
        // Metrique : taille des matrices demandees (cout quadratique), cf. /actuator/prometheus.
        Metrics.summary("itinero.matrix.points").record(n);
        Matrix raw = engine.matrix(points, pool);
        double[][] distances = raw.distances();
        for (double[] row : distances) {
            for (int j = 0; j < row.length; j++) {
                row[j] = Math.round(row[j] * 10.0) / 10.0;
            }
        }
        return raw;
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }
}
