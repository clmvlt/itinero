package bzh.stackbzh.org.geocoding;

import org.apache.lucene.analysis.core.WhitespaceAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.LatLonDocValuesField;
import org.apache.lucene.document.LatLonPoint;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexCommit;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Un document de l'index de recherche : adresse, voie, commune ou point d'interet. Les index BAN et POI
 * partagent ce schema, ce qui permet de les interroger d'un seul tenant ({@code MultiReader}).
 *
 * @param name          nom du POI, de la voie ou de la commune (ce que designe le resultat)
 * @param houseNumber   numero affichable ("12 bis") ; vide si sans objet
 * @param weight        importance statique : nombre d'adresses d'une commune, multiplicateur d'importance d'un POI
 *                      ({@link PoiCatalog}), 0 sinon
 */
record GeoEntry(GeoKind kind, String name, String houseNumber, String street, String postcode, String city,
                double lat, double lon, String category, String categoryLabel, String brand, float weight) {

    static final String FIELD_SEARCH = "search";
    static final String FIELD_KIND = "kind";
    static final String FIELD_NUMBER = "numkey";
    static final String FIELD_GEO = "geo";

    private static final String STORED_NAME = "name";
    private static final String STORED_NUMBER = "num";
    private static final String STORED_STREET = "street";
    private static final String STORED_POSTCODE = "postcode";
    private static final String STORED_CITY = "city";
    private static final String STORED_LAT = "lat";
    private static final String STORED_LON = "lon";
    private static final String STORED_CATEGORY = "cat";
    private static final String STORED_CATEGORY_LABEL = "catLabel";
    private static final String STORED_BRAND = "brand";
    private static final String STORED_WEIGHT = "weight";

    /**
     * A incrementer a chaque changement de schema : un index d'une autre version (y compris l'ancien format sans
     * version) est reconstruit au demarrage au lieu de renvoyer silencieusement des resultats vides.
     */
    static final String SCHEMA_VERSION = "3"; // 3 : GeoText Unicode (lettres non ASCII, NFKD)
    private static final String COMMIT_SCHEMA_KEY = "geoSchema";

    /** Frequences sans positions : la recherche n'utilise pas de requete de phrase, l'index est bien plus petit. */
    private static final FieldType SEARCH_FIELD_TYPE = searchFieldType();

    private static FieldType searchFieldType() {
        FieldType type = new FieldType();
        type.setIndexOptions(IndexOptions.DOCS_AND_FREQS);
        type.setTokenized(true);
        type.freeze();
        return type;
    }

    static GeoEntry address(GeoKind kind, String number, String street, String postcode, String city,
                            double lat, double lon, float weight) {
        return new GeoEntry(kind, street, number, street, postcode, city, lat, lon, "", "", "", weight);
    }

    /**
     * {@code commitOnClose=false} : un index partiel (fichier source tronque, disque plein) n'est jamais
     * publie ; le dernier commit valide reste en place tant que {@link #commit} n'a pas ete appele.
     */
    static IndexWriter openWriter(Directory directory) throws IOException {
        return new IndexWriter(directory, new IndexWriterConfig(new WhitespaceAnalyzer())
                .setOpenMode(IndexWriterConfig.OpenMode.CREATE)
                .setRAMBufferSizeMB(256)
                .setCommitOnClose(false));
    }

    /**
     * Fusionne les segments puis publie l'index. L'index ne sera plus jamais modifie (il est reconstruit, pas mis a
     * jour) : quelques gros segments au lieu de dizaines raccourcissent chaque recherche (un dictionnaire de termes et
     * une liste de postings par segment). Cout : une a deux minutes de plus a la construction.
     */
    static void commit(IndexWriter writer) throws IOException {
        writer.forceMerge(MERGED_SEGMENTS);
        writer.setLiveCommitData(Map.of(COMMIT_SCHEMA_KEY, SCHEMA_VERSION).entrySet());
        writer.commit();
    }

    /** Segments apres fusion : quelques-uns plutot qu'un seul, pour garder une recherche parallelisable par segment. */
    static final int MERGED_SEGMENTS = 3;

    /** true si le dossier contient un index complet du schema courant. */
    static boolean hasCurrentSchema(Directory directory) throws IOException {
        if (!DirectoryReader.indexExists(directory)) {
            return false;
        }
        List<IndexCommit> commits = DirectoryReader.listCommits(directory);
        return SCHEMA_VERSION.equals(commits.get(commits.size() - 1).getUserData().get(COMMIT_SCHEMA_KEY));
    }

    /** Identifiant comparable du numero : "12 bis" -> "12bis". */
    static String numberKey(String number) {
        return String.join("", GeoText.rawTokens(number));
    }

    Document toDocument(String searchText) {
        Document doc = new Document();
        doc.add(new Field(FIELD_SEARCH, searchText, SEARCH_FIELD_TYPE));
        doc.add(new StringField(FIELD_KIND, kind.apiName(), Field.Store.YES));
        doc.add(new LatLonPoint(FIELD_GEO, lat, lon));
        doc.add(new LatLonDocValuesField(FIELD_GEO, lat, lon));
        doc.add(new StoredField(STORED_LAT, lat));
        doc.add(new StoredField(STORED_LON, lon));
        addIfPresent(doc, STORED_NAME, name);
        addIfPresent(doc, STORED_STREET, street);
        addIfPresent(doc, STORED_POSTCODE, postcode);
        addIfPresent(doc, STORED_CITY, city);
        addIfPresent(doc, STORED_CATEGORY, category);
        addIfPresent(doc, STORED_CATEGORY_LABEL, categoryLabel);
        addIfPresent(doc, STORED_BRAND, brand);
        if (!houseNumber.isEmpty()) {
            doc.add(new StoredField(STORED_NUMBER, houseNumber));
            doc.add(new StringField(FIELD_NUMBER, numberKey(houseNumber), Field.Store.NO));
        }
        if (weight > 0) {
            doc.add(new StoredField(STORED_WEIGHT, weight));
        }
        return doc;
    }

    private static void addIfPresent(Document doc, String field, String value) {
        if (!value.isEmpty()) {
            doc.add(new StoredField(field, value));
        }
    }

    static GeoEntry fromDocument(Document doc) {
        var weight = doc.getField(STORED_WEIGHT);
        return new GeoEntry(GeoKind.fromApiName(doc.get(FIELD_KIND)), text(doc, STORED_NAME),
                text(doc, STORED_NUMBER), text(doc, STORED_STREET), text(doc, STORED_POSTCODE), text(doc, STORED_CITY),
                doc.getField(STORED_LAT).numericValue().doubleValue(),
                doc.getField(STORED_LON).numericValue().doubleValue(),
                text(doc, STORED_CATEGORY), text(doc, STORED_CATEGORY_LABEL), text(doc, STORED_BRAND),
                weight == null ? 0f : weight.numericValue().floatValue());
    }

    private static String text(Document doc, String field) {
        String value = doc.get(field);
        return value == null ? "" : value;
    }

    /** Libelle lisible, selon la nature du resultat. */
    String label() {
        String place = (postcode + " " + city).trim();
        String address = (houseNumber + " " + street).trim();
        return switch (kind) {
            case MUNICIPALITY -> place;
            case POI -> join(name, address, place);
            default -> join(address, place);
        };
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) {
                sb.append(sb.length() > 0 ? ", " : "").append(part);
            }
        }
        return sb.toString();
    }
}
