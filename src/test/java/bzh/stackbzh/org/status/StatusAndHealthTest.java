package bzh.stackbzh.org.status;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.routing.RoutingEngine;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Etat global de {@code /status} et sante par moteur de {@code /actuator/health}. */
class StatusAndHealthTest {

    private static StatusRegistry.ComponentInfo c(String name, ComponentState state) {
        return new StatusRegistry.ComponentInfo(name, state, "", 0);
    }

    @Test
    void overallStatus() {
        assertEquals("STARTING", StatusController.computeOverall(List.of()));
        assertEquals("UP", StatusController.computeOverall(List.of(
                c(RoutingEngine.COMPONENT, ComponentState.READY), c(AddressSearchService.COMPONENT, ComponentState.READY),
                c(AddressSearchService.POI_COMPONENT, ComponentState.DISABLED))), "POI facultatifs");
        assertEquals("STARTING", StatusController.computeOverall(List.of(
                c(RoutingEngine.COMPONENT, ComponentState.INITIALIZING),
                c(AddressSearchService.COMPONENT, ComponentState.READY))));
        assertEquals("DEGRADED", StatusController.computeOverall(List.of(
                c(RoutingEngine.COMPONENT, ComponentState.READY), c(AddressSearchService.COMPONENT, ComponentState.ERROR))));
        // Le defaut corrige : tout DISABLED (aucune donnee) repondait « UP » alors que chaque appel renvoyait 503.
        assertEquals("DEGRADED", StatusController.computeOverall(List.of(
                c(RoutingEngine.COMPONENT, ComponentState.DISABLED),
                c(AddressSearchService.COMPONENT, ComponentState.DISABLED))));
    }

    @Test
    void engineHealthMapsComponentStates() {
        StatusRegistry registry = new StatusRegistry();
        assertEquals(Status.OUT_OF_SERVICE, EngineHealthConfig.health(registry, RoutingEngine.COMPONENT, false).getStatus(),
                "pas encore enregistre = pas pret");
        registry.setComponent(RoutingEngine.COMPONENT, ComponentState.READY, "pret");
        assertEquals(Status.UP, EngineHealthConfig.health(registry, RoutingEngine.COMPONENT, false).getStatus());
        registry.setComponent(RoutingEngine.COMPONENT, ComponentState.INITIALIZING, "reconstruction");
        assertEquals(Status.OUT_OF_SERVICE, EngineHealthConfig.health(registry, RoutingEngine.COMPONENT, false).getStatus());
        registry.setComponent(RoutingEngine.COMPONENT, ComponentState.ERROR, "echec");
        assertEquals(Status.DOWN, EngineHealthConfig.health(registry, RoutingEngine.COMPONENT, false).getStatus());
        registry.setComponent(RoutingEngine.COMPONENT, ComponentState.DISABLED, "donnees absentes");
        assertEquals(Status.OUT_OF_SERVICE, EngineHealthConfig.health(registry, RoutingEngine.COMPONENT, false).getStatus());
    }

    @Test
    void optionalPoiNeverDegradesTheAggregate() {
        StatusRegistry registry = new StatusRegistry();
        registry.setComponent(AddressSearchService.POI_COMPONENT, ComponentState.ERROR, "echec");
        assertEquals(Status.UNKNOWN,
                EngineHealthConfig.health(registry, AddressSearchService.POI_COMPONENT, true).getStatus());
    }
}
