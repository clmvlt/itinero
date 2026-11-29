package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.optimization.domain.Location;
import bzh.stackbzh.org.optimization.domain.Vehicle;
import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import bzh.stackbzh.org.optimization.domain.Visit;
import bzh.stackbzh.org.optimization.dto.LegDto;
import bzh.stackbzh.org.optimization.dto.RouteDto;
import bzh.stackbzh.org.optimization.dto.StopDto;
import bzh.stackbzh.org.optimization.dto.TimeWindowStatus;
import bzh.stackbzh.org.optimization.dto.VisitDto;
import bzh.stackbzh.org.routing.GeometryEncoder;
import bzh.stackbzh.org.routing.RoutingEngine;
import bzh.stackbzh.org.routing.dto.GeometryFormat;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Transforme la solution du solveur en reponse : une {@link RouteDto} par vehicule, avec les heures reelles de chaque
 * arret (meme regle d'attente et de retard que le solveur), les segments et la trace, et les compteurs de
 * contraintes violees recomptes sur la solution renvoyee (independamment du score).
 */
@Component
public class RouteAssembler {

    /** Sortie commune a {@code /optimize} et {@code /dispatch}. */
    record AssembledRoutes(String score, boolean feasible, int timeWindowViolations, int pairingViolations,
                           int capacityViolations, long totalDriving, double totalDistance, List<RouteDto> routes) {
    }

    private final RoutingEngine routingEngine;
    private final TimeAxis timeAxis;

    public RouteAssembler(RoutingEngine routingEngine, TimeAxis timeAxis) {
        this.routingEngine = routingEngine;
        this.timeAxis = timeAxis;
    }

    AssembledRoutes assemble(VehicleRoutePlan solution, PreparedProblem p, GeometryFormat geometryFormat) {
        List<RouteDto> routes = new ArrayList<>();
        int violations = 0;
        int capacityViolations = 0;
        long grandTotalDriving = 0;
        double grandTotalDistance = 0;

        for (Vehicle vehicle : solution.getVehicles()) {
            RouteDto route = buildRoute(vehicle, p, geometryFormat);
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
        return new AssembledRoutes(score, feasible, violations, pairingViolations, capacityViolations,
                grandTotalDriving, grandTotalDistance, routes);
    }

    private RouteDto buildRoute(Vehicle vehicle, PreparedProblem p, GeometryFormat geometryFormat) {
        LocalDateTime departureTime = p.departureTime();
        List<Visit> visits = vehicle.getVisits();
        RoutingEngine.Leg[] rawLegs = routeVehicleLegs(visits, p.depot(), geometryFormat);

        List<StopDto> stops = new ArrayList<>();
        List<double[]> geometry = new ArrayList<>();
        double distance = 0;
        long driving = 0;
        long serviceTotal = 0;
        long waitingTotal = 0;
        LocalDateTime clock = departureTime;

        for (int k = 0; k < visits.size(); k++) {
            Visit visit = visits.get(k);
            VisitDto dto = p.dtoById().get(visit.getId());
            LegDto leg = toLegDto(rawLegs[k], geometryFormat);
            GeometryEncoder.appendSkippingJunction(geometry, rawLegs[k].geometry());
            distance += leg.distanceMeters();
            driving += leg.durationSeconds();

            StopDto stop = buildStop(visit, dto, leg, clock, p.maxWaiting(), distance, driving);
            stops.add(stop);
            serviceTotal += visit.getServiceDurationSeconds();
            waitingTotal += stop.waitingSeconds();
            clock = stop.departureTime();
        }

        LegDto returnLeg = new LegDto(0, 0, null, null);
        LocalDateTime returnTime = departureTime;
        if (!visits.isEmpty()) {
            RoutingEngine.Leg rawReturn = rawLegs[visits.size()];
            returnLeg = toLegDto(rawReturn, geometryFormat);
            GeometryEncoder.appendSkippingJunction(geometry, rawReturn.geometry());
            distance += returnLeg.distanceMeters();
            driving += returnLeg.durationSeconds();
            returnTime = timeAxis.plusSeconds(clock, returnLeg.durationSeconds());
        }

        double[][] fullGeometry = geometry.toArray(new double[0][]);
        return new RouteDto(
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
    private StopDto buildStop(Visit visit, VisitDto dto, LegDto leg, LocalDateTime clock, Integer maxWaiting,
                              double cumulativeDistance, long cumulativeDriving) {
        LocalDateTime windowStart = dto.timeWindowStart();
        LocalDateTime windowEnd = dto.timeWindowEnd();
        LocalDateTime arrival = timeAxis.plusSeconds(clock, leg.durationSeconds());
        LocalDateTime serviceStart = windowStart != null && arrival.isBefore(windowStart) ? windowStart : arrival;
        long waiting = timeAxis.secondsBetween(arrival, serviceStart);
        long late = windowEnd != null && arrival.isAfter(windowEnd) ? timeAxis.secondsBetween(windowEnd, arrival) : 0;
        long excessiveWaiting = maxWaiting != null ? Math.max(0, waiting - maxWaiting) : 0;
        TimeWindowStatus status = late > 0 ? TimeWindowStatus.LATE
                : excessiveWaiting > 0 ? TimeWindowStatus.WAITING_TOO_LONG : TimeWindowStatus.OK;
        Location location = visit.getLocation();
        return new StopDto(
                visit.getId(), visit.getName(), location.getLat(), location.getLon(),
                leg, cumulativeDistance, cumulativeDriving,
                arrival, serviceStart, timeAxis.plusSeconds(serviceStart, visit.getServiceDurationSeconds()),
                windowStart, windowEnd, waiting, excessiveWaiting, late,
                status, visit.getDemand(), visit.getShipmentId(), visit.getStopType());
    }

    /**
     * Missions appairees cassees dans la solution renvoyee, recomptees sur l'ordre reel des tournees : en parcourant
     * une tournee, un enlevement dont le chargement n'a pas encore ete rencontre signale soit une extremite restee
     * sur un autre vehicule, soit un ordre inverse. Les missions a une seule extremite ne comptent jamais.
     */
    static int countPairingViolations(VehicleRoutePlan solution) {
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

    private static LegDto toLegDto(RoutingEngine.Leg leg, GeometryFormat format) {
        double[][] points = format == GeometryFormat.POINTS ? leg.geometry() : null;
        // Meme regle que /v1/routing/route : polyligne pour POINTS et POLYLINE, rien pour NONE.
        String polyline = format == GeometryFormat.NONE ? null : GeometryEncoder.encodePolyline(leg.geometry());
        return new LegDto(leg.distanceMeters(), leg.durationSeconds(), points, polyline);
    }
}
