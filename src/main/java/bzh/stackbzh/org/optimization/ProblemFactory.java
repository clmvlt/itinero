package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.optimization.domain.Location;
import bzh.stackbzh.org.optimization.domain.Vehicle;
import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import bzh.stackbzh.org.optimization.domain.Visit;
import bzh.stackbzh.org.routing.MatrixService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Construit le probleme Timefold : matrices des temps et des distances (depot + visites), partagees entre les
 * locations (lecture par indice dans le solveur), et vehicules.
 */
@Component
public class ProblemFactory {

    /** Capacite « illimitee » : assez grande pour ne jamais etre atteinte, assez petite pour ne pas deborder. */
    static final int UNLIMITED_CAPACITY = Integer.MAX_VALUE / 2;

    private final MatrixService matrixService;

    public ProblemFactory(MatrixService matrixService) {
        this.matrixService = matrixService;
    }

    /**
     * @param vehicleCapacity {@code null} = illimitee
     * @param balance         true pour {@code /dispatch} (contrainte d'equilibrage des durees)
     */
    VehicleRoutePlan build(PreparedProblem p, int vehicleCount, Integer vehicleCapacity, boolean balance) {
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
}
