package bzh.stackbzh.org.routing;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration {@code app.routing.*} (cf. {@code application.yml}, surchargee par variables d'environnement).
 * Partagee avec le chargement des donnees ({@code osmFile}, {@code osmUrl}, {@code graphCache}) et le geocoding
 * (les points d'interet sont lus dans le meme {@code .osm.pbf}).
 *
 * @param osmFile               extrait OSM ({@code .osm.pbf})
 * @param osmUrl                URL de telechargement de l'extrait
 * @param graphCache            dossier du graphe GraphHopper construit
 * @param profile               profil GraphHopper ({@code car})
 * @param useCh                 Contraction Hierarchies (requetes rapides, construction plus longue)
 * @param maxSnapDistanceMeters distance max (m) d'un point a la route la plus proche ; 0 = pas de limite
 * @param maxMatrixPoints       plafond de points d'une matrice (et donc d'une optimisation, depot compris)
 * @param matrixThreads         threads du calcul de matrice ; 0 = nombre de coeurs
 * @param maxConcurrentMatrices matrices simultanees sur {@code /matrix} ; 0 = illimite
 */
@Validated
@ConfigurationProperties("app.routing")
public record RoutingProperties(
        @DefaultValue("data/france-latest.osm.pbf") @NotBlank String osmFile,
        @DefaultValue("https://download.geofabrik.de/europe/france/france-latest.osm.pbf") String osmUrl,
        @DefaultValue("data/graph-cache") @NotBlank String graphCache,
        @DefaultValue("car") @NotBlank String profile,
        @DefaultValue("true") boolean useCh,
        @DefaultValue("1000") @PositiveOrZero double maxSnapDistanceMeters,
        @DefaultValue("300") @Min(2) int maxMatrixPoints,
        @DefaultValue("0") @Min(0) int matrixThreads,
        @DefaultValue("4") @Min(0) int maxConcurrentMatrices) {
}
