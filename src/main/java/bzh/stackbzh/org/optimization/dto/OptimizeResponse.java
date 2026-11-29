package bzh.stackbzh.org.optimization.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Resultat d'optimisation : tournees ordonnees par vehicule, avec distances, "
        + "heures d'arrivee/depart, respect des fenetres horaires et geometrie du trace.")
public record OptimizeResponse(
        @Schema(description = "Score Timefold (`<dur>hard/<soft>soft`). `0hard` = contraintes dures respectees "
                + "(capacite, fenetres horaires ET missions appairees). Le `soft` = temps de conduite + temps "
                + "d'attente (s), minimise.",
                example = "0hard/-12450soft")
        String score,
        @Schema(description = "true si TOUTES les contraintes dures sont respectees : aucune capacite depassee, "
                + "aucun arret en retard sur sa fenetre horaire (`lateSeconds` = 0 partout), aucune attente "
                + "au-dela de `maxWaitingSeconds` (`excessiveWaitingSeconds` = 0 partout) et aucune mission "
                + "appairee cassee (`pairingViolations` = 0). false = la tournee est quand meme renvoyee "
                + "(meilleure solution trouvee) mais au moins une contrainte est violee : inspecter "
                + "`timeWindowViolations`, `pairingViolations` et les `stops[].timeWindowStatus`.", example = "true")
        boolean feasible,
        @Schema(description = "Nombre d'arrets dont la fenetre horaire n'est PAS respectee : arrivee apres "
                + "`timeWindowEnd` (`timeWindowStatus=LATE`) OU attente avant `timeWindowStart` superieure a "
                + "`maxWaitingSeconds` (`timeWindowStatus=WAITING_TOO_LONG`). 0 si toutes les fenetres sont tenues "
                + "ou si aucune fenetre n'a ete fournie.", example = "0")
        int timeWindowViolations,
        @Schema(description = "Nombre de MISSIONS appairees (`shipments`) dont la regle n'est pas tenue dans les "
                + "tournees renvoyees : les deux arrets sur des vehicules differents, ou l'enlevement place avant "
                + "son chargement. Recompte sur la reponse elle-meme, independamment du score. 0 = toutes les "
                + "missions sont correctement enchainees (et toujours 0 si la requete n'en contenait aucune).",
                example = "0")
        int pairingViolations,
        @Schema(description = "Nombre de tournees dont la somme des demandes (`routes[].totalDemand`) depasse "
                + "`vehicleCapacity`. 0 = capacite respectee partout (toujours 0 si `vehicleCapacity` est omis, "
                + "capacite illimitee). > 0 = aucune repartition respectant la capacite n'a ete trouvee : "
                + "`feasible=false`.", example = "0")
        int capacityViolations,
        @Schema(description = "Attente maximale toleree devant une fenetre horaire effectivement appliquee, en "
                + "secondes (valeur de la requete ou defaut serveur). null = pas de limite (desactive par `0`).",
                example = "3600", nullable = true)
        Integer maxWaitingSeconds,
        @Schema(description = "Budget de resolution alloue au solveur, en secondes. null = terminaison globale du "
                + "serveur (`timefold.solver.termination.spent-limit`, 1 s), cas d'une tournee sans mission "
                + "appairee et sans `maxSolvingSeconds`. Renseigne des que la requete contient des `shipments` ou "
                + "un `maxSolvingSeconds` (valeur demandee, plafonnee par la config serveur). (v0 : "
                + "`solvingTimeSeconds`.)", example = "5", nullable = true)
        Integer solvingBudgetSeconds,
        @Schema(description = "Temps de resolution reellement mesure (solveur seul, hors calcul de la matrice et "
                + "construction de la reponse), en millisecondes. Proche de `solvingBudgetSeconds` x 1000 : le "
                + "solveur utilise tout son budget.", example = "1012")
        long solvingDurationMillis,
        @Schema(description = "Temps de conduite total cumule sur tous les vehicules, en secondes.", example = "12450")
        long totalDrivingTimeSeconds,
        @Schema(description = "Distance totale parcourue par tous les vehicules, en metres.", example = "184300.0")
        double totalDistanceMeters,
        @Schema(description = "Une entree par vehicule.")
        List<RouteDto> routes,
        @Schema(description = "Visites EXCLUES de l'optimisation car non rattachables au reseau routier "
                + "(coordonnees en mer, hors de la zone OSM couverte, ou trop eloignees de toute route selon "
                + "`app.routing.max-snap-distance-meters`), ou parce que l'autre extremite de leur mission l'etait "
                + "(`PAIRED_POINT_SKIPPED` : une mission appairee est ecartee en entier ou pas du tout, sinon la "
                + "tournee serait structurellement infaisable). Ces points ne figurent dans AUCUNE tournee : ils "
                + "sont ignores pour ne pas faire echouer toute la requete. Liste vide si tous les points ont ete "
                + "pris en compte. Le client DOIT verifier ce tableau et, le cas echeant, signaler/corriger ces "
                + "points.")
        List<SkippedVisitDto> skippedVisits) {
}
