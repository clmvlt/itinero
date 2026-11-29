package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.common.InvalidRequestException;
import bzh.stackbzh.org.optimization.domain.StopType;
import bzh.stackbzh.org.optimization.dto.ShipmentDto;
import bzh.stackbzh.org.optimization.dto.VisitDto;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Un point a visiter avant verification : son identifiant definitif, son DTO, et son appairage eventuel
 * ({@code shipmentId} / {@code stopType} / identifiant de l'autre extremite, tous null pour un arret simple).
 */
record VisitSpec(String id, VisitDto dto, String shipmentId, StopType stopType, String pairedId) {

    /**
     * Aplatit les arrets simples et les missions appairees en une seule liste de points, en attribuant les
     * identifiants definitifs (ceux fournis, sinon auto-generes) et en reliant les deux extremites d'une mission.
     * Une mission a une seule extremite ne cree qu'un point, sans appairage : l'autre bout est le depot, qui
     * encadre deja la tournee.
     *
     * @throws InvalidRequestException si deux points portent le meme identifiant
     */
    static List<VisitSpec> of(List<VisitDto> visitDtos, List<ShipmentDto> shipmentDtos) {
        // Identifiants fournis par le client : un identifiant genere ne doit jamais en heurter un (avant, une
        // visite nommee "v1" suivie d'une visite sans identifiant donnait un 400 « duplique » incomprehensible).
        Set<String> taken = new HashSet<>();
        for (VisitDto dto : visitDtos) {
            addIfPresent(taken, dto.id());
        }
        for (ShipmentDto shipment : shipmentDtos) {
            addIfPresent(taken, shipment.id());
            if (shipment.pickup() != null) {
                addIfPresent(taken, shipment.pickup().id());
            }
            if (shipment.delivery() != null) {
                addIfPresent(taken, shipment.delivery().id());
            }
        }
        List<VisitSpec> specs = new ArrayList<>();
        int idx = 0;
        for (VisitDto dto : visitDtos) {
            specs.add(new VisitSpec(dto.id() != null ? dto.id() : generateId("v" + idx, taken), dto, null, null, null));
            idx++;
        }
        int shipmentIdx = 0;
        for (ShipmentDto shipment : shipmentDtos) {
            String shipmentId = shipment.id() != null ? shipment.id() : generateId("s" + shipmentIdx, taken);
            shipmentIdx++;
            String pickupId = endpointId(shipment.pickup(), shipmentId, "pickup", taken);
            String deliveryId = endpointId(shipment.delivery(), shipmentId, "delivery", taken);
            if (shipment.pickup() != null) {
                specs.add(new VisitSpec(pickupId, shipment.pickup(), shipmentId, StopType.PICKUP, deliveryId));
            }
            if (shipment.delivery() != null) {
                specs.add(new VisitSpec(deliveryId, shipment.delivery(), shipmentId, StopType.DELIVERY, pickupId));
            }
        }
        checkUniqueIds(specs);
        return specs;
    }

    private static String endpointId(VisitDto endpoint, String shipmentId, String suffix, Set<String> taken) {
        if (endpoint == null) {
            return null;
        }
        return endpoint.id() != null ? endpoint.id() : generateId(shipmentId + "-" + suffix, taken);
    }

    private static void addIfPresent(Set<String> ids, String id) {
        if (id != null) {
            ids.add(id);
        }
    }

    /** {@code base}, ou {@code base~2}, {@code base~3}... si deja pris ; l'identifiant retenu est reserve. */
    private static String generateId(String base, Set<String> taken) {
        String id = base;
        for (int n = 2; !taken.add(id); n++) {
            id = base + "~" + n;
        }
        return id;
    }

    /**
     * Les missions sont reliees PAR IDENTIFIANT et les visites retrouvent leur DTO par identifiant : un doublon
     * relierait la mauvaise extremite et fausserait silencieusement la reponse, mission ou pas (constate : une
     * tournee renvoyee 200 avec une distance fausse de 25 %).
     */
    private static void checkUniqueIds(List<VisitSpec> specs) {
        Set<String> seen = new HashSet<>();
        for (VisitSpec spec : specs) {
            if (!seen.add(spec.id())) {
                throw new InvalidRequestException("Identifiant de point duplique : '" + spec.id()
                        + "'. Chaque visite et chaque extremite de mission doit avoir un identifiant unique.");
            }
        }
    }
}
