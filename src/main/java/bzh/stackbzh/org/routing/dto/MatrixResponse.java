package bzh.stackbzh.org.routing.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Matrices NxN des temps de trajet et des distances routieres entre les points fournis, dans "
        + "l'ordre de la requete. Indices : `[i][j]` = trajet du point i vers le point j (peut etre asymetrique a cause "
        + "des sens uniques). Diagonale = 0.")
public record MatrixResponse(
        @Schema(description = "Nombre de points (N) = taille de chaque dimension des matrices.", example = "3")
        int size,
        @Schema(description = "Temps de trajet en secondes : `durationSeconds[i][j]` = duree du point i au point j. "
                + "(v0 : `durationsSeconds`.)",
                example = "[[0,4380,9200],[4350,0,8100],[9150,8050,0]]")
        long[][] durationSeconds,
        @Schema(description = "Distance routiere en metres (arrondie au decimetre) : `distanceMeters[i][j]` = distance "
                + "du point i au point j par le meme itineraire que `durationSeconds[i][j]`.",
                example = "[[0.0,52300.4,104532.0],[52190.8,0.0,61200.0],[104410.2,61150.6,0.0]]")
        double[][] distanceMeters) {
}
