package bzh.stackbzh.org;

import bzh.stackbzh.org.geocoding.AddressSearchService;
import bzh.stackbzh.org.geocoding.GeoKind;
import bzh.stackbzh.org.geocoding.dto.AddressResult;
import bzh.stackbzh.org.status.StatusRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Jeu de pertinence du geocoding sur les VRAIES donnees (BAN France + POI de l'extrait OSM), HORS de la suite normale
 * (tag {@code relevance}, exclu par defaut) :
 * <pre>
 * mvn test -Dtest.excludedGroups= -Dgroups=relevance -Dtest=GeocodingRelevanceTest
 * </pre>
 * Les fichiers de {@code data/} sont seulement lus ; les index sont construits dans {@code target/relevance/} (~7 min
 * pour les adresses + ~5 min pour les POI au premier lancement, puis reutilises tant que le schema ne change pas ;
 * {@code mvn clean} les efface). Ignore si {@code data/adresses-france.csv.gz} est absent.
 * <p>
 * Chaque cas dit ce qu'un humain attend dans les {@code topK} premiers resultats. Les donnees bougent (BAN et OSM sont
 * republies) : un cas isole peut tomber sans que le moteur ait regresse, d'ou un TAUX de reussite minimal plutot
 * qu'un echec au premier cas. Les rates sont toujours affiches : un changement du classement se juge sur cette liste.
 */
@Tag("relevance")
class GeocodingRelevanceTest {

    private static final Path BAN = Path.of("data/adresses-france.csv.gz");
    private static final Path OSM = Path.of("data/france-latest.osm.pbf");
    private static final Path DIR = Path.of("target/relevance");
    private static final Set<GeoKind> ALL = EnumSet.allOf(GeoKind.class);
    /** Taux minimal : sous ce seuil, le classement a regresse (au-dessus, lire les rates affiches). */
    private static final double MIN_PASS_RATE = 0.90;

    private static final double[] RENNES = {48.1147, -1.6794};
    private static final double[] NANTES = {47.2184, -1.5536};
    private static final double[] BREST = {48.3904, -4.4861};
    private static final double[] QUIMPER = {47.9960, -4.1024};
    private static final double[] PARIS = {48.8566, 2.3522};
    private static final double[] LYON = {45.7640, 4.8357};
    private static final double[] MARSEILLE = {43.2965, 5.3698};
    private static final double[] LILLE = {50.6292, 3.0573};

    private static AddressSearchService service;

    /**
     * Un cas : requete, position facultative, nature attendue, texte attendu dans le libelle (compare sans casse,
     * accents ni ponctuation), rang maximal et, si renseignee, distance maximale a la position.
     */
    record Case(String query, double[] near, String type, String expected, int topK, Double maxDistanceMeters) {
        static Case top1(String query, String type, String expected) {
            return new Case(query, null, type, expected, 1, null);
        }

        static Case top3(String query, String type, String expected) {
            return new Case(query, null, type, expected, 3, null);
        }

        static Case near(double[] at, String query, String type, String expected, int topK) {
            return new Case(query, at, type, expected, topK, null);
        }

        static Case within(double[] at, String query, String type, double meters) {
            return new Case(query, at, type, "", 3, meters);
        }

        @Override
        public String toString() {
            return "« " + query + " »" + (near == null ? "" : " pres de " + near[0] + "," + near[1]) + " -> " + type
                    + (expected.isEmpty() ? "" : " « " + expected + " »") + " (top " + topK
                    + (maxDistanceMeters == null ? "" : ", < " + maxDistanceMeters.intValue() + " m") + ")";
        }
    }

    static List<Case> cases() {
        List<Case> c = new ArrayList<>();
        // --- Communes : nom exact, prefixe en cours de frappe, faute de frappe, abreviation, tirets omis.
        for (String city : List.of("Rennes", "Nantes", "Brest", "Quimper", "Lorient", "Vannes", "Saint-Malo",
                "Saint-Brieuc", "Lyon", "Marseille", "Toulouse", "Bordeaux", "Lille", "Strasbourg", "Nice",
                "Montpellier", "Grenoble", "Dijon", "Angers", "Le Mans", "Tours", "Caen", "Rouen", "Reims", "Metz",
                "Nancy", "Limoges", "Poitiers", "Perpignan", "Besançon", "Orléans", "Ajaccio", "Le Havre", "Pau")) {
            c.add(Case.top1(city.toLowerCase(Locale.ROOT), "municipality", city));
        }
        c.add(Case.top1("paris", "municipality", "Paris"));
        c.add(Case.top1("renn", "municipality", "Rennes"));
        c.add(Case.top1("bordeau", "municipality", "Bordeaux"));
        c.add(Case.top1("rennnes", "municipality", "Rennes"));
        c.add(Case.top1("marseile", "municipality", "Marseille"));
        c.add(Case.top1("strasbourgh", "municipality", "Strasbourg"));
        c.add(Case.top1("st malo", "municipality", "Saint-Malo"));
        c.add(Case.top1("saint etienne", "municipality", "Saint-Étienne"));
        c.add(Case.top1("clermont ferrand", "municipality", "Clermont-Ferrand"));
        c.add(Case.top1("aix en provence", "municipality", "Aix-en-Provence"));
        c.add(Case.top3("29000", "municipality", "29000 Quimper"));
        c.add(Case.near(RENNES, "paris", "municipality", "Paris", 1)); // la commune nommee ignore la proximite

        // --- Voies avec leur commune.
        c.add(Case.top1("rue de rivoli paris", "street", "Rue de Rivoli"));
        c.add(Case.top1("avenue des champs elysees paris", "street", "Avenue des Champs-Élysées"));
        c.add(Case.top1("boulevard haussmann paris", "street", "Boulevard Haussmann"));
        c.add(Case.top1("bd haussmann paris", "street", "Boulevard Haussmann"));
        c.add(Case.top1("rue de la paix paris", "street", "Rue de la Paix"));
        c.add(Case.top1("rue du faubourg saint honore paris", "street", "Rue du Faubourg Saint-Honoré"));
        c.add(Case.top3("rue de la republique lyon", "street", "Rue de la République, 6900"));
        // La BAN nomme la voie « Voie la canebiere » : on attend le nom, pas l'article. Top 3 : un POI nomme
        // « Marseille Canebiere » contient les deux mots de la requete et passe legitimement devant.
        c.add(Case.top3("la canebiere marseille", "street", "canebiere, 13001"));
        c.add(Case.top1("rue sainte catherine bordeaux", "street", "Rue Sainte-Catherine"));
        c.add(Case.top3("place du capitole toulouse", "street", "Place du Capitole"));
        c.add(Case.top1("rue de siam brest", "street", "Rue de Siam"));
        c.add(Case.top1("rue d'antrain rennes", "street", "Rue d'Antrain"));
        c.add(Case.top1("rue dantrain rennes", "street", "Rue d'Antrain"));
        c.add(Case.top1("boulevard de la liberte rennes", "street", "Boulevard de la Liberté"));
        c.add(Case.top1("quai de la fosse nantes", "street", "Quai de la Fosse"));
        c.add(Case.top1("cours des 50 otages nantes", "street", "Cours des 50 Otages"));
        c.add(Case.top3("rue nationale lille", "street", "Rue Nationale, 59000 Lille"));
        c.add(Case.top1("promenade des anglais nice", "street", "Promenade des Anglais"));
        c.add(Case.top1("av jean medecin nice", "street", "Avenue Jean Médecin"));
        c.add(Case.top3("place stanislas nancy", "street", "Place Stanislas"));
        c.add(Case.top3("rue d'alsace lorraine toulouse", "street", "Rue d'Alsace-Lorraine"));

        // --- Adresses numerotees (numero en tete ou en fin).
        c.add(Case.top1("10 rue de rivoli paris", "housenumber", "10 Rue de Rivoli"));
        c.add(Case.top1("55 rue du faubourg saint honore paris", "housenumber", "55 Rue du Faubourg Saint-Honoré"));
        c.add(Case.top1("5 avenue anatole france paris", "housenumber", "5 Avenue Anatole France"));
        c.add(Case.top1("2 rue de la paix paris", "housenumber", "2 Rue de la Paix"));
        c.add(Case.top1("20 quai de la fosse nantes", "housenumber", "20 Quai de la Fosse"));
        c.add(Case.top1("1 rue de siam brest", "housenumber", "1 Rue de Siam"));
        c.add(Case.top1("12 rue d'antrain rennes", "housenumber", "12 Rue d'Antrain"));
        c.add(Case.top1("8 boulevard de la liberte rennes", "housenumber", "8 Boulevard de la Liberté"));
        c.add(Case.top1("rue d'antrain rennes 12", "housenumber", "12 Rue d'Antrain"));
        c.add(Case.top1("1 la canebiere marseille", "housenumber", "1 Voie la canebiere"));
        // Numero inexistant : on retombe sur la voie.
        c.add(Case.top3("99999 rue de siam brest", "street", "Rue de Siam"));

        // --- Proximite : la meme voie dans la ville de l'utilisateur.
        c.add(Case.near(LYON, "rue de la republique", "street", "Lyon", 3));
        c.add(Case.near(MARSEILLE, "rue de la republique", "street", "Marseille", 3));
        c.add(Case.near(LILLE, "rue nationale", "street", "Lille", 3));
        c.add(Case.near(RENNES, "rue de nantes", "street", "Rennes", 3));
        c.add(Case.near(NANTES, "route de rennes", "street", "Nantes", 3));
        c.add(Case.near(PARIS, "rue de riv", "street", "Rue de Rivoli", 1));
        c.add(Case.within(RENNES, "place de la mairie", "street", 20_000));
        c.add(Case.within(BREST, "rue jean jaures", "street", 10_000));
        c.add(Case.within(QUIMPER, "rue de brest", "street", 15_000));

        // --- Points d'interet : nom propre, enseigne, categorie pres de l'utilisateur.
        c.add(Case.top3("tour eiffel", "poi", "Tour Eiffel"));
        c.add(Case.top3("musee du louvre", "poi", "Louvre"));
        c.add(Case.top3("chateau de versailles", "poi", "Château de Versailles"));
        c.add(Case.top3("parlement de bretagne", "poi", "Parlement de Bretagne"));
        c.add(Case.top3("stade de france", "poi", "Stade de France"));
        c.add(Case.top3("cathedrale notre dame de paris", "poi", "Notre-Dame"));
        c.add(Case.top3("arc de triomphe", "poi", "Arc de Triomphe"));
        c.add(Case.near(RENNES, "ikea", "poi", "IKEA", 3));
        c.add(Case.near(NANTES, "decathlon", "poi", "Decathlon", 3));
        c.add(Case.near(RENNES, "carrefour", "poi", "Carrefour", 3));
        c.add(Case.near(RENNES, "carefour", "poi", "Carrefour", 3));
        c.add(Case.near(BREST, "leclerc", "poi", "Leclerc", 3));
        c.add(Case.near(PARIS, "mcdonald's", "poi", "McDonald", 3));
        c.add(Case.within(RENNES, "boulangerie", "poi", 5_000));
        c.add(Case.within(QUIMPER, "pharmacie", "poi", 5_000));
        c.add(Case.within(BREST, "gare", "poi", 10_000));
        c.add(Case.within(NANTES, "cinema", "poi", 10_000));
        c.add(Case.within(LYON, "hopital", "poi", 10_000));
        return c;
    }

    @BeforeAll
    static void loadRealIndexes() throws Exception {
        assumeTrue(Files.exists(BAN), "data/adresses-france.csv.gz absent : jeu de pertinence ignore");
        Files.createDirectories(DIR);
        service = new AddressSearchService(BAN.toString(), DIR.resolve("address-index").toString(), false, 10_000,
                OSM.toString(), Files.exists(OSM), DIR.resolve("poi-index").toString(),
                Runtime.getRuntime().availableProcessors(), 0, new StatusRegistry());
        service.initialize();
        service.initializePoi();
        assumeTrue(service.isReady(), "index d'adresses indisponible");
    }

    @AfterAll
    static void close() throws Exception {
        if (service != null) {
            service.close();
        }
    }

    @Test
    void relevanceOnRealData() {
        List<Case> cases = cases();
        List<String> misses = new ArrayList<>();
        int passed = 0;
        int skippedPoi = 0;
        boolean pois = service.isPoiReady();
        for (Case k : cases) {
            if (k.type().equals("poi") && !pois) {
                skippedPoi++;
                continue;
            }
            Double lat = k.near() == null ? null : k.near()[0];
            Double lon = k.near() == null ? null : k.near()[1];
            List<AddressResult> results = service.search(k.query(), 10, lat, lon, ALL);
            int rank = -1;
            for (int i = 0; i < Math.min(k.topK(), results.size()); i++) {
                if (matches(k, results.get(i))) {
                    rank = i;
                    break;
                }
            }
            if (rank >= 0) {
                passed++;
            } else {
                misses.add(k + "\n      obtenu : " + results.stream().limit(3)
                        .map(r -> r.type() + " " + r.label()
                                + (r.distanceMeters() == null ? "" : " (" + Math.round(r.distanceMeters()) + " m)"))
                        .toList());
            }
        }
        int evaluated = cases.size() - skippedPoi;
        double rate = evaluated == 0 ? 1 : (double) passed / evaluated;
        System.out.printf(Locale.ROOT, "%nPertinence geocoding : %d/%d (%.1f %%)%s%n", passed, evaluated, 100 * rate,
                skippedPoi == 0 ? "" : ", " + skippedPoi + " cas POI ignores (POI absents)");
        misses.forEach(m -> System.out.println("  RATE " + m));
        assertTrue(rate >= MIN_PASS_RATE, "taux de pertinence " + rate + " < " + MIN_PASS_RATE + " :\n"
                + String.join("\n", misses));
    }

    private static boolean matches(Case k, AddressResult r) {
        if (!k.type().equals(r.type())) {
            return false;
        }
        if (k.maxDistanceMeters() != null
                && (r.distanceMeters() == null || r.distanceMeters() > k.maxDistanceMeters())) {
            return false;
        }
        return normalize(r.label()).contains(normalize(k.expected()));
    }

    static String normalize(String s) {
        String folded = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return folded.toLowerCase(Locale.ROOT).replaceAll("[^\\p{IsAlphabetic}\\p{IsDigit}]+", " ").trim();
    }
}
