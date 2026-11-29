package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.common.InvalidRequestException;
import bzh.stackbzh.org.optimization.dto.ShipmentDto;
import bzh.stackbzh.org.optimization.dto.VisitDto;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Identifiants des points : ceux fournis sont gardes, ceux generes ne heurtent jamais un identifiant fourni. */
class VisitSpecTest {

    private static VisitDto visit(String id) {
        return new VisitDto(id, null, 48.1, -1.6, null, null, null, null);
    }

    @Test
    void generatedIdsNeverCollideWithClientIds() {
        // Avant : la 2e visite recevait "v1", deja pris par la 1re -> 400 « identifiant duplique » incomprehensible.
        List<OptimizationService.VisitSpec> specs = OptimizationService.toSpecs(
                List.of(visit("v1"), visit(null), visit(null)), List.of());
        List<String> ids = specs.stream().map(OptimizationService.VisitSpec::id).toList();
        assertEquals(3, new HashSet<>(ids).size(), ids.toString());
        assertEquals("v1", ids.get(0));
        assertEquals("v1~2", ids.get(1));
        assertEquals("v2", ids.get(2));
    }

    @Test
    void generatedShipmentEndpointIdsAvoidClientIds() {
        ShipmentDto shipment = new ShipmentDto(null, null, visit(null), visit(null));
        List<OptimizationService.VisitSpec> specs = OptimizationService.toSpecs(
                List.of(visit("s0-pickup")), List.of(shipment));
        assertEquals(List.of("s0-pickup", "s0-pickup~2", "s0-delivery"),
                specs.stream().map(OptimizationService.VisitSpec::id).toList());
        assertEquals("s0-delivery", specs.get(1).pairedId());
        assertEquals("s0-pickup~2", specs.get(2).pairedId());
    }

    @Test
    void duplicateClientIdsAreRejected() {
        InvalidRequestException e = assertThrows(InvalidRequestException.class,
                () -> OptimizationService.toSpecs(List.of(visit("a"), visit("a")), List.of()));
        assertEquals("Identifiant de point duplique : 'a'. Chaque visite et chaque extremite de mission doit avoir "
                + "un identifiant unique.", e.getMessage());
    }
}
