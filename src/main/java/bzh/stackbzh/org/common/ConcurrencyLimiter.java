package bzh.stackbzh.org.common;

import java.util.concurrent.Semaphore;

/**
 * Nombre maximal de traitements lourds simultanes (resolution Timefold, matrice N x N). Au-dela, la requete est
 * refusee tout de suite en <b>429</b> ({@link TooManyRequestsException}) au lieu d'attendre : avant, les solveurs
 * s'empilaient dans la file du {@code SolverManager} pendant que les threads Tomcat restaient bloques, jusqu'a
 * epuiser le pool HTTP (plus rien ne repondait, pas meme {@code /status}).
 *
 * <p>Usage : {@code try (ConcurrencyLimiter.Permit permit = limiter.acquire()) { ... }}.</p>
 */
public final class ConcurrencyLimiter {

    /** Delai conseille au client avant de reessayer (en-tete {@code Retry-After}). */
    public static final int RETRY_AFTER_SECONDS = 5;

    private final String what;
    private final int max;
    private final Semaphore permits;

    /** @param max nombre de traitements simultanes ; 0 ou moins = illimite */
    public ConcurrencyLimiter(String what, int max) {
        this.what = what;
        this.max = max;
        this.permits = max > 0 ? new Semaphore(max) : null;
    }

    /** Reserve une place, ou leve {@link TooManyRequestsException} si toutes sont prises. */
    public Permit acquire() {
        if (permits == null) {
            return () -> { };
        }
        if (!permits.tryAcquire()) {
            throw new TooManyRequestsException("Serveur occupe : " + max + " " + what
                    + " deja en cours (limite atteinte). Reessayer dans quelques secondes.");
        }
        return permits::release;
    }

    /** Places libres (illimite = {@link Integer#MAX_VALUE}). */
    public int available() {
        return permits == null ? Integer.MAX_VALUE : permits.availablePermits();
    }

    /** Une place reservee, rendue a la fermeture. */
    @FunctionalInterface
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    /** Limite de traitements simultanes atteinte : 429, avec {@code Retry-After}. */
    public static class TooManyRequestsException extends RuntimeException {
        public TooManyRequestsException(String message) {
            super(message);
        }
    }
}
