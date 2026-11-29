package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.geocoding.dto.AddressResult;
import bzh.stackbzh.org.status.StatusRegistry;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bout en bout sans reseau ni Spring : un mini fichier BAN et un mini fichier OSM (XML, lu par le meme lecteur que le
 * PBF) passent par la vraie construction d'index, puis par la vraie recherche. Chaque cas correspond a une requete qui
 * echouait ou renvoyait un mauvais resultat avec l'ancien moteur.
 */
class GeoSearchTest {

    private static final double RENNES_LAT = 48.1147;
    private static final double RENNES_LON = -1.6794;
    private static final Set<GeoKind> ALL = EnumSet.allOf(GeoKind.class);

    private static final String BAN = """
            id;numero;rep;nom_voie;code_postal;code_insee;nom_commune;nom_ancienne_commune;lon;lat;nom_ld
            a;12;;Rue du Bocage;35000;35238;Rennes;;-1.68;48.11;
            b;14;;Rue du Bocage;35000;35238;Rennes;;-1.681;48.111;
            c;12;bis;Rue du Bocage;35000;35238;Rennes;;-1.682;48.112;
            d;1;;Rue du Parc du Bocage;35000;35238;Rennes;;-1.67;48.12;
            e;3;;Rue d'Alsace;35000;35238;Rennes;;-1.66;48.10;
            f;8;;Rue du 8 Mai 1945;35200;35238;Rennes;;-1.65;48.09;
            g;2;;Avenue de l'Europe;35200;35238;Rennes;;-1.64;48.08;
            h;5;;Boulevard de la Liberté;35000;35238;Rennes;;-1.675;48.105;
            i;1;;Rue du Carrefour;35000;35238;Rennes;;-1.69;48.13;
            j;7;;Rue de Rennes;44000;44109;Nantes;;-1.55;47.21;
            k;12;;Rue du Bocage;44000;44109;Nantes;;-1.56;47.22;
            l;9;;Place du Sacré-Cœur;44000;44109;Nantes;;-1.57;47.23;
            m;4;;Rue de la Plage;35400;35288;Saint-Malo;;-2.02;48.65;
            n;6;;Rue du Port;35400;35288;Saint-Malo;;-2.03;48.64;
            o;1;;Rue de Rivoli;75001;75101;Paris 1er Arrondissement;;2.34;48.86;
            p;2;;Rue de Belleville;75019;75119;Paris 19e Arrondissement;;2.38;48.87;
            q;1;;Rue du Bourg;52370;52421;Rennepont;;4.85;48.15;
            r;3;;Voie la canebiere;13001;13201;Marseille 1er Arrondissement;;5.38;43.297;
            s;20;;Quai de la Fosse;44000;44109;Nantes;;-1.565;47.211;
            t;2;;Rue du Château;57490;57322;L'Hôpital;;6.73;49.16;
            """;
    private static final long NUMBERED_ADDRESSES = 20;

    private static final String OSM = """
            <?xml version='1.0' encoding='UTF-8'?>
            <osm version="0.6">
              <node id="1" lat="48.1100" lon="-1.6800">
                <tag k="shop" v="supermarket"/><tag k="name" v="Carrefour Market"/><tag k="brand" v="Carrefour"/>
              </node>
              <node id="2" lat="47.2100" lon="-1.5500">
                <tag k="shop" v="supermarket"/><tag k="brand" v="Carrefour"/>
              </node>
              <node id="3" lat="48.1050" lon="-1.6750">
                <tag k="shop" v="bakery"/><tag k="name" v="Au Bon Pain"/>
              </node>
              <node id="4" lat="48.1000" lon="-1.6600">
                <tag k="highway" v="bus_stop"/><tag k="name" v="Arret Republique"/>
              </node>
              <node id="5" lat="48.1000" lon="-1.6000"><tag k="amenity" v="bench"/><tag k="name" v="Banc"/></node>
              <node id="6" lat="48.0900" lon="-1.6500"><tag k="amenity" v="pharmacy"/></node>
              <node id="7" lat="48.8600" lon="2.3400"><tag k="shop" v="tobacco"/><tag k="name" v="Tour Eiffel"/></node>
              <node id="8" lat="48.8584" lon="2.2945">
                <tag k="tourism" v="attraction"/><tag k="name" v="Tour Eiffel"/><tag k="wikidata" v="Q243"/>
              </node>
              <node id="33" lat="48.6480" lon="-2.0260">
                <tag k="railway" v="station"/><tag k="name" v="Saint-Malo"/><tag k="wikidata" v="Q1"/>
              </node>
              <node id="30" lat="47.2110" lon="-1.5510">
                <tag k="amenity" v="townhall"/><tag k="name" v="Hotel de Ville"/>
              </node>
              <node id="31" lat="48.1090" lon="-1.6790">
                <tag k="amenity" v="fuel"/><tag k="name" v="Total"/>
              </node>
              <node id="32" lat="47.2120" lon="-1.5520">
                <tag k="amenity" v="fuel"/><tag k="name" v="Esso"/>
              </node>
              <node id="9" lat="48.1101" lon="-1.6801">
                <tag k="amenity" v="charging_station"/><tag k="name" v="Carrefour Market"/>
              </node>
              <node id="40" lat="43.2972" lon="5.3805">
                <tag k="amenity" v="restaurant"/><tag k="name" v="Le Canebière"/>
              </node>
              <node id="41" lat="47.2112" lon="-1.5652">
                <tag k="tourism" v="attraction"/><tag k="name" v="Quai de la Fosse"/>
              </node>
              <node id="42" lat="48.1215" lon="-1.6935">
                <tag k="amenity" v="hospital"/><tag k="name" v="Hôpital Pontchaillou"/>
              </node>
              <node id="10" lat="48.2000" lon="-1.7000"/>
              <node id="11" lat="48.2000" lon="-1.6900"/>
              <node id="12" lat="48.2100" lon="-1.6900"/>
              <node id="13" lat="48.2100" lon="-1.7000"/>
              <node id="20" lat="48.1000" lon="-1.7000"/>
              <node id="21" lat="48.1000" lon="-1.6800"/>
              <way id="100">
                <nd ref="10"/><nd ref="11"/><nd ref="12"/><nd ref="13"/><nd ref="10"/>
                <tag k="shop" v="doityourself"/><tag k="name" v="Leroy Merlin"/>
              </way>
              <way id="101">
                <nd ref="20"/><nd ref="21"/>
              </way>
              <relation id="200">
                <member type="way" ref="101" role="outer"/>
                <tag k="type" v="multipolygon"/><tag k="tourism" v="museum"/><tag k="name" v="Musee de Bretagne"/>
              </relation>
            </osm>
            """;

    @TempDir
    static Path dir;
    private static AddressSearchService service;

    @BeforeAll
    static void buildIndexes() throws IOException {
        Path ban = dir.resolve("ban.csv.gz");
        try (Writer out = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(ban)), StandardCharsets.UTF_8)) {
            out.write(BAN);
        }
        Path osm = dir.resolve("france.osm");
        Files.writeString(osm, OSM);
        service = new AddressSearchService(ban.toString(), dir.resolve("addresses").toString(), false, 10000,
                osm.toString(), true, dir.resolve("pois").toString(), 1, new StatusRegistry());
        service.initialize();
        service.initializePoi();
    }

    @AfterAll
    static void closeIndexes() throws IOException {
        service.close();
    }

    private static List<AddressResult> search(String q) {
        return service.search(q, 10, null, null, ALL);
    }

    private static List<AddressResult> searchNearRennes(String q) {
        return service.search(q, 10, RENNES_LAT, RENNES_LON, ALL);
    }

    private static AddressResult first(String q) {
        List<AddressResult> results = search(q);
        assertFalse(results.isEmpty(), "aucun resultat pour : " + q);
        return results.get(0);
    }

    @Test
    void indexesOnlyAddressesWithANumberInTheAddressCount() {
        assertTrue(service.isReady());
        assertEquals(NUMBERED_ADDRESSES, service.documentCount());
    }

    @Test
    void streetQueryReturnsOneResultPerStreetWithoutNumber() {
        List<AddressResult> results = search("rue du bocage");
        List<AddressResult> rennes = results.stream()
                .filter(r -> r.label().equals("Rue du Bocage, 35000 Rennes")).toList();
        assertEquals(1, rennes.size());
        assertEquals("street", rennes.get(0).type());
        assertEquals("", rennes.get(0).houseNumber());
    }

    @Test
    void exactStreetRanksBeforePartialMatch() {
        List<String> labels = search("rue du bocage").stream().map(AddressResult::label).toList();
        assertTrue(labels.indexOf("Rue du Bocage, 35000 Rennes") < labels.indexOf("Rue du Parc du Bocage, 35000 Rennes"));
    }

    @Test
    void numberSelectsThePreciseAddressAndItsRepetitionIndex() {
        AddressResult plain = first("12 rue du bocage rennes");
        assertEquals("housenumber", plain.type());
        assertEquals("12 Rue du Bocage, 35000 Rennes", plain.label());

        AddressResult bis = first("12 bis rue du bocage rennes");
        assertEquals("12 bis", bis.houseNumber());
        assertEquals("12 bis Rue du Bocage, 35000 Rennes", bis.label());
        assertEquals("12 bis", first("12bis rue du bocage rennes").houseNumber());
    }

    @Test
    void numberAcceptedAfterTheStreet() {
        assertEquals("14", first("rue du bocage rennes 14").houseNumber());
        // Indice de repetition en mot separe, apres la voie.
        assertEquals("12 bis", first("rue du bocage rennes 12 bis").houseNumber());
    }

    @Test
    void unknownNumberFallsBackToTheStreet() {
        AddressResult result = first("99 rue du bocage rennes");
        assertEquals("street", result.type());
        assertEquals("Rue du Bocage, 35000 Rennes", result.label());
    }

    @Test
    void numbersInsideAStreetNameAreNotHouseNumbers() {
        AddressResult street = first("rue du 8 mai 1945");
        assertEquals("street", street.type());

        // Le 8 du nom de la voie ne doit pas faire remonter les autres numeros.
        List<AddressResult> precise = search("8 rue du 8 mai 1945");
        assertEquals("8 Rue du 8 Mai 1945, 35200 Rennes", precise.get(0).label());
    }

    @Test
    void apostrophesAndElisionsMatch() {
        assertEquals("Rue d'Alsace, 35000 Rennes", first("rue d'alsace").label());
        assertEquals("Rue d'Alsace, 35000 Rennes", first("rue alsace rennes").label());
        assertEquals("Avenue de l'Europe, 35200 Rennes", first("avenue de l'europe rennes").label());
    }

    /** Apostrophe omise, article colle : la recherche approchee ne le rattrapait pas (meme premiere lettre exigee). */
    @Test
    void elidedArticleWithoutApostropheMatches() {
        assertEquals("Rue d'Alsace, 35000 Rennes", first("rue dalsace rennes").label());
        assertEquals("Rue d'Alsace, 35000 Rennes", first("rue dals").label(), "en cours de saisie");
        assertEquals("Avenue de l'Europe, 35200 Rennes", first("avenue leurope").label());
        // Une fausse elision ne doit rien casser : "rennes" n'est pas "r'ennes", "lhopital" trouve L'Hopital.
        assertEquals("35000 Rennes", first("rennes").label());
        assertEquals("57490 L'Hôpital", first("lhopital").label());
    }

    /**
     * Un POI qui porte le nom exact d'une voie de sa commune (arret, restaurant) passe juste derriere la voie, et le
     * « Voie » generique de la BAN ("Voie la canebiere") ne compte pas dans la couverture du nom.
     */
    @Test
    void streetComesBeforeAPoiNamedAfterIt() {
        List<AddressResult> fosse = search("quai de la fosse nantes");
        assertEquals("street", fosse.get(0).type());
        assertEquals("Quai de la Fosse, 44000 Nantes", fosse.get(0).label());
        assertTrue(fosse.stream().anyMatch(r -> r.type().equals("poi")), "le POI reste propose");

        AddressResult canebiere = first("la canebiere marseille");
        assertEquals("street", canebiere.type());
        assertEquals("Voie la canebiere, 13001 Marseille 1er Arrondissement", canebiere.label());
        assertEquals("3 Voie la canebiere, 13001 Marseille 1er Arrondissement",
                first("3 la canebiere marseille").label());
        // Un POI dont le nom ne fait que CONTENIR celui de la voie n'est pas concerne.
        assertEquals("poi", first("carrefour market").type());
    }

    /**
     * Une commune nommee exactement echappe a la distance a proportion de sa taille : un village homonyme d'un nom
     * commun ne passe plus devant le POI voisin, mais sans position (ou pour une grande ville) il reste trouve.
     */
    @Test
    void smallMunicipalityNamedLikeACategoryDoesNotBeatTheNearbyPoi() {
        AddressResult near = searchNearRennes("hopital").get(0);
        assertEquals("poi", near.type());
        assertEquals("Hôpital Pontchaillou", near.name());
        assertEquals("57490 L'Hôpital", first("l'hopital").label(), "sans position : la commune");
    }

    @Test
    void ligaturesAndAccentsMatch() {
        assertEquals("Place du Sacré-Cœur, 44000 Nantes", first("sacré-cœur").label());
        assertEquals("Place du Sacré-Cœur, 44000 Nantes", first("sacre coeur").label());
    }

    @Test
    void abbreviationsMatch() {
        assertEquals("Boulevard de la Liberté, 35000 Rennes", first("bd de la liberte rennes").label());
        assertEquals("Avenue de l'Europe, 35200 Rennes", first("av europe").label());
        assertEquals("35400 Saint-Malo", first("st malo").label());
    }

    @Test
    void municipalityComesFirstAndIsUnique() {
        AddressResult rennes = first("rennes");
        assertEquals("municipality", rennes.type());
        assertEquals("35000 Rennes", rennes.label());
        assertEquals(1, search("rennes").stream().filter(r -> r.type().equals("municipality")).count());
    }

    @Test
    void municipalityFoundByAnyOfItsPostcodes() {
        assertTrue(search("35200").stream().anyMatch(r -> r.type().equals("municipality") && r.city().equals("Rennes")));
    }

    @Test
    void municipalityIsNotPenalizedByDistance() {
        AddressResult nantes = service.search("nantes", 10, RENNES_LAT, RENNES_LON, ALL).get(0);
        assertEquals("municipality", nantes.type());
        assertEquals("Nantes", nantes.city());
    }

    @Test
    void cityOfArrondissementsExistsAsAWhole() {
        AddressResult paris = first("paris");
        assertEquals("municipality", paris.type());
        assertEquals("Paris", paris.label());
        assertEquals("Paris 19e Arrondissement", first("paris 19").city());
    }

    @Test
    void municipalityBeatsANotablePoiOfTheSameName() {
        assertEquals("municipality", first("saint malo").type());
    }

    @Test
    void streetInACommuneNamedLikeAWordOfTheStreetIsNotFavored() {
        List<AddressResult> results = search("rue du port");
        assertEquals("Saint-Malo", results.get(0).city());
    }

    @Test
    void pluralIsNotTakenForAPrefix() {
        assertTrue(search("rennes").stream().noneMatch(r -> r.label().contains("Rennepont")));
    }

    @Test
    void postcodeAloneFindsTheMunicipalityFirst() {
        assertEquals("municipality", first("35000").type());
    }

    @Test
    void wordFoundInTheNameBeatsAWordFoundInTheCity() {
        assertEquals("Rue du Port, 35400 Saint-Malo", first("rue du port").label());
        assertEquals("Rue du Bocage", first("rue bocage").street());
    }

    @Test
    void beingInTheCityBeatsASimilarName() {
        assertEquals("Rennes", first("carrefour rennes").city());
    }

    @Test
    void singleLetterOnlyProposesMunicipalities() {
        assertTrue(search("r").stream().allMatch(r -> r.type().equals("municipality")));
        assertFalse(search("r").isEmpty());
    }

    @Test
    void typoIsCorrected() {
        assertEquals("Rue du Bocage", first("rue du bocaje rennes").street());
        AddressResult poi = first("carefour rennes");
        assertEquals("poi", poi.type());
        assertEquals("Carrefour Market", poi.name());
    }

    @Test
    void lastWordIsCompleted() {
        assertEquals("Rue du Bocage, 35000 Rennes", first("rue du bocage ren").label());
    }

    @Test
    void poiFoundByNameWithCommuneFromTheNearestAddress() {
        AddressResult poi = first("carrefour rennes");
        assertEquals("poi", poi.type());
        assertEquals("Rennes", poi.city());
        assertEquals("35000", poi.postcode());
        assertEquals("shop=supermarket", poi.category());
        assertEquals("Supermarche", poi.categoryLabel());
        assertEquals("Carrefour", poi.brand());
        assertEquals("Carrefour Market, 35000 Rennes", poi.label());
    }

    @Test
    void poiRanksBeforeAStreetContainingTheSameWord() {
        List<String> types = search("carrefour").stream().map(AddressResult::type).toList();
        assertEquals("poi", types.get(0));
    }

    @Test
    void notableAndMajorPoisComeFirstAmongTheSameName() {
        assertEquals("tourism=attraction", first("tour eiffel").category());
        assertEquals("shop=supermarket", first("carrefour market").category());
    }

    @Test
    void categoryKeywordKeepsProximityRanking() {
        // "essence" n'est ni dans le nom ni dans le libelle : seulement un mot-cle de la categorie, non stocke.
        List<AddressResult> stations = service.search("essence", 2, 47.21, -1.55, EnumSet.of(GeoKind.POI));
        assertEquals("Esso", stations.get(0).name());
        assertEquals("Total", stations.get(1).name());
        assertTrue(stations.get(1).score() > 0);
    }

    @Test
    void poiWithoutNameUsesItsBrand() {
        List<AddressResult> results = service.search("carrefour nantes", 10, null, null, EnumSet.of(GeoKind.POI));
        assertEquals("Carrefour", results.get(0).name());
        assertEquals("Nantes", results.get(0).city());
    }

    @Test
    void poiFoundByCategoryNearAPosition() {
        AddressResult bakery = searchNearRennes("boulangerie").get(0);
        assertEquals("Au Bon Pain", bakery.name());
        assertNotNull(bakery.distanceMeters());
        assertEquals("Supermarche", service.search("supermarche", 1, RENNES_LAT, RENNES_LON, ALL).get(0).categoryLabel());
    }

    @Test
    void proximityPrefersTheClosestPoi() {
        List<AddressResult> results = service.search("carrefour", 10, 47.21, -1.55, EnumSet.of(GeoKind.POI));
        assertEquals("Nantes", results.get(0).city());
    }

    @Test
    void poiDrawnAsAWayOrRelationIsLocatedAtItsCenter() {
        AddressResult way = first("leroy merlin");
        assertEquals("shop=doityourself", way.category());
        assertEquals(48.204, way.lat(), 0.01);
        assertEquals(-1.696, way.lon(), 0.01);

        AddressResult relation = first("musee de bretagne");
        assertEquals("tourism=museum", relation.category());
        assertEquals(48.10, relation.lat(), 0.001);
        assertEquals(-1.69, relation.lon(), 0.001);
    }

    @Test
    void irrelevantOrAnonymousObjectsAreNotIndexed() {
        assertTrue(search("republique").isEmpty());
        assertTrue(search("banc").stream().noneMatch(r -> r.type().equals("poi")));
        assertEquals(15, service.poiCount());
    }

    @Test
    void typesFilterRestrictsResults() {
        assertTrue(service.search("carrefour", 10, null, null, EnumSet.of(GeoKind.STREET)).stream()
                .allMatch(r -> r.type().equals("street")));
        assertTrue(service.search("rennes", 10, null, null, EnumSet.of(GeoKind.POI)).stream()
                .allMatch(r -> r.type().equals("poi")));
        assertEquals("housenumber", service.search("12 rue du bocage", 10, null, null,
                EnumSet.of(GeoKind.HOUSENUMBER)).get(0).type());
    }

    @Test
    void nonPoiResultsHaveNoPoiFields() {
        AddressResult street = first("rue du port");
        assertNull(street.name());
        assertNull(street.category());
        assertNull(street.brand());
        assertNull(street.distanceMeters());
    }

    @Test
    void blankOrStopWordQueriesDoNotFail() {
        assertTrue(search("   ").isEmpty());
        assertTrue(search("?!").isEmpty());
        assertTrue(search("rue de la de la du").stream().allMatch(r -> r.label() != null));
    }

    @Test
    void anIndexFromAnOlderSchemaIsRebuilt(@TempDir Path other) throws IOException {
        Path index = other.resolve("addresses");
        Files.createDirectories(index);
        try (Directory directory = FSDirectory.open(index);
             IndexWriter old = new IndexWriter(directory, new IndexWriterConfig())) {
            old.addDocument(new Document());
            old.commit();
        }
        AddressSearchService migrated = new AddressSearchService(dir.resolve("ban.csv.gz").toString(), index.toString(),
                false, 10000, dir.resolve("absent.osm").toString(), false, other.resolve("pois").toString(), 1,
                new StatusRegistry());
        assertFalse(migrated.hasUsableAddressIndex());

        migrated.initialize();

        assertTrue(migrated.hasUsableAddressIndex());
        assertEquals(NUMBERED_ADDRESSES, migrated.documentCount());
        migrated.close();
    }

    @Test
    void searchesRunningDuringAnIndexSwitchDoNotFail() throws Exception {
        AtomicBoolean rebuilding = new AtomicBoolean(true);
        ExecutorService searchers = Executors.newFixedThreadPool(4);
        List<Future<Integer>> runs = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            runs.add(searchers.submit(() -> {
                int searches = 0;
                while (rebuilding.get()) {
                    assertFalse(search("rue du bocage").isEmpty());
                    searches++;
                }
                return searches;
            }));
        }
        try {
            service.rebuildPoiIndex();
            service.reload();
            service.rebuildPoiIndex();
        } finally {
            rebuilding.set(false);
        }
        for (Future<Integer> run : runs) {
            assertTrue(run.get() > 0);
        }
        searchers.shutdown();
        assertEquals("Carrefour Market", first("carrefour rennes").name());
    }

    @Test
    void poisAreOptional(@TempDir Path other) throws IOException {
        AddressSearchService withoutPoi = new AddressSearchService(dir.resolve("ban.csv.gz").toString(),
                other.resolve("addresses").toString(), false, 10000, other.resolve("absent.osm").toString(), true,
                other.resolve("pois").toString(), 1, new StatusRegistry());
        withoutPoi.initialize();
        withoutPoi.initializePoi();
        assertTrue(withoutPoi.isReady());
        assertFalse(withoutPoi.isPoiReady());
        assertEquals("Rue du Port, 35400 Saint-Malo",
                withoutPoi.search("rue du port", 5, null, null, ALL).get(0).label());
        withoutPoi.close();
    }

    @Test
    void unavailableWithoutAnyData(@TempDir Path other) {
        AddressSearchService empty = new AddressSearchService(other.resolve("absent.csv.gz").toString(),
                other.resolve("addresses").toString(), false, 10000, other.resolve("absent.osm").toString(), true,
                other.resolve("pois").toString(), 1, new StatusRegistry());
        empty.initialize();
        assertFalse(empty.isReady());
        assertThrows(AddressSearchService.GeocodingUnavailableException.class,
                () -> empty.search("rennes", 5, null, null, ALL));
    }
}
