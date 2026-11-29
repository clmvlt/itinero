package bzh.stackbzh.org.geocoding;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration {@code app.geocoding.*} (cf. {@code application.yml}, surchargee par variables d'environnement).
 *
 * @param banFile              fichier BAN ({@code .csv.gz})
 * @param banUrl               URL de telechargement de la BAN
 * @param indexDir             dossier de l'index Lucene des adresses
 * @param rebuildOnStart       reconstruire l'index a chaque demarrage
 * @param proximityScaleMeters distance (m) a laquelle le biais de proximite divise le score par deux
 * @param cacheMaxResults      resultats gardes en cache (somme des tailles des reponses) ; 0 = pas de cache
 * @param poi                  points d'interet (index separe, facultatif)
 */
@Validated
@ConfigurationProperties("app.geocoding")
public record GeocodingProperties(
        @DefaultValue("data/adresses-france.csv.gz") @NotBlank String banFile,
        @DefaultValue("https://adresse.data.gouv.fr/data/ban/adresses/latest/csv/adresses-france.csv.gz") String banUrl,
        @DefaultValue("data/address-index") @NotBlank String indexDir,
        @DefaultValue("false") boolean rebuildOnStart,
        @DefaultValue("10000") @Positive double proximityScaleMeters,
        @DefaultValue("100000") @Min(0) long cacheMaxResults,
        @DefaultValue @Valid Poi poi) {

    /**
     * @param enabled       extraire et indexer les points d'interet du {@code .osm.pbf}
     * @param indexDir      dossier de l'index Lucene des POI
     * @param workerThreads threads de lecture du {@code .osm.pbf}
     */
    public record Poi(@DefaultValue("true") boolean enabled,
                      @DefaultValue("data/poi-index") @NotBlank String indexDir,
                      @DefaultValue("4") @Min(1) int workerThreads) {
    }
}
