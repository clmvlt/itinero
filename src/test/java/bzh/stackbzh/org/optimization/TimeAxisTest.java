package bzh.stackbzh.org.optimization;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TimeAxisTest {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    @Test
    void defaultDepartureIsNowInTheConfiguredZoneNotTheJvmOne() {
        // 06:30:15.7 UTC le 15 juin = 08:30:15 a Paris (UTC+2), tronque a la seconde.
        Clock clock = Clock.fixed(Instant.parse("2026-06-15T06:30:15.700Z"), ZoneOffset.UTC);
        TimeAxis axis = new TimeAxis(clock, PARIS);
        assertEquals(LocalDateTime.of(2026, 6, 15, 8, 30, 15), axis.departureTime(null));
        LocalDateTime requested = LocalDateTime.of(2026, 6, 15, 20, 0, 0, 500);
        assertEquals(LocalDateTime.of(2026, 6, 15, 20, 0, 0), axis.departureTime(requested));
    }

    @Test
    void durationsAcrossTheDaylightSavingChangeAreRealSeconds() {
        TimeAxis axis = new TimeAxis(Clock.systemUTC(), PARIS);
        // Nuit du passage a l'heure d'hiver (25/10/2026, 3h -> 2h) : de 1h a 4h locales = 4 h reelles.
        LocalDateTime from = LocalDateTime.of(2026, 10, 25, 1, 0);
        LocalDateTime to = LocalDateTime.of(2026, 10, 25, 4, 0);
        assertEquals(4 * 3600, axis.secondsBetween(from, to));
        assertEquals(to, axis.plusSeconds(from, 4 * 3600));
        assertNull(axis.offsetSeconds(from, null));
        assertEquals(-3600L, axis.offsetSeconds(from, LocalDateTime.of(2026, 10, 25, 0, 0)));
    }
}
