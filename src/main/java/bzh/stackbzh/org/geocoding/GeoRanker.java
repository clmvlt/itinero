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
 *
 * Les poids sont dans {@link RankingWeights}.
 */
final class GeoRanker {

    private final List<GeoQuery.Token> queryTokens;
    private final List<GeoQuery.Token> addressQueryTokens;
    private final boolean everyWordMatched;
    private final RankingWeights w;

    /** @param everyWordMatched false si la requete Lucene tolerait un mot manquant ({@link GeoQuery.Tier}) */
    GeoRanker(GeoQuery query, boolean everyWordMatched) {
        this(query, everyWordMatched, RankingWeights.DEFAULT);
    }

    GeoRanker(GeoQuery query, boolean everyWordMatched, RankingWeights weights) {
        this.queryTokens = query.tokens(false);
        this.addressQueryTokens = query.tokens(true);
        this.everyWordMatched = everyWordMatched;
        this.w = weights;
    }

    double score(GeoEntry entry, double distanceMeters, double scaleMeters) {
        List<GeoQuery.Token> tokens = entry.kind() == GeoKind.HOUSENUMBER ? addressQueryTokens : queryTokens;
        List<String> nameTokens = nameTokens(entry, tokens);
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
                best = Math.max(best, w.contextWeight() * quality(token, context));
            }
            for (String street : poiStreetTokens) {
                best = Math.max(best, w.poiStreetWeight() * quality(token, street));
            }
            if (best == 0 && everyWordMatched) {
                // Trouve par Lucene dans un champ non stocke : mot-cle de categorie ("essence"), autre code postal
                // d'une commune, commune associee. Le classement ne doit pas pour autant retomber a zero.
                best = w.contextWeight();
                categoryHit |= entry.kind() == GeoKind.POI;
            }
            postcodeOfMunicipality |= entry.kind() == GeoKind.MUNICIPALITY && GeoText.hasDigit(token.term()) && best > 0;
            matched += best;
        }
        double correspondence = tokens.isEmpty() ? 1.0 : matched / tokens.size();

        double coverage = nameTokens.isEmpty() ? 0 : (double) coveredNameTokens.size() / nameTokens.size();
        boolean wholeNameExact = correspondence >= w.exact() && coverage >= 1;
        if (categoryHit) {
            coverage = Math.max(coverage, w.categoryCoverage());
        }
        if (postcodeOfMunicipality) {
            coverage = 1;
        }
        double nameScore = 1 + w.coverageWeight() * coverage * coverage * coverage
                + (firstMatchesFirst ? w.firstWordBonus() : 0);

        return correspondence * correspondence * nameScore * kindFactor(entry)
                * cityFactor(entry, termsOutsideName) * proximity(entry, wholeNameExact, distanceMeters, scaleMeters);
    }

    /**
     * Mots du nom qui comptent pour la couverture. La BAN prefixe par un « Voie » generique ~41 000 adresses dont le type
     * est inconnu ("Voie la canebiere") : sans le retirer, "la canebiere" ne couvrait que la moitie du nom et un
     * restaurant "Le Canebiere" passait devant la rue. Garde si la requete le contient ("voie romaine").
     */
    static List<String> nameTokens(GeoEntry entry, List<GeoQuery.Token> queryTokens) {
        List<String> tokens = GeoText.significantTokens(entry.name());
        boolean address = entry.kind() == GeoKind.STREET || entry.kind() == GeoKind.HOUSENUMBER;
        if (address && tokens.size() > 1 && tokens.get(0).equals(GENERIC_STREET_TYPE)
                && queryTokens.stream().noneMatch(t -> t.term().equals(GENERIC_STREET_TYPE))) {
            return tokens.subList(1, tokens.size());
        }
        return tokens;
    }

    static final String GENERIC_STREET_TYPE = "voie";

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
        return !cityTokens.isEmpty() && termsOutsideName.containsAll(cityTokens) ? w.cityMatchFactor() : 1.0;
    }

    /**
     * Une commune nommee exactement (tous les mots de la requete exacts ET tout son nom couvert) se cherche loin, d'autant
     * plus loin qu'elle est grande : son echelle de proximite est multipliee par adresses / namedCityAddressesPerScale.
     * "paris" depuis Rennes trouve Paris ; "hopital" pres de Lyon ne propose plus "L'Hopital" (Moselle, 400 km) avant les
     * hopitaux de Lyon. Avant, toute commune dont les mots de la requete etaient exacts echappait a la distance, meme
     * partiellement nommee ("Hopital-Camfrout", 744 km). En cours de saisie ("lou"), la distance compte normalement.
     */
    private double proximity(GeoEntry entry, boolean wholeNameExact, double distanceMeters, double scaleMeters) {
        if (Double.isNaN(distanceMeters)) {
            return 1.0;
        }
        double scale = scaleMeters;
        if (entry.kind() == GeoKind.MUNICIPALITY && wholeNameExact) {
            scale *= Math.max(1.0, entry.weight() / w.namedCityAddressesPerScale());
        }
        return scale / (scale + distanceMeters);
    }

    private double kindFactor(GeoEntry entry) {
        return switch (entry.kind()) {
            case HOUSENUMBER -> w.housenumberFactor();
            case MUNICIPALITY -> w.municipalityBase() + w.municipalitySizeWeight() * Math.log10(1 + entry.weight());
            case POI -> w.poiFactor() * entry.weight();
            case STREET -> w.streetFactor();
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

    private double quality(GeoQuery.Token query, String documentToken) {
        if (query.term().equals(documentToken)) {
            return w.exact();
        }
        if (query.prefix() != null && documentToken.startsWith(query.prefix())) {
            return w.prefixFloor() + (1 - w.prefixFloor()) * query.prefix().length() / documentToken.length();
        }
        if (query.elided() != null && query.elided().equals(documentToken)) {
            return w.elision();
        }
        String elidedPrefix = query.elidedPrefix();
        if (elidedPrefix != null && documentToken.startsWith(elidedPrefix)) {
            return w.elision() * (w.prefixFloor() + (1 - w.prefixFloor()) * elidedPrefix.length() / documentToken.length());
        }
        int edits = GeoText.allowedEdits(query.term());
        if (edits > 0 && GeoText.editDistance(query.term(), documentToken, edits) <= edits) {
            return w.fuzzy();
        }
        return 0;
    }
}
