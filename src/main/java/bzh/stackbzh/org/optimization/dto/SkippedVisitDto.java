package bzh.stackbzh.org.optimization.dto;

import bzh.stackbzh.org.optimization.domain.StopType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Partage par les reponses de {@code /v1/optimization/optimize} et {@code /dispatch}. */
@Schema(description = "Visite ecartee de l'optimisation, avec le motif. N'apparait dans aucune tournee.")
public record SkippedVisitDto(
        @Schema(description = "Identifiant de la visite : celui fourni en requete (`visits[].id`, "
                + "`shipments[].pickup.id`...), ou l'identifiant genere (`v<index>`, `s<index>-pickup`...). "
                + "(v0 : `visitId`.)", example = "A")
        String id,
        @Schema(description = "Libelle de la visite (tel que fourni).", example = "Client A", nullable = true)
        String name,
        @Schema(description = "Latitude fournie.", example = "47.2184")
        double lat,
        @Schema(description = "Longitude fournie.", example = "-1.5536")
        double lon,
        @Schema(description = "Motif d'exclusion (voir l'enum `SkipReason`).", example = "TOO_FAR")
        SkipReason reason,
        @Schema(description = "Distance (m) jusqu'a la route la plus proche. Renseignee pour `TOO_FAR` ; "
                + "null pour `UNROUTABLE` (aucune route trouvee) et `PAIRED_POINT_SKIPPED`.",
                example = "1830.0", nullable = true)
        Double snapDistanceMeters,
        @Schema(description = "Identifiant de la mission dont ce point est une extremite. null pour un arret "
                + "simple (issu de `visits`).", example = "M1", nullable = true)
        String shipmentId,
        @Schema(description = "Role du point dans sa mission : `PICKUP` (chargement) ou `DELIVERY` "
                + "(enlevement). Absent (null) pour un arret simple.", example = "PICKUP")
        StopType stopType) {
}
