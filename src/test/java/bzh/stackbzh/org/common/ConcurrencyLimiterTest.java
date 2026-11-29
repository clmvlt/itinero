package bzh.stackbzh.org.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrencyLimiterTest {

    @Test
    void refusesBeyondTheLimitAndReleasesOnClose() {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("optimisation(s)", 2);
        try (ConcurrencyLimiter.Permit a = limiter.acquire(); ConcurrencyLimiter.Permit b = limiter.acquire()) {
            ConcurrencyLimiter.TooManyRequestsException e = assertThrows(ConcurrencyLimiter.TooManyRequestsException.class,
                    limiter::acquire);
            assertTrue(e.getMessage().contains("2 optimisation(s)"), e.getMessage());
        }
        assertEquals(2, limiter.available(), "les places sont rendues, meme apres une exception");
        assertThrows(IllegalStateException.class, () -> {
            try (ConcurrencyLimiter.Permit p = limiter.acquire()) {
                throw new IllegalStateException("echec de la resolution");
            }
        });
        assertEquals(2, limiter.available());
    }

    @Test
    void zeroMeansUnlimited() {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("matrice(s)", 0);
        for (int i = 0; i < 100; i++) {
            limiter.acquire();
        }
        assertEquals(Integer.MAX_VALUE, limiter.available());
    }
}
