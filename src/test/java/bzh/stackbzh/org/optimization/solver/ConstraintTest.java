package bzh.stackbzh.org.optimization.solver;

import ai.timefold.solver.core.api.score.stream.test.ConstraintVerifier;
import bzh.stackbzh.org.optimization.domain.Location;
import bzh.stackbzh.org.optimization.domain.StopType;
import bzh.stackbzh.org.optimization.domain.Vehicle;
import bzh.stackbzh.org.optimization.domain.VehicleRoutePlan;
import bzh.stackbzh.org.optimization.domain.Visit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Chaque contrainte isolee, sur une solution construite a la main : rapide, deterministe, et la valeur exacte de la
 * penalite est verifiee (c'est ce qui manquait pour voir que la capacite valait une seconde de retard).
 *
 * <p>Matrice : 100 s entre deux points quelconques (depot compris).</p>
 */
class ConstraintTest {

    private final ConstraintVerifier<VehicleRoutingConstraintProvider, VehicleRoutePlan> verifier =
            ConstraintVerifier.build(new VehicleRoutingConstraintProvider(), VehicleRoutePlan.class, Vehicle.class,
                    Visit.class);

    private final List<Location> locations = new ArrayList<>();
    private Location depot;

    @BeforeEach
    void setUp() {
        depot = location("depot");
    }

    private Location location(String id) {
        Location loc = new Location(id, 48, -1);
        locations.add(loc);
        return loc;
    }

    /** Matrice uniforme de 100 s, a appeler une fois toutes les locations creees. */
    private void wireMatrix() {
        for (Location from : locations) {
            Map<String, Long> times = new HashMap<>();
            for (Location to : locations) {
                times.put(to.getId(), from == to ? 0L : 100L);
            }
            from.setDrivingTimeSeconds(times);
        }
    }

    private Visit visit(String id, int demand, Long minStart, Long maxStart, Long maxWaiting) {
        return new Visit(id, id, location("loc-" + id), demand, 0, minStart, maxStart, maxWaiting);
    }

    private static VehicleRoutePlan plan(List<Vehicle> vehicles, Visit... visits) {
        return new VehicleRoutePlan(vehicles, List.of(visits));
    }

    @Test
    void capacityOverflowCostsOneDayPerUnit() {
        Visit a = visit("a", 2, null, null, null);
        Visit b = visit("b", 3, null, null, null);
        wireMatrix();
        Vehicle v = new Vehicle("v1", 2, depot);
        v.setVisits(new ArrayList<>(List.of(a, b)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::vehicleCapacity)
                .givenSolution(plan(List.of(v), a, b))
                .settingAllShadowVariables()
                .penalizesBy(3 * VehicleRoutingConstraintProvider.CAPACITY_PENALTY_SECONDS);
    }

    @Test
    void oneUnitOverCapacityWeighsMoreThanHoursOfLateness() {
        // Le defaut corrige : une unite de trop valait 1 point dur, autant qu'UNE seconde de retard.
        assertTrue(VehicleRoutingConstraintProvider.CAPACITY_PENALTY_SECONDS >= 12 * 3600);
    }

    @Test
    void respectedCapacityIsNotPenalized() {
        Visit a = visit("a", 2, null, null, null);
        wireMatrix();
        Vehicle v = new Vehicle("v1", 2, depot);
        v.setVisits(new ArrayList<>(List.of(a)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::vehicleCapacity)
                .givenSolution(plan(List.of(v), a))
                .settingAllShadowVariables()
                .penalizesBy(0);
    }

    @Test
    void latenessIsPenalizedInSeconds() {
        // Arrivee a 100 s, fenetre fermee a 40 s : 60 s de retard.
        Visit a = visit("a", 0, null, 40L, null);
        wireMatrix();
        Vehicle v = new Vehicle("v1", 10, depot);
        v.setVisits(new ArrayList<>(List.of(a)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::arrivalAfterTimeWindowEnd)
                .givenSolution(plan(List.of(v), a))
                .settingAllShadowVariables()
                .penalizesBy(60);
    }

    @Test
    void waitingBeyondTheLimitIsPenalizedForTheExcessOnly() {
        // Arrivee a 100 s, ouverture a 5000 s : 4900 s d'attente pour 3600 toleres.
        Visit a = visit("a", 0, 5000L, null, 3600L);
        wireMatrix();
        Vehicle v = new Vehicle("v1", 10, depot);
        v.setVisits(new ArrayList<>(List.of(a)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::waitingExceedsMax)
                .givenSolution(plan(List.of(v), a))
                .settingAllShadowVariables()
                .penalizesBy(1300);
        verifier.verifyThat(VehicleRoutingConstraintProvider::minimizeWaitingTime)
                .givenSolution(plan(List.of(v), a))
                .settingAllShadowVariables()
                .penalizesBy(4900);
    }

    @Test
    void splitShipmentIsPenalized() {
        Visit pickup = visit("p", 0, null, null, null);
        Visit delivery = visit("d", 0, null, null, null);
        pair(pickup, delivery);
        wireMatrix();
        Vehicle v1 = new Vehicle("v1", 10, depot);
        Vehicle v2 = new Vehicle("v2", 10, depot);
        v1.setVisits(new ArrayList<>(List.of(pickup)));
        v2.setVisits(new ArrayList<>(List.of(delivery)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::shipmentPairSplit)
                .givenSolution(plan(List.of(v1, v2), pickup, delivery))
                .settingAllShadowVariables()
                .penalizesBy(172_800);
    }

    @Test
    void deliveryBeforePickupIsPenalizedWithAGradient() {
        Visit pickup = visit("p", 0, null, null, null);
        Visit delivery = visit("d", 0, null, null, null);
        Visit other = visit("o", 0, null, null, null);
        pair(pickup, delivery);
        wireMatrix();
        Vehicle v = new Vehicle("v1", 10, depot);
        v.setVisits(new ArrayList<>(List.of(delivery, other, pickup)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::shipmentPrecedence)
                .givenSolution(plan(List.of(v), pickup, delivery, other))
                .settingAllShadowVariables()
                .penalizesBy(86_400 + 2 * 60);
        verifier.verifyThat(VehicleRoutingConstraintProvider::shipmentPairSplit)
                .givenSolution(plan(List.of(v), pickup, delivery, other))
                .settingAllShadowVariables()
                .penalizesBy(0);
    }

    @Test
    void drivingTimeIncludesTheReturnToTheDepot() {
        Visit a = visit("a", 0, null, null, null);
        Visit b = visit("b", 0, null, null, null);
        wireMatrix();
        Vehicle v = new Vehicle("v1", 10, depot);
        Vehicle idle = new Vehicle("v2", 10, depot);
        v.setVisits(new ArrayList<>(List.of(a, b)));
        idle.setVisits(new ArrayList<>());
        verifier.verifyThat(VehicleRoutingConstraintProvider::minimizeDrivingTime)
                .givenSolution(plan(List.of(v, idle), a, b))
                .settingAllShadowVariables()
                .penalizesBy(300);
    }

    @Test
    void balanceAppliesOnlyToDispatchVehicles() {
        Visit a = visit("a", 0, null, null, null);
        wireMatrix();
        Vehicle optimize = new Vehicle("v1", 10, depot, 0, false);
        optimize.setVisits(new ArrayList<>(List.of(a)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::balanceTourDurations)
                .givenSolution(plan(List.of(optimize), a))
                .settingAllShadowVariables()
                .penalizesBy(0);

        Visit b = visit("b", 0, null, null, null);
        wireMatrix();
        Vehicle dispatch = new Vehicle("v2", 10, depot, 0, true);
        dispatch.setVisits(new ArrayList<>(List.of(b)));
        verifier.verifyThat(VehicleRoutingConstraintProvider::balanceTourDurations)
                .givenSolution(plan(List.of(dispatch), b))
                .settingAllShadowVariables()
                .penalizesBy(200L * 200L);
    }

    private static void pair(Visit pickup, Visit delivery) {
        pickup.setShipment("s1", StopType.PICKUP);
        delivery.setShipment("s1", StopType.DELIVERY);
        pickup.setPairedVisit(delivery);
        delivery.setPairedVisit(pickup);
    }
}
