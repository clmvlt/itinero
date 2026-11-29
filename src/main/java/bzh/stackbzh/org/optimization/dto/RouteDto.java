package bzh.stackbzh.org.optimization.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** Partage par les reponses de {@code /v1/optimization/optimize} et {@code /dispatch}. */
@Schema(description = "Tournee d'un vehicule : visites dans l'ordre, depot -> points -> depot.")
public record RouteDto(
        @Schema(description = "Identifiant du vehicule.", example = "vehicle-0")
        String vehicleId,
        @Schema(description = "Heure de depart du depot (= `departureTime` de la requete).", example = "2026-06-15T20:00:00")
        LocalDateTime departureTime,
        @Schema(description = "Heure de retour au depot (fin de tournee), attentes incluses.", example = "2026-06-15T23:27:30")
        LocalDateTime returnTime,
        @Schema(description = "Temps de conduite total de la tournee, en secondes.", example = "12450")
        long drivingTimeSeconds,
        @Schema(description = "Temps de service total (arrets) de la tournee, en secondes.", example = "1500")
        long serviceTimeSeconds,
        @Schema(description = "Temps d'attente total de la tournee, en secondes : somme des `waitingSeconds` des "
                + "arrets (vehicule arrive avant l'ouverture d'une fenetre horaire). 0 sans fenetres.", example = "600")
        long waitingTimeSeconds,
        @Schema(description = "Duree TOTALE de la tournee, en secondes, du depart du depot au retour : "
                + "`drivingTimeSeconds` + `serviceTimeSeconds` + `waitingTimeSeconds` (= `returnTime` - "
                + "`departureTime`). C'est la duree comparee entre vehicules par `/v1/optimization/dispatch`. "
                + "0 pour un vehicule sans arret.", example = "14550")
        long durationSeconds,
        @Schema(description = "Distance totale de la tournee, en metres.", example = "184300.0")
        double distanceMeters,
        @Schema(description = "Somme des demandes des visites de la tournee. Superieure a `vehicleCapacity` "
                + "uniquement si aucune repartition ne respecte la capacite (alors compte dans `capacityViolations`).",
                example = "2")
        long totalDemand,
        @Schema(description = "Arrets dans l'ordre optimal de passage.")
        List<StopDto> stops,
        @Schema(description = "Segment de retour du dernier point vers le depot.")
        LegDto returnLeg,
        @Schema(description = "Trace COMPLETE de la tournee (depot -> arrets dans l'ordre -> depot) en liste de "
                + "points [lat,lon], continue et sans doublon aux jonctions. Non nul uniquement si "
                + "geometryFormat = POINTS. A privilegier pour tracer toute la tournee d'un seul trait : "
                + "les polylignes par segment ne sont pas concatenables.",
                example = "[[48.1173,-1.6778],[48.05,-1.7],[47.2184,-1.5536]]", nullable = true)
        double[][] geometry,
        @Schema(description = "Trace COMPLETE de la tournee (depot -> arrets -> depot) en polyligne encodee "
                + "(Google/OSRM, precision 5, ordre lat/lon). Renseignee (non nul) pour POINTS et POLYLINE ; "
                + "null uniquement si geometryFormat = NONE. Champ a utiliser pour afficher le trace global "
                + "de la tournee (les `legFromPrevious.geometryPolyline` ne se concatenent pas entre eux).",
                example = "ydlrHnwfA~A_@dGsT", nullable = true)
        String geometryPolyline) {
}
