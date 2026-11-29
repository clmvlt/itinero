package bzh.stackbzh.org.optimization.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** Partage par les reponses de {@code /v1/optimization/optimize} et {@code /dispatch}. */
@Schema(description = "Un segment routier : distance, duree et geometrie (selon geometryFormat).")
public record LegDto(
        @Schema(description = "Distance du segment, en metres.", example = "52300.0")
        double distanceMeters,
        @Schema(description = "Duree de conduite du segment, en secondes.", example = "4380")
        long durationSeconds,
        @Schema(description = "Trace en points [lat,lon]. Non nul uniquement si geometryFormat = POINTS.",
                example = "[[48.1173,-1.6778],[48.0,-1.7],[47.2184,-1.5536]]", nullable = true)
        double[][] geometry,
        @Schema(description = "Trace du segment en polyligne encodee (Google/OSRM, precision 5, ordre lat/lon). "
                + "Renseignee pour POINTS et POLYLINE (meme regle que `/v1/routing/route`), null si NONE.",
                example = "ydlrHnwfA~A_@dGsT", nullable = true)
        String geometryPolyline) {
}
