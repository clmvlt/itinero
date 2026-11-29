package bzh.stackbzh.org.geocoding;

import bzh.stackbzh.org.geocoding.NearestPlaceIndex.Place;
import bzh.stackbzh.org.geocoding.OsmPoiReader.OsmPoi;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.store.Directory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.function.LongConsumer;
import javax.xml.stream.XMLStreamException;

/**
 * Construit l'index des points d'interet. Les POI OSM portent rarement une adresse complete : sans commune, "carrefour
 * rennes" ne trouverait rien. Chaque POI est donc rattache a la commune de la voie la plus proche, ce qui impose de
 * construire cet index APRES celui des adresses.
 */
final class PoiIndexBuilder {

    private static final Logger log = LoggerFactory.getLogger(PoiIndexBuilder.class);
    private static final int PROGRESS_EVERY = 10_000;

    private PoiIndexBuilder() {
    }

    /**
     * @param addresses     index BAN pour le rattachement aux communes ; null = tags OSM seuls.
     * @param previousCount nombre de POI de l'index en service (0 = aucun) : cf. {@link IndexGuard}
     */
    static long build(Path osmFile, Directory target, Directory addresses, int workerThreads, long previousCount,
                      LongConsumer progress) throws IOException, XMLStreamException {
        NearestPlaceIndex places = addresses != null ? loadPlaces(addresses) : null;
        try (IndexWriter writer = GeoEntry.openWriter(target)) {
            long[] count = {0};
            new OsmPoiReader(osmFile, workerThreads).read(poi -> {
                try {
                    writer.addDocument(toEntryDocument(poi, places));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                if (++count[0] % PROGRESS_EVERY == 0) {
                    progress.accept(count[0]);
                }
            });
            IndexGuard.checkBeforeCommit("points d'interet", count[0], previousCount);
            GeoEntry.commit(writer);
            log.info("Index des points d'interet construit : {} POI.", count[0]);
            return count[0];
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static NearestPlaceIndex loadPlaces(Directory addresses) throws IOException {
        try (IndexReader reader = DirectoryReader.open(addresses)) {
            return NearestPlaceIndex.load(reader);
        }
    }

    private static Document toEntryDocument(OsmPoi poi, NearestPlaceIndex places) {
        Place place = places != null ? places.nearest(poi.lat(), poi.lon()) : null;
        String postcode = place != null && !place.postcode().isEmpty() ? place.postcode() : poi.postcode();
        String city = place != null && !place.city().isEmpty() ? place.city() : poi.city();
        GeoEntry entry = new GeoEntry(GeoKind.POI, poi.name(), poi.houseNumber(), poi.street(), postcode, city,
                poi.lat(), poi.lon(), poi.category().key(), poi.category().label(), poi.brand(), poi.importance());
        return entry.toDocument(GeoText.indexText(poi.name(), poi.brand(), poi.category().label(),
                poi.category().searchTerms(), poi.street(), postcode, city));
    }
}
