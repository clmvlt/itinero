package bzh.stackbzh.org.status;

import io.swagger.v3.oas.annotations.media.Schema;

/** Etat d'un sous-systeme (Routing, Geocoding, POI) dans le {@link StatusRegistry}. */
@Schema(enumAsRef = true, description = """
        Etat d'un sous-systeme :
        - WAITING      : en attente (une etape precedente du chargement est en cours) ;
        - DOWNLOADING  : telechargement de ses donnees ;
        - INITIALIZING : construction ou chargement du graphe / de l'index ;
        - READY        : pret, repond aux requetes ;
        - DISABLED     : desactive (donnees absentes ou telechargement automatique coupe) : ses routes renvoient 503 ;
        - ERROR        : echec du chargement (voir `detail`) : ses routes renvoient 503.""")
public enum ComponentState {
    WAITING,
    DOWNLOADING,
    INITIALIZING,
    READY,
    DISABLED,
    ERROR
}
