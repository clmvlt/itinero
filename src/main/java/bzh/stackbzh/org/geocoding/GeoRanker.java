package bzh.stackbzh.org.geocoding;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Classement final des candidats. Le score BM25 de Lucene sert a selectionner un echantillon, mais il n'est pas
 * interpretable : il depend de la frequence des mots dans tout l'index et ne sait pas qu'un document "Carrefour" est
 * une meilleure reponse a "carrefour" que "Rue du Carrefour". Ce score l'exprime directement :
 *
 * <pre>score = correspondance² x couverture du nom x nature x importance x proximite</pre>
 */
final class GeoRanker {

    private static final double EXACT = 1.0;
    private static final double PREFIX_FLOOR = 0.6;
    private static final double FUZZY = 0.5;
    /** Un mot de la categorie ("boulangerie") vaut presque le nom : un commerce sans le mot dans son nom reste pertinent. */
    private static final double CATEGORY_COVERAGE = 0.7;
    /** Un mot trouve seulement dans la commune vaut moins que dans le nom ("La Rue, Teurtheville-Bocage"). */
    private static final double CONTEXT_WEIGHT = 0.85;
    /** Pour un POI, sa rue est encore moins parlante : "rue du bocage" ne vise pas "Le Bocage, 57 Rue des Plantes". */
    private static final double POI_STREET_WEIGHT = 0.6;
    private static final double CITY_MATCH_FACTOR = 2.0;

    private final List<GeoQuery.Token> queryTokens;
    private final List<GeoQuery.Token> addressQueryTokens;
    private final boolean everyWordMatched;

    /** @param everyWordMatched false si la requete Lucene tolerait un mot manquant ({@link GeoQuery.Tier}) */
    GeoRanker(GeoQuery query, boolean everyWordMatched) {
        this.queryTokens = query.tokens(false);
        this.addressQueryTokens = query.tokens(true);
        this.everyWordMatched = everyWordMatched;
    }

    double score(GeoEntry entry, double distanceMeters, double scaleMeters) {
        List<GeoQuery.Token> tokens = entry.kind() == GeoKind.HOUSENUMBER ? addressQueryTokens : queryTokens;
        List<String> nameTokens = GeoText.significantTokens(entry.name());
        List<String> contextTokens = contextTokens(entry);
        List<String> poiStreetTokens = entry.kind() == GeoKind.POI ? GeoText.significantTokens(entry.street()) : List.of();
        List<String> categoryTokens = entry.kind() == GeoKind.POI
                ? GeoText.significantTokens(entry.categoryLabel()) : List.of();

        double matched = 0;
        Set<Integer> coveredNameTokens = new HashSet<>();
        Set<String> termsOutsideName = new HashSet<>();
        boolean categoryHit = false;
        boolean firstMatchesFirst = false;
        boolean postcodeOfMunicipality = false;
        for (int t = 0; t < tokens.size(); t++) {
            GeoQuery.Token token = tokens.get(t);
            double best = 0;
            for (int n = 0; n < nameTokens.size(); n++) {
                double quality = quality(token, nameTokens.get(n));
                if (quality > 0) {
                    coveredNameTokens.add(n);
                    best = Math.max(best, quality);
                    firstMatchesFirst |= t == 0 && n == 0;
                }
            }
            if (best == 0) {
                termsOutsideName.add(token.term());
            }
            for (String category : categoryTokens) {
                double quality = quality(token, category);
                categoryHit |= quality > 0;
                best = Math.max(best, quality);
            }
            for (String context : contextTokens) {
                best = Math.max(best, CONTEXT_WEIGHT * quality(token, context));
            }
            for (String street : poiStreetTokens) {
                best = Math.max(best, POI_STREET_WEIGHT * quality(token, street));
            }
            if (best == 0 && everyWordMatched) {
                // Trouve par Lucene dans un champ non stocke : mot-cle de categorie ("essence"), autre code postal
                // d'une commune, commune associee. Le classement ne doit pas pour autant retomber a zero.
                best = CONTEXT_WEIGHT;
                categoryHit |= entry.kind() == GeoKind.POI;
            }
            postcodeOfMunicipality |= entry.kind() == GeoKind.MUNICIPALITY && GeoText.hasDigit(token.term()) && best > 0;
            matched += best;
        }
        double correspondence = tokens.isEmpty() ? 1.0 : matched / tokens.size();

        double coverage = nameTokens.isEmpty() ? 0 : (double) coveredNameTokens.size() / nameTokens.size();
        if (categoryHit) {
            coverage = Math.max(coverage, CATEGORY_COVERAGE);
        }
        if (postcodeOfMunicipality) {
            coverage = 1;
        }
        double nameScore = 1 + 4 * coverage * coverage * coverage + (firstMatchesFirst ? 1 : 0);

        return correspondence * correspondence * nameScore * kindFactor(entry)
                * cityFactor(entry, termsOutsideName) * proximity(entry, correspondence, distanceMeters, scaleMeters);
    }

    /**
     * "pharmacie rennes" : etre vraiment a Rennes compte plus qu'un nom ressemblant ("Pharmacie de la Renney"). Seulement
     * pour un mot que le nom n'explique pas deja ("Rue du 8 Mai 1945" a Rue n'est pas plus pertinente qu'ailleurs), et pas
     * si un mot peut manquer ("avenue de l'europe rennes" ne doit pas preferer n'importe quelle avenue de Rennes).
     */
    private double cityFactor(GeoEntry entry, Set<String> termsOutsideName) {
        if (entry.kind() == GeoKind.MUNICIPALITY || !everyWordMatched) {
            return 1.0;
        }
        List<String> cityTokens = GeoText.significantTokens(entry.city());
        return !cityTokens.isEmpty() && termsOutsideName.containsAll(cityTokens) ? CITY_MATCH_FACTOR : 1.0;
    }

    /**
     * Une commune nommee exactement se cherche ou qu'elle soit ("paris" depuis Rennes). En cours de saisie ("lou"), elle
     * n'est qu'une suggestion parmi d'autres : la distance compte comme pour le reste.
     */
    private static double proximity(GeoEntry entry, double correspondence, double distanceMeters, double scaleMeters) {
        boolean namedExactly = entry.kind() == GeoKind.MUNICIPALITY && correspondence >= EXACT;
        if (Double.isNaN(distanceMeters) || namedExactly) {
            return 1.0;
        }
        return scaleMeters / (scaleMeters + distanceMeters);
    }

    private static double kindFactor(GeoEntry entry) {
        return switch (entry.kind()) {
            case HOUSENUMBER -> 1.3;
            case MUNICIPALITY -> 1.9 + 0.15 * Math.log10(1 + entry.weight());
            case POI -> 1.05 * entry.weight();
            case STREET -> 1.0;
        };
    }

    private static List<String> contextTokens(GeoEntry entry) {
        List<String> tokens = new ArrayList<>(GeoText.significantTokens(entry.city()));
        tokens.addAll(GeoText.significantTokens(entry.postcode()));
        if (entry.kind() == GeoKind.POI) {
            tokens.addAll(GeoText.significantTokens(entry.brand()));
        }
        return tokens;
    }

    private static double quality(GeoQuery.Token query, String documentToken) {
        if (query.term().equals(documentToken)) {
            return EXACT;
        }
        if (query.prefix() != null && documentToken.startsWith(query.prefix())) {
            return PREFIX_FLOOR + (1 - PREFIX_FLOOR) * query.prefix().length() / documentToken.length();
        }
        int edits = GeoText.allowedEdits(query.term());
        if (edits > 0 && GeoText.editDistance(query.term(), documentToken, edits) <= edits) {
            return FUZZY;
        }
        return 0;
    }
}
