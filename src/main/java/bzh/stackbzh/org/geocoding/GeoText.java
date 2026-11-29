package bzh.stackbzh.org.geocoding;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Traitement du texte, IDENTIQUE a l'indexation et a la recherche : c'est ce qui garantit qu'un jeton
 * recherche peut retrouver un jeton indexe. On ne passe volontairement pas par un analyseur Lucene
 * (StandardTokenizer garde {@code d'alsace} d'un seul tenant, la recherche le coupait en deux : aucune voie
 * avec apostrophe n'etait trouvable) : l'index est alimente avec du texte deja decoupe par cette classe.
 */
final class GeoText {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    /**
     * Tout ce qui n'est ni lettre ni chiffre, au sens Unicode. Avant : {@code \p{Alnum}}, ASCII seulement, si bien
     * qu'une lettre sans decomposition ({@code ß}, {@code ø}, {@code ł}) coupait le mot en deux ("Straße" -> "stra e").
     */
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{IsAlphabetic}\\p{IsDigit}]+");

    /**
     * Lettres que la decomposition Unicode ne ramene pas a une lettre de base (ligatures, lettres barrees), et leur
     * forme usuelle au clavier : "Straße" se cherche "strasse", "Øresund" "oresund".
     */
    private static final Map<Character, String> FOLDINGS = Map.of(
            'œ', "oe", 'æ', "ae", 'ß', "ss", 'ø', "o", 'ł', "l", 'đ', "d", 'ð', "d", 'þ', "th", 'ı', "i");

    /** Mots vides : ni indexes ni exiges a la recherche ("rue bocage" trouve "Rue du Bocage"). */
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "au", "aux", "d", "de", "des", "du", "en", "et", "l", "la", "le", "les", "s", "un", "une");

    /** Abreviations courantes des voies et des noms propres, ramenees a leur forme complete. */
    private static final Map<String, String> ABBREVIATIONS = Map.ofEntries(
            Map.entry("st", "saint"), Map.entry("ste", "sainte"),
            Map.entry("av", "avenue"), Map.entry("ave", "avenue"),
            Map.entry("bd", "boulevard"), Map.entry("bld", "boulevard"), Map.entry("blvd", "boulevard"),
            Map.entry("boul", "boulevard"),
            Map.entry("pl", "place"), Map.entry("rte", "route"),
            Map.entry("che", "chemin"), Map.entry("chem", "chemin"),
            Map.entry("imp", "impasse"), Map.entry("all", "allee"), Map.entry("sq", "square"),
            Map.entry("crs", "cours"), Map.entry("res", "residence"), Map.entry("lot", "lotissement"),
            Map.entry("dr", "docteur"), Map.entry("gal", "general"), Map.entry("gen", "general"),
            Map.entry("mal", "marechal"), Map.entry("pdt", "president"), Map.entry("prof", "professeur"),
            Map.entry("mgr", "monseigneur"), Map.entry("hop", "hopital"));

    private GeoText() {
    }

    /**
     * Minuscules, sans accents ; ligatures et lettres barrees developpees ({@link #FOLDINGS}) ; formes de compatibilite
     * ramenees a leur forme simple par NFKD (exposants "²" -> "2", ligature typographique "ﬁ" -> "fi", "º" -> "o").
     */
    static String normalize(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        StringBuilder folded = null;
        for (int i = 0; i < lower.length(); i++) {
            String replacement = FOLDINGS.get(lower.charAt(i));
            if (replacement != null && folded == null) {
                folded = new StringBuilder(lower.length() + 4).append(lower, 0, i);
            }
            if (folded != null) {
                if (replacement != null) {
                    folded.append(replacement);
                } else {
                    folded.append(lower.charAt(i));
                }
            }
        }
        String text = folded != null ? folded.toString() : lower;
        return MARKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFKD)).replaceAll("");
    }

    /** Jetons bruts dans l'ordre du texte : normalises, mais mots vides et abreviations conserves. */
    static List<String> rawTokens(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String token : SEPARATORS.split(normalize(text))) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /**
     * Article elide colle au mot, apostrophe omise : "dantrain" pour "d'antrain", "lhopital" pour "l'hopital". La
     * recherche approchee ne le rattrape pas (elle exige la meme premiere lettre). Renvoie la forme indexee du mot sans
     * son article, ou null si le mot ne ressemble pas a une elision (au moins 5 lettres, "d" ou "l" puis voyelle ou h).
     * Une fausse elision ("lorient" -> "orient") ne coute qu'une alternative de moindre qualite au classement.
     */
    static String elided(String token) {
        if (token.length() < 5 || hasDigit(token) || (token.charAt(0) != 'd' && token.charAt(0) != 'l')) {
            return null;
        }
        return "aeiouyh".indexOf(token.charAt(1)) >= 0 ? canonical(token.substring(1)) : null;
    }

    static boolean isStopWord(String token) {
        return STOP_WORDS.contains(token);
    }

    /** Pluriel simple retire ("pharmacies" = "pharmacie"). Uniquement interne a l'index, jamais affiche. */
    static String stripPlural(String token) {
        boolean plural = token.length() > 3 && token.endsWith("s") && !token.endsWith("ss") && !hasDigit(token);
        return plural ? token.substring(0, token.length() - 1) : token;
    }

    /** Forme indexee d'un jeton brut : abreviation developpee puis pluriel retire. */
    static String canonical(String token) {
        return stripPlural(ABBREVIATIONS.getOrDefault(token, token));
    }

    static boolean hasDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** Jetons significatifs (canoniques, sans mots vides) d'un texte, dans l'ordre. */
    static List<String> significantTokens(String text) {
        List<String> tokens = new ArrayList<>();
        for (String raw : rawTokens(text)) {
            if (!isStopWord(raw)) {
                tokens.add(canonical(raw));
            }
        }
        return tokens;
    }

    /** Texte a indexer (jetons separes par des espaces) a partir de plusieurs morceaux, vides toleres. */
    static String indexText(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            for (String token : significantTokens(part)) {
                sb.append(token).append(' ');
            }
        }
        return sb.toString().trim();
    }

    /** Distance d'edition entre deux jetons, bornee : renvoie {@code max + 1} des que {@code max} est depasse. */
    static int editDistance(String a, String b, int max) {
        if (Math.abs(a.length() - b.length()) > max) {
            return max + 1;
        }
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            int rowMin = current[0];
            for (int j = 1; j <= b.length(); j++) {
                int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitution, Math.min(previous[j], current[j - 1]) + 1);
                rowMin = Math.min(rowMin, current[j]);
            }
            if (rowMin > max) {
                return max + 1;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    /** Nombre d'editions tolerees pour un jeton de cette longueur (0 = jeton trop court pour etre corrige). */
    static int allowedEdits(String token) {
        if (hasDigit(token) || token.length() < 4) {
            return 0;
        }
        return token.length() >= 8 ? 2 : 1;
    }

    static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371000.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
