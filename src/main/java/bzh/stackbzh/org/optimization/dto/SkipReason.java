package bzh.stackbzh.org.optimization.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(enumAsRef = true, description = """
        Motif d'exclusion d'un point de l'optimisation :
        - UNROUTABLE           : aucune route trouvable a proximite (point en mer, hors zone couverte, reseau \
        deconnecte) ;
        - TOO_FAR              : route la plus proche au-dela de `app.routing.max-snap-distance-meters` ;
        - PAIRED_POINT_SKIPPED : ce point est rattachable, mais l'AUTRE extremite de sa mission ne l'est pas \
        (une mission est ecartee en entier ou pas du tout).""")
public enum SkipReason {
    UNROUTABLE,
    TOO_FAR,
    PAIRED_POINT_SKIPPED
}
