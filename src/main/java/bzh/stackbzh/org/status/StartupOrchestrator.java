package bzh.stackbzh.org.status;

import bzh.stackbzh.org.common.Errors;
import bzh.stackbzh.org.data.DataBootstrap;
import bzh.stackbzh.org.data.DataDownloadService.DownloadResult;
import bzh.stackbzh.org.data.DataLock;
import bzh.stackbzh.org.data.DataUpdateService;
import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.routing.RoutingEngine;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Chargement asynchrone des donnees apres le demarrage de Tomcat, dans l'ordre (RAM maitrisee) :
 * telechargement initial OSM si absent -> graphe routier -> telechargement initial BAN si absent
 * -> index d'adresses -> index des points d'interet (la recherche d'adresse est deja servie pendant sa
 * construction) -> puis {@link DataUpdateService#runOnStartup} (verification qu'une version
 * plus recente n'est pas publiee, mise a jour + compte rendu Discord le cas echeant). L'API est
 * donc servie avec les donnees existantes pendant qu'une eventuelle mise a jour se telecharge.
 *
 * <p>Tout le chargement tient le {@link DataLock} : un cron declenche pendant le telechargement initial est ignore au
 * lieu de telecharger le meme fichier en parallele.</p>
 */
@Component
public class StartupOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(StartupOrchestrator.class);

    private final DataBootstrap dataBootstrap;
    private final RoutingEngine routingEngine;
    private final AddressSearchService addressSearchService;
    private final DataUpdateService dataUpdateService;
    private final StatusRegistry status;
    private final DataLock dataLock;
    private volatile Thread worker;

    public StartupOrchestrator(DataBootstrap dataBootstrap, RoutingEngine routingEngine,
                               AddressSearchService addressSearchService, DataUpdateService dataUpdateService,
                               StatusRegistry status, DataLock dataLock) {
        this.dataBootstrap = dataBootstrap;
        this.routingEngine = routingEngine;
        this.addressSearchService = addressSearchService;
        this.dataUpdateService = dataUpdateService;
        this.status = status;
        this.dataLock = dataLock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        status.setComponent(RoutingEngine.COMPONENT, ComponentState.WAITING, "En attente de chargement...");
        status.setComponent(AddressSearchService.COMPONENT, ComponentState.WAITING, "En attente de chargement...");
        status.setComponent(AddressSearchService.POI_COMPONENT, ComponentState.WAITING, "En attente de chargement...");

        Thread thread = new Thread(this::loadAll, "startup-init");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    /** Arret pendant le chargement : un telechargement en cours (sommeil entre deux tentatives, lecture) s'interrompt. */
    @PreDestroy
    void stop() {
        Thread thread = worker;
        if (thread != null && thread.isAlive()) {
            log.info("Arret de l'application : interruption du chargement des donnees en cours.");
            thread.interrupt();
        }
    }

    private void loadAll() {
        if (!dataLock.tryAcquire("chargement initial des donnees")) {
            // Impossible en pratique (premier traitement lance), mais ne jamais travailler sans le verrou.
            log.error("Chargement des donnees impossible : {} deja en cours.", dataLock.holder());
            return;
        }
        try {
            log.info("Chargement asynchrone des donnees : debut.");
            DownloadResult osmInitial = step(RoutingEngine.COMPONENT, "Initialisation du routing", () -> {
                DownloadResult result = dataBootstrap.ensureOsm();
                routingEngine.initialize();
                return result;
            });
            DownloadResult banInitial = step(AddressSearchService.COMPONENT, "Initialisation du geocoding", () -> {
                DownloadResult result = dataBootstrap.ensureBan();
                addressSearchService.initialize();
                return result;
            });
            step(AddressSearchService.POI_COMPONENT, "Initialisation des points d'interet", () -> {
                addressSearchService.initializePoi();
                return null;
            });
            log.info("Chargement asynchrone des donnees : termine.");
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            // Meme thread, verrou toujours tenu (reentrant) : aucun cron ne peut s'intercaler.
            dataUpdateService.runOnStartup(osmInitial, banInitial);
        } catch (Throwable e) {
            log.error("Verification des mises a jour au demarrage en echec.", e);
        } finally {
            dataLock.release();
        }
    }

    /**
     * Une etape du chargement : son echec (y compris une {@link OutOfMemoryError}, qui laissait le composant sur
     * INITIALISATION pour toujours) passe le composant en erreur, avec la chaine des causes, sans empecher les suivantes.
     */
    private <T> T step(String component, String label, Supplier<T> action) {
        try {
            return action.get();
        } catch (Throwable e) {
            log.error("{} en echec.", label, e);
            status.setComponent(component, ComponentState.ERROR, "Echec : " + Errors.describe(e));
            return null;
        }
    }
}
