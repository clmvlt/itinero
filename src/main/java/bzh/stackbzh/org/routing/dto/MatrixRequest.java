package bzh.stackbzh.org.routing.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

@Schema(description = "Demande de matrice de temps entre N points.")
public record MatrixRequest(
        @Schema(description = "Liste des points, au moins 1. L'ordre est conserve dans la matrice resultat. Le plafond "
                + "effectif est `app.routing.max-matrix-points` (300 par defaut, cout quadratique : N points = N x N "
                + "routages) ; au-dela : 400. La validation accepte jusqu'a 1000 points pour un serveur configure plus haut.", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotEmpty @Size(max = 1000) List<@Valid Coordinate> points) {
}
