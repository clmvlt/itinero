package bzh.stackbzh.org.data;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Un seul traitement lourd des donnees a la fois : chargement initial ({@code StartupOrchestrator}) ou mise a jour
 * ({@link DataUpdateService}). Avant, seul la mise a jour etait gardee : un cron declenche pendant le premier
 * telechargement (~2 h pour l'extrait OSM) relancait {@code download()} sur la meme cible et supprimait le
 * {@code .part} en cours d'ecriture.
 *
 * <p>Reentrant : le thread de demarrage, qui tient le verrou pendant l'initialisation, enchaine sur la verification
 * des mises a jour sans le relacher. Un autre thread qui le trouve pris abandonne ({@link #tryAcquire}) : on n'attend
 * jamais plusieurs heures qu'un traitement se termine.</p>
 */
@Component
public class DataLock {

    private final ReentrantLock lock = new ReentrantLock();
    private volatile String holder;

    /**
     * @param what libelle du traitement (affiche a qui trouve le verrou pris)
     * @return true si le verrou est obtenu (a rendre avec {@link #release()}), false s'il est tenu par un autre thread
     */
    public boolean tryAcquire(String what) {
        if (!lock.tryLock()) {
            return false;
        }
        if (lock.getHoldCount() == 1) {
            holder = what;
        }
        return true;
    }

    public void release() {
        if (lock.getHoldCount() == 1) {
            holder = null;
        }
        lock.unlock();
    }

    /** Traitement en cours (initialisation, mise a jour...), ou null si aucun. */
    public String holder() {
        return holder;
    }

    public boolean isHeld() {
        return lock.isLocked();
    }
}
