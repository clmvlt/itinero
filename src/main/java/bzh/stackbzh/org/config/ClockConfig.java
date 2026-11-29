package bzh.stackbzh.org.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Horloge de l'application, injectee la ou « maintenant » compte dans un resultat (heure de depart par defaut d'une
 * tournee) : un test peut ainsi la figer ({@code Clock.fixed}). Le fuseau est fixe par chaque usage, pas ici.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
