package bzh.stackbzh.org.status;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.routing.RoutingEngine;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Sante de chaque moteur pour {@code /actuator/health} (et le groupe {@code readiness}), lue dans le
 * {@link StatusRegistry} que tient deja le chargement asynchrone. Contrairement a {@code GET /status} (toujours 200,
 * pour le tableau de bord), le code HTTP dit ici si l'API peut servir : un superviseur ou un load balancer n'a pas a
 * interpreter un JSON.
 *
 * <ul>
 *   <li>{@code READY} -> {@code UP} ;</li>
 *   <li>chargement en cours (WAITING, DOWNLOADING, INITIALIZING) ou donnees absentes (DISABLED) ->
 *       {@code OUT_OF_SERVICE} (503) : les endpoints du moteur repondent 503 ;</li>
 *   <li>{@code ERROR} -> {@code DOWN} (503) ;</li>
 *   <li>points d'interet : facultatifs (la recherche d'adresse marche sans eux), donc jamais en dessous de
 *       {@code UNKNOWN}, qui ne degrade pas l'etat global.</li>
 * </ul>
 * Les noms des indicateurs viennent des noms de beans : {@code routing}, {@code geocoding}, {@code poi}.
 */
@Configuration
public class EngineHealthConfig {

    @Bean
    HealthIndicator routingHealthIndicator(StatusRegistry registry) {
        return () -> health(registry, RoutingEngine.COMPONENT, false);
    }

    @Bean
    HealthIndicator geocodingHealthIndicator(StatusRegistry registry) {
        return () -> health(registry, AddressSearchService.COMPONENT, false);
    }

    @Bean
    HealthIndicator poiHealthIndicator(StatusRegistry registry) {
        return () -> health(registry, AddressSearchService.POI_COMPONENT, true);
    }

    static Health health(StatusRegistry registry, String component, boolean optional) {
        StatusRegistry.ComponentInfo info = registry.components().stream()
                .filter(c -> c.name().equals(component)).findFirst().orElse(null);
        if (info == null) {
            return Health.status(optional ? Status.UNKNOWN : Status.OUT_OF_SERVICE)
                    .withDetail("state", "WAITING").withDetail("detail", "Chargement pas encore commence.").build();
        }
        Status status = switch (info.state()) {
            case READY -> Status.UP;
            case ERROR -> optional ? Status.UNKNOWN : Status.DOWN;
            default -> optional ? Status.UNKNOWN : Status.OUT_OF_SERVICE;
        };
        return Health.status(status).withDetail("state", info.state().name())
                .withDetail("detail", info.detail() == null ? "" : info.detail()).build();
    }
}
