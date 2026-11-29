package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.common.InvalidRequestException;
import io.micrometer.core.instrument.Metrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.IntStream;

@Service
public class MatrixService {

    private final RoutingEngine engine;
    /** Le cout est quadratique : 10 000 points representeraient 100 millions de routages sur le pool commun. */
    private final int maxPoints;

    public MatrixService(RoutingEngine engine,
                         @Value("${app.routing.max-matrix-points:1000}") int maxPoints) {
        this.engine = engine;
        this.maxPoints = maxPoints;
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
        long[][] durations = new long[n][n];
        double[][] distances = new double[n][n];
        IntStream.range(0, n).parallel().forEach(i -> {
            double[] from = points.get(i);
            for (int j = 0; j < n; j++) {
                if (i == j) {
                    continue;
                }
                double[] to = points.get(j);
                RoutingEngine.Leg leg = engine.travel(from[0], from[1], to[0], to[1]);
                durations[i][j] = leg.durationSeconds();
                distances[i][j] = Math.round(leg.distanceMeters() * 10.0) / 10.0;
            }
        });
        return new Matrix(durations, distances);
    }

    /** Durees seules (optimisation). */
    public long[][] timeMatrixSeconds(List<double[]> points) {
        return matrix(points).durations();
    }
}
