package bzh.stackbzh.org.routing;

import io.micrometer.core.instrument.Metrics;
import bzh.stackbzh.org.common.InvalidRequestException;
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

    public long[][] timeMatrixSeconds(List<double[]> points) {
        int n = points.size();
        if (n > maxPoints) {
            throw new InvalidRequestException("Trop de points pour une matrice de temps : " + n
                    + " (maximum " + maxPoints + ", app.routing.max-matrix-points).");
        }
        // Metrique : taille des matrices demandees (cout quadratique), cf. /actuator/prometheus.
        Metrics.summary("itinero.matrix.points").record(n);
        long[][] matrix = new long[n][n];
        IntStream.range(0, n).parallel().forEach(i -> {
            double[] from = points.get(i);
            for (int j = 0; j < n; j++) {
                if (i == j) {
                    matrix[i][j] = 0;
                    continue;
                }
                double[] to = points.get(j);
                matrix[i][j] = engine.travelTimeSeconds(from[0], from[1], to[0], to[1]);
            }
        });
        return matrix;
    }
}
