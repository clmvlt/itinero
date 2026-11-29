package bzh.stackbzh.org.data;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration {@code app.data.*} : telechargement et mise a jour des fichiers de donnees (cf.
 * {@code application.yml}, surchargee par variables d'environnement). Les fichiers et URL eux-memes sont dans
 * {@code app.routing.*} et {@code app.geocoding.*}.
 *
 * @param autoDownload telecharger les fichiers manquants et les mettre a jour ; false = donnees figees
 * @param updateCron   expression cron Spring (6 champs, fuseau Europe/Paris) de la mise a jour planifiee
 * @param updateOnStart verifier une version plus recente au demarrage, une fois les moteurs charges
 * @param download     reprise et garde-fous des transferts
 */
@Validated
@ConfigurationProperties("app.data")
public record DataProperties(
        @DefaultValue("true") boolean autoDownload,
        @DefaultValue("0 0 8 * * SUN") @NotBlank String updateCron,
        @DefaultValue("true") boolean updateOnStart,
        @DefaultValue @Valid Download download) {

    /**
     * @param maxAttempts         echecs consecutifs SANS progression toleres avant d'abandonner
     * @param retryDelaySeconds   attente avant la premiere nouvelle tentative (doublee ensuite)
     * @param stallTimeoutSeconds inactivite (aucun octet recu) au-dela de laquelle la connexion est coupee
     */
    public record Download(@DefaultValue("5") @Min(1) int maxAttempts,
                           @DefaultValue("15") @Min(0) long retryDelaySeconds,
                           @DefaultValue("180") @Min(1) long stallTimeoutSeconds) {
    }
}
