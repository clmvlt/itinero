package bzh.stackbzh.org.status;

import io.swagger.v3.oas.annotations.media.Schema;

/** Etat de la derniere execution de la mise a jour des donnees (OSM + BAN), expose dans {@code GET /status}. */
@Schema(enumAsRef = true, description = """
        Etat de la mise a jour des donnees :
        - RUNNING    : en cours ;
        - SUCCESS    : au moins un jeu de donnees mis a jour ou installe, aucun echec ;
        - UP_TO_DATE : rien a faire, les versions locales sont deja a jour ;
        - PARTIAL    : un jeu de donnees en echec (l'autre OK), ou mis a jour avec une erreur (graphe a jour mais \
        points d'interet en echec) ;
        - FAILED     : tout en echec, ou erreur inattendue.""")
public enum DataUpdateState {
    RUNNING,
    SUCCESS,
    UP_TO_DATE,
    PARTIAL,
    FAILED
}
