package bzh.stackbzh.org.geocoding;

import com.carrotsearch.hppc.DoubleArrayList;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.store.Directory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Construit l'index des adresses a partir du CSV BAN. En plus d'un document par numero, il produit un document
 * par VOIE et par COMMUNE : rechercher "rue du bocage" ou "rennes" n'a plus besoin de parcourir puis regrouper des
 * milliers de numeros (l'ancien regroupement a la recherche sur un echantillon pouvait rater la voie la plus proche).
 *
 * <p>Les lignes d'une meme commune sont contigues dans le fichier BAN : voies et commune sont agregees commune par
 * commune, en memoire bornee. Une eventuelle discontinuite ne produirait que des doublons, ecartes a la recherche.
 */
final class BanIndexBuilder {

    private static final Logger log = LoggerFactory.getLogger(BanIndexBuilder.class);
    private static final String NO_NUMBER = "99999";
    /** Tampon de lecture du gzip : celui par defaut (512 octets) multiplie les appels systeme sur 900 Mo. */
    private static final int BUFFER_SIZE = 1 << 16;
    private static final Pattern ARRONDISSEMENT = Pattern.compile("(.+) \\d+(?:er|e) Arrondissement");
    /**
     * Colonnes sans lesquelles l'index serait vide ou faux. Verifiees AVANT la lecture : sans elles, chaque ligne
     * etait ignoree en silence (et sans {@code code_insee}, toute la France tombait dans un seul agregat en memoire).
     */
    static final List<String> REQUIRED_COLUMNS = List.of(
            "numero", "rep", "nom_voie", "code_postal", "code_insee", "nom_commune", "lat", "lon");

    private BanIndexBuilder() {
    }

    /**
     * @param previousCount nombre d'adresses de l'index en service (0 = aucun) : un nouvel index vide ou en forte
     *                      baisse n'est pas publie, cf. {@link IndexGuard}
     * @return nombre d'adresses numerotees indexees
     */
    static long build(Path csvFile, Directory directory, long previousCount, LongConsumer progress)
            throws IOException {
        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setDelimiter(';')
                .setHeader()
                .setSkipHeaderRecord(true)
                .build();

        try (IndexWriter writer = GeoEntry.openWriter(directory);
             Reader in = new InputStreamReader(new GZIPInputStream(
                     new BufferedInputStream(Files.newInputStream(csvFile), BUFFER_SIZE), BUFFER_SIZE),
                     StandardCharsets.UTF_8);
             CSVParser parser = CSVParser.parse(in, format)) {

            checkColumns(parser.getHeaderNames());
            long addresses = 0;
            long invalidCoordinates = 0;
            Map<String, CityOfArrondissements> cities = new HashMap<>();
            CommuneAggregate commune = null;
            for (CSVRecord record : parser) {
                String street = col(record, "nom_voie");
                Double lat = parseCoordinate(col(record, "lat"), 90);
                Double lon = parseCoordinate(col(record, "lon"), 180);
                if (lat == null || lon == null) {
                    // NaN ou hors bornes : LatLonPoint aurait fait echouer TOUTE l'indexation sur cette seule ligne.
                    invalidCoordinates++;
                    continue;
                }
                if (street.isEmpty()) {
                    continue;
                }
                String insee = col(record, "code_insee");
                if (commune == null || !commune.insee.equals(insee)) {
                    if (commune != null) {
                        commune.flush(writer, cities);
                    }
                    commune = new CommuneAggregate(insee, col(record, "nom_commune"));
                }
                String postcode = col(record, "code_postal");
                StreetAggregate aggregate = commune.add(street, postcode, col(record, "nom_ancienne_commune"),
                        col(record, "nom_ld"), lat, lon);

                String number = number(col(record, "numero"), col(record, "rep"));
                if (!number.isEmpty()) {
                    GeoEntry entry = GeoEntry.address(GeoKind.HOUSENUMBER, number, street, postcode, commune.name, lat, lon, 0);
                    writer.addDocument(entry.toDocument(aggregate.searchText));
                    if (++addresses % 1_000_000 == 0) {
                        log.info("  {} adresses indexees...", addresses);
                        progress.accept(addresses);
                    }
                }
            }
            if (commune != null) {
                commune.flush(writer, cities);
            }
            for (CityOfArrondissements city : cities.values()) {
                writer.addDocument(city.toDocument());
            }
            if (invalidCoordinates > 0) {
                log.warn("{} ligne(s) BAN ignoree(s) : coordonnees absentes, non numeriques ou hors bornes.",
                        invalidCoordinates);
            }
            IndexGuard.checkBeforeCommit("adresses", addresses, previousCount);
            GeoEntry.commit(writer);
            log.info("Index des adresses construit : {} adresses.", addresses);
            return addresses;
        }
    }

    /** Numero affichable : "12", "12 bis". Vide pour un lieu-dit sans numero (99999 dans la BAN). */
    private static String number(String numero, String repetition) {
        if (numero.isEmpty() || NO_NUMBER.equals(numero)) {
            return "";
        }
        return repetition.isEmpty() ? numero : numero + " " + repetition.toLowerCase(Locale.ROOT);
    }

    /** Coordonnee finie et dans [-bound, bound], sinon null. */
    static Double parseCoordinate(String value, double bound) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            double v = Double.parseDouble(value);
            return Double.isFinite(v) && v >= -bound && v <= bound ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static void checkColumns(List<String> header) throws IOException {
        List<String> missing = REQUIRED_COLUMNS.stream().filter(c -> !header.contains(c)).toList();
        if (!missing.isEmpty()) {
            throw new IOException("Format du CSV BAN inattendu : colonne(s) absente(s) " + missing
                    + ". L'index precedent est conserve.");
        }
    }

    private static String col(CSVRecord record, String name) {
        if (!record.isMapped(name) || !record.isSet(name)) {
            return "";
        }
        String value = record.get(name);
        return value == null ? "" : value.trim();
    }

    private static final class CommuneAggregate {
        final String insee;
        final String name;
        final Map<String, StreetAggregate> streets = new LinkedHashMap<>();
        /** Evite de renormaliser le nom a chaque adresse d'une voie : c'etait l'essentiel du temps d'indexation. */
        final Map<String, StreetAggregate> streetsBySpelling = new HashMap<>();
        final Map<String, Integer> postcodes = new HashMap<>();
        double sumLat;
        double sumLon;
        int points;

        CommuneAggregate(String insee, String name) {
            this.insee = insee;
            this.name = name;
        }

        StreetAggregate add(String street, String postcode, String oldCommune, String localityName, double lat, double lon) {
            sumLat += lat;
            sumLon += lon;
            points++;
            postcodes.merge(postcode, 1, Integer::sum);
            StreetAggregate aggregate = streetsBySpelling.computeIfAbsent(street + '|' + postcode,
                    spelling -> streets.computeIfAbsent(String.join(" ", GeoText.rawTokens(street)) + '|' + postcode,
                            key -> new StreetAggregate(street, postcode, GeoText.indexText(
                                    street, postcode, name, oldCommune, localityName))));
            aggregate.add(lat, lon);
            return aggregate;
        }

        void flush(IndexWriter writer, Map<String, CityOfArrondissements> cities) throws IOException {
            for (StreetAggregate street : streets.values()) {
                writer.addDocument(street.toDocument(name));
            }
            if (points == 0 || name.isEmpty()) {
                return;
            }
            Matcher arrondissement = ARRONDISSEMENT.matcher(name);
            if (arrondissement.matches()) {
                cities.computeIfAbsent(arrondissement.group(1), CityOfArrondissements::new).add(this);
            }
            String mainPostcode = postcodes.entrySet().stream()
                    .max(Comparator.comparingInt(Map.Entry::getValue))
                    .map(Map.Entry::getKey)
                    .orElse("");
            GeoEntry entry = new GeoEntry(GeoKind.MUNICIPALITY, name, "", "", mainPostcode, name,
                    sumLat / points, sumLon / points, "", "", "", points);
            writer.addDocument(entry.toDocument(GeoText.indexText(name, String.join(" ", postcodes.keySet()))));
        }
    }

    /**
     * Paris, Lyon et Marseille n'existent dans la BAN que par leurs arrondissements : sans ce document, chercher "paris"
     * ne proposerait pas la ville elle-meme. Pas de code postal unique : il reste vide.
     */
    private static final class CityOfArrondissements {
        final String name;
        double sumLat;
        double sumLon;
        int points;

        CityOfArrondissements(String name) {
            this.name = name;
        }

        void add(CommuneAggregate arrondissement) {
            sumLat += arrondissement.sumLat;
            sumLon += arrondissement.sumLon;
            points += arrondissement.points;
        }

        Document toDocument() {
            GeoEntry entry = new GeoEntry(GeoKind.MUNICIPALITY, name, "", "", "", name,
                    sumLat / points, sumLon / points, "", "", "", points);
            return entry.toDocument(GeoText.indexText(name));
        }
    }

    private static final class StreetAggregate {
        final String street;
        final String postcode;
        final String searchText;
        final DoubleArrayList latLon = new DoubleArrayList(8);

        StreetAggregate(String street, String postcode, String searchText) {
            this.street = street;
            this.postcode = postcode;
            this.searchText = searchText;
        }

        void add(double lat, double lon) {
            latLon.add(lat, lon);
        }

        /** Point representatif : l'adresse reelle la plus proche du barycentre, donc toujours sur la voie. */
        Document toDocument(String city) {
            int count = latLon.size() / 2;
            double centerLat = 0;
            double centerLon = 0;
            for (int i = 0; i < count; i++) {
                centerLat += latLon.get(2 * i) / count;
                centerLon += latLon.get(2 * i + 1) / count;
            }
            int best = 0;
            double bestDistance = Double.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                double dLat = latLon.get(2 * i) - centerLat;
                double dLon = latLon.get(2 * i + 1) - centerLon;
                double distance = dLat * dLat + dLon * dLon;
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = i;
                }
            }
            GeoEntry entry = GeoEntry.address(GeoKind.STREET, "", street, postcode, city,
                    latLon.get(2 * best), latLon.get(2 * best + 1), 0);
            return entry.toDocument(searchText);
        }
    }
}
