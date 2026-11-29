package bzh.stackbzh.org.optimization.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(enumAsRef = true, description = """
        Respect de la fenetre horaire d'un arret :
        - OK               : fenetre tenue, ou pas de fenetre ;
        - LATE             : arrivee apres `timeWindowEnd` (voir `lateSeconds`) ;
        - WAITING_TOO_LONG : arrivee trop en avance, attente superieure a `maxWaitingSeconds` \
        (voir `excessiveWaitingSeconds`).
        Tout statut autre que OK compte dans `timeWindowViolations` et rend `feasible=false`.""")
public enum TimeWindowStatus {
    OK,
    LATE,
    WAITING_TOO_LONG
}
