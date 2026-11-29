package bzh.stackbzh.org.geocoding;

/**
 * Poids du classement final ({@link GeoRanker}), reunis en un seul endroit pour pouvoir les regler (et les comparer
 * sur un jeu de requetes de reference) sans relire l'algorithme :
 *
 * <pre>score = correspondance² x (1 + coverageWeight·couverture³ + debut) x nature x ville x proximite</pre>
 *
 * @param exact                 qualite d'un mot identique
 * @param prefixFloor           qualite minimale d'un prefixe (dernier mot en cours de frappe), qui monte vers 1 avec
 *                              la part du mot deja tapee
 * @param fuzzy                 qualite d'un mot approche (faute de frappe)
 * @param categoryCoverage      couverture accordee a un POI dont la CATEGORIE correspond ("boulangerie") : un commerce
 *                              sans le mot dans son nom reste pertinent
 * @param contextWeight         poids d'un mot trouve seulement dans la commune, le code postal ou l'enseigne
 *                              ("La Rue, Teurtheville-Bocage")
 * @param poiStreetWeight       poids d'un mot trouve dans la rue d'un POI ("rue du bocage" ne vise pas
 *                              "Le Bocage, 57 Rue des Plantes")
 * @param cityMatchFactor       facteur quand la commune entiere est dans la requete ("pharmacie rennes")
 * @param coverageWeight        poids de la couverture du nom (au cube) : "Carrefour" passe devant "Rue du Carrefour"
 * @param firstWordBonus        bonus quand le premier mot de la requete est le premier mot du nom
 * @param housenumberFactor     facteur de nature d'une adresse numerotee
 * @param municipalityBase      facteur de nature d'une commune, avant sa taille
 * @param municipalitySizeWeight poids de log10(adresses) d'une commune : devant un POI homonyme, meme notable
 * @param poiFactor             facteur de nature d'un POI (multiplie par son importance)
 * @param streetFactor          facteur de nature d'une voie
 * @param elision               qualite d'un mot trouve sans son article elide colle ("dantrain" pour "Rue d'Antrain") :
 *                              juste sous un mot exact, pour qu'un vrai "Lorient" passe devant "Rue de l'Orient"
 * @param namedCityAddressesPerScale une commune nommee exactement voit son echelle de proximite multipliee par
 *                              (adresses / cette valeur) : Paris (~150 000 adresses) se trouve depuis Rennes, un village
 *                              homonyme d'un nom commun ("L'Hopital", ~2 000) ne passe plus devant l'hopital voisin
 */
record RankingWeights(double exact, double prefixFloor, double fuzzy, double categoryCoverage, double contextWeight,
                      double poiStreetWeight, double cityMatchFactor, double coverageWeight, double firstWordBonus,
                      double housenumberFactor, double municipalityBase, double municipalitySizeWeight,
                      double poiFactor, double streetFactor, double elision, double namedCityAddressesPerScale) {

    /** Valeurs reglees sur les cas de {@code GeoSearchTest} et des recherches reelles. */
    static final RankingWeights DEFAULT = new RankingWeights(
            1.0, 0.6, 0.5, 0.7, 0.85,
            0.6, 2.0, 4, 1,
            1.3, 1.9, 0.15,
            1.05, 1.0, 0.9, 500);
}
