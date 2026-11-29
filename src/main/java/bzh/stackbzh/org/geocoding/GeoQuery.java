package bzh.stackbzh.org.geocoding;

import org.apache.lucene.document.LatLonPoint;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.FuzzyQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.util.BytesRef;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Une requete utilisateur decoupee, et les requetes Lucene successives pour la satisfaire : de la plus stricte a la
 * plus tolerante. La premiere qui trouve quelque chose l'emporte (voir {@link #tiers}).
 *
 * <p>Le numero de voie n'est PAS un mot du texte : il est compare au champ dedie du document. Sinon "8 rue du 8 mai
 * 1945" trouverait tous les numeros de la rue (le 8 est deja dans son nom), et "rue du 8 mai 1945" ne serait
 * pas reconnue comme une voie.
 */
final class GeoQuery {

    private static final int MAX_TOKENS = 12;
    /**
     * Longueur maximale d'un mot. Un mot plus long est forcement « rare », donc cherche en approche : l'automate de
     * Levenshtein d'un mot de plusieurs milliers de lettres faisait lever « Term too complex » (500). Aucun nom de
     * voie ou de commune n'a de mot aussi long.
     */
    static final int MAX_TOKEN_LENGTH = 40;
    private static final Pattern NUMBER = Pattern.compile("\\d{1,4}(?:bis|ter|quater|quinquies|[a-z])?");
    private static final Pattern REPETITION = Pattern.compile("bis|ter|quater|quinquies|[a-z]");
    /** En dessous, un mot est sans doute mal orthographie : on accepte aussi ses voisins ("carefour"). */
    private static final int RARE_TERM_DOC_FREQ = 50;
    private static final int RARE_TERM_MIN_LENGTH = 5;
    private static final int FUZZY_EXPANSIONS = 32;
    /** Doit dominer les variations de score texte entre documents contenant les memes mots. */
    private static final float DISTANCE_BOOST = 20f;

    /**
     * @param term   forme indexee (abreviation developpee, sans pluriel)
     * @param prefix le mot tel que saisi s'il est peut-etre en cours de saisie, null sinon. Pas sa forme sans pluriel :
     *               "le mans" ne doit pas devenir un debut de "Mana".
     * @param elided le mot sans l'article elide colle devant ("dantrain" -> "antrain", {@link GeoText#elided}), null
     *               sinon ; cherche en plus du mot, classe un peu en dessous d'un mot exact
     */
    record Token(String term, String prefix, String elided) {
        Token(String term, String prefix) {
            this(term, prefix, null);
        }

        /** Debut du mot sans l'article, s'il est en cours de saisie et elide ("dantr" -> "antr"). */
        String elidedPrefix() {
            return prefix != null && elided != null ? prefix.substring(1) : null;
        }
    }

    private final String numberKey;
    private final List<Token> addressTokens;
    private final List<Token> allTokens;

    private GeoQuery(String numberKey, List<Token> addressTokens, List<Token> allTokens) {
        this.numberKey = numberKey;
        this.addressTokens = addressTokens;
        this.allTokens = allTokens;
    }

    static GeoQuery parse(String text) {
        List<String> raw = GeoText.rawTokens(text);
        if (raw.size() > MAX_TOKENS) {
            raw = raw.subList(0, MAX_TOKENS);
        }
        raw = raw.stream().map(w -> w.length() > MAX_TOKEN_LENGTH ? w.substring(0, MAX_TOKEN_LENGTH) : w).toList();
        int[] numberRange = findNumber(raw);
        String numberKey = null;
        if (numberRange != null) {
            numberKey = String.join("", raw.subList(numberRange[0], numberRange[1]));
        }

        List<Token> all = new ArrayList<>();
        List<Token> address = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            String word = raw.get(i);
            boolean last = i == raw.size() - 1;
            if (GeoText.isStopWord(word) && !(last && raw.size() == 1)) {
                continue;
            }
            boolean inNumber = numberRange != null && i >= numberRange[0] && i < numberRange[1];
            if (last && raw.size() > 1 && !inNumber && word.length() == 1 && !Character.isDigit(word.charAt(0))) {
                // Une seule lettre en cours de frappe apres d'autres mots ("rue du bocage r") : son prefixe
                // couvrirait des centaines de milliers de termes pour un apport nul. Elle compte des la 2e lettre.
                continue;
            }
            Token token = new Token(GeoText.canonical(word), last ? word : null, GeoText.elided(word));
            all.add(token);
            if (numberRange == null || i < numberRange[0] || i >= numberRange[1]) {
                address.add(token);
            }
        }
        return new GeoQuery(numberKey, address, all);
    }

    /**
     * Repere le numero de voie : en tete ("12 bis rue...") ou en fin ("rue du bocage 12", "rue du bocage 12 bis"). En
     * fin, il doit etre le seul nombre, pour ne pas prendre "1945" de "rue du 8 mai 1945" pour un numero.
     *
     * @return indices [debut, fin[ des jetons du numero, ou null
     */
    private static int[] findNumber(List<String> raw) {
        boolean hasWord = raw.stream().anyMatch(t -> !GeoText.hasDigit(t));
        if (raw.size() < 2 || !hasWord) {
            return null;
        }
        String first = raw.get(0);
        if (NUMBER.matcher(first).matches()) {
            boolean repetition = raw.size() > 2 && Character.isDigit(first.charAt(first.length() - 1))
                    && REPETITION.matcher(raw.get(1)).matches();
            return new int[]{0, repetition ? 2 : 1};
        }
        String last = raw.get(raw.size() - 1);
        boolean onlyNumber = raw.stream().filter(GeoText::hasDigit).count() == 1;
        if (!onlyNumber) {
            return null;
        }
        if (NUMBER.matcher(last).matches()) {
            return new int[]{raw.size() - 1, raw.size()};
        }
        // Indice de repetition en second mot : "rue du bocage 12 bis" (avant, "bis" restait un mot de la voie).
        String beforeLast = raw.get(raw.size() - 2);
        boolean repetition = raw.size() > 2 && beforeLast.chars().allMatch(Character::isDigit)
                && NUMBER.matcher(beforeLast).matches() && REPETITION.matcher(last).matches();
        return repetition ? new int[]{raw.size() - 2, raw.size()} : null;
    }

    boolean isEmpty() {
        return allTokens.isEmpty();
    }

    List<Token> tokens(boolean forAddress) {
        return forAddress ? addressTokens : allTokens;
    }

    /**
     * Natures de resultats a interroger. Sans numero, inutile de parcourir les 26 M d'adresses ; une seule lettre
     * correspond a des millions de voies : a ce stade de la saisie, seules les communes ont du sens.
     */
    Set<GeoKind> searchableKinds(Set<GeoKind> requested) {
        Set<GeoKind> kinds = EnumSet.noneOf(GeoKind.class);
        kinds.addAll(requested);
        if (!hasNumberAndWords()) {
            kinds.remove(GeoKind.HOUSENUMBER);
        }
        boolean singleLetter = allTokens.size() == 1 && allTokens.get(0).term().length() == 1;
        if (singleLetter) {
            kinds.retainAll(Set.of(GeoKind.MUNICIPALITY));
        }
        return kinds;
    }

    /** Une requete Lucene et ce qu'elle garantit : tous les mots trouves, ou bien un mot peut manquer. */
    record Tier(Query query, boolean everyWordMatched) {
    }

    /** Requetes a essayer dans l'ordre : stricte, sans le numero, mots corriges, puis un mot manquant tolere. */
    List<Tier> tiers(IndexReader reader, Set<GeoKind> kinds) throws IOException {
        List<Tier> tiers = new ArrayList<>();
        tiers.add(new Tier(strict(reader, kinds), true));
        if (!acceptsNonAddress(kinds)) {
            return tiers;
        }
        if (hasNumberAndWords()) {
            // "99 rue du bocage" alors que le 99 n'existe pas : mieux vaut proposer la voie que rien.
            tiers.add(new Tier(textBranch(rareWordsTolerant(addressTokens, reader), kinds), true));
        }
        List<Token> words = hasNumberAndWords() ? addressTokens : allTokens;
        tiers.add(new Tier(textBranch(allWordsTolerant(words), kinds), true));
        if (words.size() >= 2) {
            tiers.add(new Tier(oneMissing(words, kinds), false));
        }
        return tiers;
    }

    private boolean hasNumberAndWords() {
        return numberKey != null && !addressTokens.isEmpty();
    }

    private static boolean acceptsNonAddress(Set<GeoKind> kinds) {
        return kinds.size() > 1 || !kinds.contains(GeoKind.HOUSENUMBER);
    }

    private Query strict(IndexReader reader, Set<GeoKind> kinds) throws IOException {
        BooleanQuery.Builder either = new BooleanQuery.Builder();
        if (hasNumberAndWords() && kinds.contains(GeoKind.HOUSENUMBER)) {
            BooleanQuery.Builder address = rareWordsTolerant(addressTokens, reader);
            address.add(new TermQuery(new Term(GeoEntry.FIELD_KIND, GeoKind.HOUSENUMBER.apiName())), Occur.FILTER);
            address.add(new TermQuery(new Term(GeoEntry.FIELD_NUMBER, numberKey)), Occur.FILTER);
            either.add(address.build(), Occur.SHOULD);
        }
        if (acceptsNonAddress(kinds)) {
            // Un nom contenant un nombre ("3 Brasseurs", "Rue du 8 Mai 1945") doit rester trouvable.
            either.add(textBranch(rareWordsTolerant(allTokens, reader), kinds), Occur.SHOULD);
        }
        return either.build();
    }

    /** Documents autres que les adresses numerotees, qui ne sont atteintes que par leur numero. */
    private static Query textBranch(BooleanQuery.Builder textClauses, Set<GeoKind> kinds) {
        List<BytesRef> accepted = new ArrayList<>();
        for (GeoKind kind : kinds) {
            if (kind != GeoKind.HOUSENUMBER) {
                accepted.add(new BytesRef(kind.apiName()));
            }
        }
        textClauses.add(new TermInSetQuery(GeoEntry.FIELD_KIND, accepted), Occur.FILTER);
        return textClauses.build();
    }

    private static BooleanQuery.Builder rareWordsTolerant(List<Token> tokens, IndexReader reader) throws IOException {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (Token token : tokens) {
            builder.add(clause(token, isRare(token.term(), reader)), Occur.MUST);
        }
        return builder;
    }

    private static BooleanQuery.Builder allWordsTolerant(List<Token> tokens) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (Token token : tokens) {
            builder.add(clause(token, true), Occur.MUST);
        }
        return builder;
    }

    private static Query oneMissing(List<Token> tokens, Set<GeoKind> kinds) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (Token token : tokens) {
            builder.add(clause(token, true), Occur.SHOULD);
        }
        builder.setMinimumNumberShouldMatch(tokens.size() - 1);
        return textBranch(builder, kinds);
    }

    private static boolean isRare(String term, IndexReader reader) throws IOException {
        return term.length() >= RARE_TERM_MIN_LENGTH && !GeoText.hasDigit(term)
                && reader.docFreq(new Term(GeoEntry.FIELD_SEARCH, term)) < RARE_TERM_DOC_FREQ;
    }

    private static Query clause(Token token, boolean fuzzy) {
        BooleanQuery.Builder alternatives = new BooleanQuery.Builder();
        Term term = new Term(GeoEntry.FIELD_SEARCH, token.term());
        alternatives.add(new TermQuery(term), Occur.SHOULD);
        if (token.prefix() != null) {
            alternatives.add(new PrefixQuery(new Term(GeoEntry.FIELD_SEARCH, token.prefix())), Occur.SHOULD);
        }
        if (token.elided() != null) {
            alternatives.add(new TermQuery(new Term(GeoEntry.FIELD_SEARCH, token.elided())), Occur.SHOULD);
            if (token.elidedPrefix() != null) {
                alternatives.add(new PrefixQuery(new Term(GeoEntry.FIELD_SEARCH, token.elidedPrefix())), Occur.SHOULD);
            }
        }
        int edits = GeoText.allowedEdits(token.term());
        if (fuzzy && edits > 0) {
            alternatives.add(new FuzzyQuery(term, edits, 1, FUZZY_EXPANSIONS, true), Occur.SHOULD);
        }
        return alternatives.build();
    }

    /** Restreint une requete a une nature de resultat. */
    static Query ofKind(Query query, GeoKind kind) {
        return new BooleanQuery.Builder()
                .add(query, Occur.MUST)
                .add(new TermQuery(new Term(GeoEntry.FIELD_KIND, kind.apiName())), Occur.FILTER)
                .build();
    }

    /** Ajoute la proximite au classement Lucene : sans cela, l'echantillon classe ensuite pourrait l'ignorer. */
    static Query withProximity(Query query, double lat, double lon, double scaleMeters) {
        return new BooleanQuery.Builder()
                .add(query, Occur.MUST)
                .add(new BoostQuery(LatLonPoint.newDistanceFeatureQuery(GeoEntry.FIELD_GEO, 1f, lat, lon, scaleMeters),
                        DISTANCE_BOOST), Occur.SHOULD)
                .build();
    }
}
