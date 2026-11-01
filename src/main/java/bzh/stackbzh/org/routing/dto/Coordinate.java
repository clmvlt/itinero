package bzh.stackbzh.org.routing.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Point geographique en coordonnees WGS84.")
public record Coordinate(
        @Schema(description = "Latitude en degres decimaux, dans [-90, 90].", example = "48.1173",
                minimum = "-90", maximum = "90", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
        @Schema(description = "Longitude en degres decimaux, dans [-180, 180].", example = "-1.6778",
                minimum = "-180", maximum = "180", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lon) {
}
