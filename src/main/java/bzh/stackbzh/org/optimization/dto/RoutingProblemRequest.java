package bzh.stackbzh.org.optimization.dto;

import bzh.stackbzh.org.routing.dto.Coordinate;
import bzh.stackbzh.org.routing.dto.GeometryFormat;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Ce que {@link OptimizeRequest} et {@link DispatchRequest} ont en commun : le service traite les deux par le meme
 * pipeline. Les valeurs par defaut ({@code resolved...}) sont definies ici, une seule fois.
 *
 * <p>Aucune methode ici ne commence par {@code get}/{@code is} : Jackson et springdoc n'y voient donc pas de
 * propriete supplementaire. La regle « au moins une visite ou une mission » reste un {@code @AssertTrue} dans chaque
 * record, ou springdoc lit son {@code @Schema(hidden = true)}.
 */
public interface RoutingProblemRequest {

    Coordinate depot();

    Integer vehicleCapacity();

    LocalDateTime departureTime();

    Integer maxWaitingSeconds();

    Integer maxSolvingSeconds();

    GeometryFormat geometryFormat();

    List<VisitDto> visits();

    List<ShipmentDto> shipments();

    /** Nombre de vehicules effectif (au moins 1). */
    int resolvedVehicleCount();

    default List<VisitDto> resolvedVisits() {
        return visits() != null ? visits() : List.of();
    }

    default List<ShipmentDto> resolvedShipments() {
        return shipments() != null ? shipments() : List.of();
    }

    default GeometryFormat resolvedGeometryFormat() {
        return geometryFormat() != null ? geometryFormat() : GeometryFormat.POINTS;
    }

    /** true si au moins une mission a REELLEMENT deux extremites (donc impose un ordre au solveur). */
    default boolean hasPairedShipment() {
        return resolvedShipments().stream().anyMatch(ShipmentDto::isPaired);
    }

    /** Corps du {@code @AssertTrue} de chaque record. */
    default boolean hasAnyPoint() {
        return !resolvedVisits().isEmpty() || !resolvedShipments().isEmpty();
    }
}
