package bzh.stackbzh.org.optimization;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * Axe des temps d'une tournee. Les heures echangees ({@code departureTime}, fenetres horaires, heures de la reponse)
 * sont des {@code LocalDateTime} sans offset, lues dans le fuseau {@code app.optimization.zone} ; le solveur, lui,
 * ne connait que des offsets en secondes depuis l'heure de depart.
 *
 * <p>Tous les calculs passent par {@code ZonedDateTime} : une tournee qui traverse un changement d'heure garde des
 * durees reelles. L'horloge est injectee ({@link Clock}) pour que « maintenant » soit testable.
 */
@Component
public class TimeAxis {

    private final Clock clock;
    private final ZoneId zone;

    @Autowired
    TimeAxis(Clock clock, OptimizationProperties properties) {
        this(clock, properties.zone());
    }

    public TimeAxis(Clock clock, ZoneId zone) {
        this.clock = clock;
        this.zone = zone;
    }

    /**
     * Heure de depart de la tournee, tronquee a la seconde (les offsets sont en secondes entieres). Par defaut :
     * maintenant, dans le fuseau configure (avant : fuseau de la JVM, decalage de 1 a 2 h sur un serveur en UTC).
     */
    public LocalDateTime departureTime(LocalDateTime requested) {
        LocalDateTime t = requested != null ? requested : LocalDateTime.now(clock.withZone(zone));
        return t.truncatedTo(ChronoUnit.SECONDS);
    }

    /** Offset (s) d'un instant par rapport a l'origine ; null si l'instant est absent. Peut etre negatif. */
    public Long offsetSeconds(LocalDateTime origin, LocalDateTime instant) {
        return instant == null ? null : secondsBetween(origin, instant);
    }

    /** Secondes de temps reel entre deux heures locales du fuseau. */
    public long secondsBetween(LocalDateTime from, LocalDateTime to) {
        return Duration.between(from.atZone(zone), to.atZone(zone)).getSeconds();
    }

    /** {@code t} + {@code seconds} de temps reel, exprime en heure locale du fuseau. */
    public LocalDateTime plusSeconds(LocalDateTime t, long seconds) {
        return t.atZone(zone).plusSeconds(seconds).toLocalDateTime();
    }
}
