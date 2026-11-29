package bzh.stackbzh.org.optimization.dto;

import bzh.stackbzh.org.optimization.domain.StopType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** Partage par les reponses de {@code /v1/optimization/optimize} et {@code /dispatch}. */
@Schema(description = "Un arret de la tournee, avec le segment depuis le point precedent, les cumuls, "
        + "les heures (arrivee, debut de service, depart) et le respect de la fenetre horaire.")
public record StopDto(
        @Schema(description = "Identifiant du point visite : celui fourni en requete, ou l'identifiant genere "
                + "(`v<index>`, `s<index>-pickup`...). (v0 : `visitId`.)", example = "A")
        String id,
        @Schema(description = "Libelle du point.", example = "Pharmacie du Centre")
        String name,
        @Schema(description = "Latitude.", example = "47.2184")
        double lat,
        @Schema(description = "Longitude.", example = "-1.5536")
        double lon,
        @Schema(description = "Segment parcouru depuis le point precedent (ou le depot) jusqu'a ce point.")
        LegDto legFromPrevious,
        @Schema(description = "Distance cumulee depuis le depot jusqu'a ce point, en metres.", example = "52300.0")
        double cumulativeDistanceMeters,
        @Schema(description = "Temps de conduite cumule depuis le depot jusqu'a ce point, en secondes.", example = "4380")
        long cumulativeDrivingSeconds,
        @Schema(description = "Heure d'ARRIVEE physique au point (depart du point precedent + trajet).",
                example = "2026-06-15T20:52:00")
        LocalDateTime arrivalTime,
        @Schema(description = "Heure de DEBUT du service/livraison : = `arrivalTime`, ou = `timeWindowStart` si le "
                + "vehicule est arrive en avance et a attendu l'ouverture de la fenetre.",
                example = "2026-06-15T21:00:00")
        LocalDateTime serviceStartTime,
        @Schema(description = "Heure de depart de ce point (`serviceStartTime` + duree de service).",
                example = "2026-06-15T21:05:00")
        LocalDateTime departureTime,
        @Schema(description = "Fenetre horaire demandee (debut), telle que fournie. null si non fournie.",
                example = "2026-06-15T21:00:00", nullable = true)
        LocalDateTime timeWindowStart,
        @Schema(description = "Fenetre horaire demandee (fin = heure limite d'arrivee), telle que fournie. "
                + "null si non fournie.", example = "2026-06-15T23:00:00", nullable = true)
        LocalDateTime timeWindowEnd,
        @Schema(description = "Attente sur place avant l'ouverture de la fenetre, en secondes "
                + "(`serviceStartTime` - `arrivalTime`). 0 si pas d'attente / pas de fenetre. Si elle depasse "
                + "`maxWaitingSeconds`, l'arret est en VIOLATION (`timeWindowStatus=WAITING_TOO_LONG`) ; les heures "
                + "restent calculees comme si le vehicule attendait l'ouverture.", example = "480")
        long waitingSeconds,
        @Schema(description = "Part de l'attente qui depasse `maxWaitingSeconds` (`waitingSeconds` - limite si "
                + "positif). 0 = attente toleree (ou pas de limite). > 0 = VIOLATION : le solveur n'a pas trouve "
                + "d'ordre evitant d'arriver aussi tot ; l'arret ne correspond pas au creneau demande "
                + "(voir `feasible`).", example = "0")
        long excessiveWaitingSeconds,
        @Schema(description = "Retard par rapport a `timeWindowEnd`, en secondes (`arrivalTime` - `timeWindowEnd` "
                + "si positif). 0 = fenetre respectee (ou pas de fenetre). > 0 = VIOLATION : le solveur n'a pas "
                + "trouve d'ordre permettant d'arriver a temps (voir `feasible`).", example = "0")
        long lateSeconds,
        @Schema(description = "Respect de la fenetre horaire de cet arret (voir l'enum `TimeWindowStatus`). "
                + "Tout statut autre que `OK` compte dans `timeWindowViolations` et rend `feasible=false`.",
                example = "OK")
        TimeWindowStatus timeWindowStatus,
        @Schema(description = "Demande consommee a ce point.", example = "1")
        int demand,
        @Schema(description = "Identifiant de la mission (`shipments[].id`) dont cet arret est une extremite. "
                + "null pour un arret simple issu de `visits`. Les deux arrets d'une meme mission portent le "
                + "meme `shipmentId` : c'est ce qui permet de les recoller cote client.",
                example = "M1", nullable = true)
        String shipmentId,
        @Schema(description = "Role de l'arret dans sa mission : `PICKUP` (chargement de la marchandise) ou "
                + "`DELIVERY` (enlevement / depose). null pour un arret simple. Dans une tournee valide, le "
                + "`PICKUP` d'une mission apparait TOUJOURS avant son `DELIVERY`, dans la meme tournee.",
                example = "PICKUP")
        StopType stopType) {
}
