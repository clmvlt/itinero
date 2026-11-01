package bzh.stackbzh.org.geocoding.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Resultat de recherche : une adresse precise, une voie, une commune ou un point d'interet, avec "
        + "ses coordonnees et son score de pertinence. Le champ `type` indique lequel ; les champs sans objet pour ce "
        + "type sont vides (chaines) ou `null` (champs propres aux points d'interet).")
public record AddressResult(
        @Schema(description = "Libelle complet et lisible, a afficher tel quel. Selon `type` : "
                + "`housenumber` = `12 bis Rue du Bocage, 35000 Rennes` ; `street` = `Rue du Bocage, 35000 Rennes` ; "
                + "`municipality` = `35000 Rennes` ; `poi` = `Carrefour, 12 Rue Dupont, 35000 Rennes` (nom, adresse si "
                + "connue d'OpenStreetMap, commune).",
                example = "12 bis Rue du Bocage, 35000 Rennes", requiredMode = Schema.RequiredMode.REQUIRED)
        String label,
        @Schema(description = "Numero de voie, avec son indice de repetition eventuel (`12 bis`). Vide si le resultat "
                + "n'est pas une adresse precise (toujours pour `street` et `municipality` ; pour un `poi`, renseigne "
                + "seulement si OpenStreetMap le connait).",
                example = "12 bis", requiredMode = Schema.RequiredMode.REQUIRED)
        String houseNumber,
        @Schema(description = "Nom de la voie. Vide pour `municipality`, et pour un `poi` dont OpenStreetMap ne "
                + "connait pas la rue.", example = "Rue du Bocage", requiredMode = Schema.RequiredMode.REQUIRED)
        String street,
        @Schema(description = "Code postal. Pour une commune qui en a plusieurs : le plus frequent (tous sont "
                + "cherchables). Pour un `poi` : celui de la voie la plus proche, ou vide si aucune a moins de 3 km "
                + "et qu'OpenStreetMap ne le renseigne pas.", example = "35000", requiredMode = Schema.RequiredMode.REQUIRED)
        String postcode,
        @Schema(description = "Commune. Pour un `poi` : celle de la voie la plus proche, meme regle que `postcode`.",
                example = "Rennes", requiredMode = Schema.RequiredMode.REQUIRED)
        String city,
        @Schema(description = "Latitude WGS84. `street` : une adresse reelle au milieu de la voie ; `municipality` : "
                + "barycentre des adresses de la commune ; `poi` : son emplacement (centre du batiment s'il est dessine "
                + "comme une surface).", example = "48.1147", requiredMode = Schema.RequiredMode.REQUIRED)
        double lat,
        @Schema(description = "Longitude WGS84 (memes regles que `lat`).", example = "-1.6794",
                requiredMode = Schema.RequiredMode.REQUIRED)
        double lon,
        @Schema(description = "Nature du resultat : `housenumber` (adresse precise, renvoyee quand la requete contient "
                + "un numero existant), `street` (voie, sans numero), `municipality` (commune), `poi` (point d'interet "
                + "OpenStreetMap : commerce, service public, gare, site touristique...).",
                example = "street", allowableValues = {"housenumber", "street", "municipality", "poi"},
                requiredMode = Schema.RequiredMode.REQUIRED)
        String type,
        @Schema(description = "Distance en metres entre la position fournie (`lat`/`lon` de la requete) et ce resultat. "
                + "`null` si aucune position n'a ete fournie.", example = "742.0", nullable = true)
        Double distanceMeters,
        @Schema(description = "Score de pertinence (plus eleve = plus pertinent). A n'utiliser que pour comparer les "
                + "resultats d'UNE MEME requete : il combine correspondance des mots, couverture du nom, nature du "
                + "resultat et proximite. Le tableau est deja trie par score decroissant.",
                example = "6.42", requiredMode = Schema.RequiredMode.REQUIRED)
        float score,
        @Schema(description = "Nom du point d'interet (`null` si `type` n'est pas `poi`). Si l'objet n'a pas de nom dans "
                + "OpenStreetMap : son enseigne.", example = "Carrefour Market", nullable = true)
        String name,
        @Schema(description = "Categorie technique du point d'interet, au format de tag OpenStreetMap `cle=valeur` "
                + "(`null` si `type` n'est pas `poi`). Stable : a utiliser pour choisir une icone.",
                example = "shop=supermarket", nullable = true)
        String category,
        @Schema(description = "Categorie lisible en francais, sans accents (`null` si `type` n'est pas `poi`).",
                example = "Supermarche", nullable = true)
        String categoryLabel,
        @Schema(description = "Enseigne du point d'interet (tag OpenStreetMap `brand`), `null` si inconnue ou si `type` "
                + "n'est pas `poi`.", example = "Carrefour", nullable = true)
        String brand) {
}
