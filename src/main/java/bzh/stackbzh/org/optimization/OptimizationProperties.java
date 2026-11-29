package bzh.stackbzh.org.optimization;

import bzh.stackbzh.org.common.Zones;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.ZoneId;

/**
 * Configuration {@code app.optimization.*} (cf. {@code application.yml}, surchargee par variables d'environnement).
 * Les valeurs par defaut ici ne servent que si la cle manque du yml.
 *
 * @param maxWaitingSeconds   attente max (s) devant une fenetre horaire, si la requete n'en donne pas ; 0 = illimitee
 * @param zone                fuseau des heures echangees ({@code departureTime}, fenetres, heures de la reponse)
 * @param maxConcurrentSolves resolutions simultanees ({@code /optimize} + {@code /dispatch}) ; 0 = illimite
 * @param dispatch            budget de resolution de {@code /dispatch}
 * @param shipments           budget de resolution de {@code /optimize} avec missions appairees
 */
@Validated
@ConfigurationProperties("app.optimization")
public record OptimizationProperties(
        @DefaultValue("3600") int maxWaitingSeconds,
        @DefaultValue(Zones.PARIS_ID) @NotNull ZoneId zone,
        @DefaultValue("4") @Min(0) int maxConcurrentSolves,
        @DefaultValue @Valid Budget dispatch,
        @DefaultValue @Valid ShipmentsBudget shipments) {

    /** Budget de {@code /dispatch} : defaut 10 s, plafond 60 s. */
    public record Budget(@DefaultValue("10") @Min(1) int defaultSolvingSeconds,
                         @DefaultValue("60") @Min(1) int maxSolvingSeconds) {
    }

    /** Budget de {@code /optimize} avec missions : defaut 5 s, plafond 60 s. */
    public record ShipmentsBudget(@DefaultValue("5") @Min(1) int defaultSolvingSeconds,
                                  @DefaultValue("60") @Min(1) int maxSolvingSeconds) {
    }

    /** Budget effectif : demande, sinon defaut ; plafonne SILENCIEUSEMENT, jamais sous 1 s. */
    static int clamp(Integer requested, int defaultSeconds, int maxSeconds) {
        int max = Math.max(defaultSeconds, maxSeconds);
        int v = requested != null ? requested : defaultSeconds;
        return Math.max(1, Math.min(v, max));
    }
}
