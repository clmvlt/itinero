package bzh.stackbzh.org.geocoding;

import com.carrotsearch.hppc.LongArrayList;
import com.carrotsearch.hppc.LongLongHashMap;
import com.carrotsearch.hppc.LongObjectHashMap;
import com.graphhopper.reader.ReaderElement;
import com.graphhopper.reader.ReaderNode;
import com.graphhopper.reader.ReaderRelation;
import com.graphhopper.reader.ReaderWay;
import com.graphhopper.reader.osm.OSMInputFile;
import com.graphhopper.reader.osm.SkipOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.xml.stream.XMLStreamException;

/**
 * Extrait les points d'interet d'un fichier OSM avec le lecteur deja embarque par GraphHopper. Beaucoup de
 * commerces sont dessines comme un batiment (way) ou un multipolygone (relation), pas comme un simple noeud :
 * les ignorer ferait perdre une bonne partie des hypermarches. Or un fichier PBF liste les noeuds AVANT les ways
 * et les relations, d'ou trois passes dans l'ordre inverse : relations (quelles ways garder ?), ways (quels noeuds
 * garder ?), noeuds (POI ponctuels + coordonnees des noeuds retenus). La memoire reste bornee en ne gardant qu'un
 * echantillon des noeuds de chaque contour.
 */
final class OsmPoiReader {

    private static final Logger log = LoggerFactory.getLogger(OsmPoiReader.class);

    private static final int MAX_SAMPLED_NODES = 8;
    private static final long UNSEEN = Long.MIN_VALUE;
    private static final double COORDINATE_FACTOR = 1e7;

    /** Point d'interet lu : champs vides si absents d'OSM. */
    record OsmPoi(String name, String brand, PoiCatalog.Category category, float importance, double lat, double lon,
                  String houseNumber, String street, String postcode, String city) {
    }

    /** Surface (way ou relation) en attente des coordonnees de ses noeuds. */
    private static final class PendingArea {
        final ReaderElement tags;
        final PoiCatalog.Category category;
        final LongArrayList nodes = new LongArrayList(MAX_SAMPLED_NODES);

        PendingArea(ReaderElement tags, PoiCatalog.Category category) {
            this.tags = tags;
            this.category = category;
        }
    }

    private final Path file;
    private final int workerThreads;

    OsmPoiReader(Path file, int workerThreads) {
        this.file = file;
        this.workerThreads = workerThreads;
    }

    void read(Consumer<OsmPoi> sink) throws IOException, XMLStreamException {
        List<PendingArea> areas = new ArrayList<>();
        LongObjectHashMap<List<PendingArea>> relationsByWay = new LongObjectHashMap<>();
        LongLongHashMap coordinates = new LongLongHashMap();

        readRelations(areas, relationsByWay);
        int relationCount = areas.size();
        readWays(areas, relationsByWay, coordinates);
        log.info("POI : {} relations et {} ways retenues, {} noeuds de contour a localiser.", relationCount,
                areas.size() - relationCount, coordinates.size());

        readNodes(coordinates, sink);
        for (PendingArea area : areas) {
            emitArea(area, coordinates, sink);
        }
    }

    private void readRelations(List<PendingArea> areas, LongObjectHashMap<List<PendingArea>> relationsByWay)
            throws IOException, XMLStreamException {
        scan(new SkipOptions(true, true, false), element -> {
            if (element.getType() != ReaderElement.Type.RELATION || !element.hasTag("type", "multipolygon")) {
                return;
            }
            PoiCatalog.Category category = categoryOfNamed(element);
            if (category == null) {
                return;
            }
            PendingArea area = new PendingArea(keepTagsOnly(element), category);
            areas.add(area);
            for (ReaderRelation.Member member : ((ReaderRelation) element).getMembers()) {
                if (member.getType() == ReaderElement.Type.WAY && !"inner".equals(member.getRole())) {
                    List<PendingArea> owners = relationsByWay.get(member.getRef());
                    if (owners == null) {
                        owners = new ArrayList<>(1);
                        relationsByWay.put(member.getRef(), owners);
                    }
                    owners.add(area);
                }
            }
        });
    }

    private void readWays(List<PendingArea> areas, LongObjectHashMap<List<PendingArea>> relationsByWay,
                          LongLongHashMap coordinates) throws IOException, XMLStreamException {
        scan(new SkipOptions(true, false, true), element -> {
            if (element.getType() != ReaderElement.Type.WAY) {
                return;
            }
            ReaderWay way = (ReaderWay) element;
            PoiCatalog.Category category = categoryOfNamed(way);
            if (category != null) {
                PendingArea area = new PendingArea(keepTagsOnly(way), category);
                sampleNodes(way, area, coordinates);
                areas.add(area);
            }
            List<PendingArea> owners = relationsByWay.get(way.getId());
            if (owners != null) {
                for (PendingArea owner : owners) {
                    sampleNodes(way, owner, coordinates);
                }
            }
        });
    }

    private void readNodes(LongLongHashMap coordinates, Consumer<OsmPoi> sink) throws IOException, XMLStreamException {
        scan(new SkipOptions(false, true, true), element -> {
            if (element.getType() != ReaderElement.Type.NODE) {
                return;
            }
            ReaderNode node = (ReaderNode) element;
            int slot = coordinates.indexOf(node.getId());
            if (coordinates.indexExists(slot)) {
                coordinates.indexReplace(slot, pack(node.getLat(), node.getLon()));
            }
            if (node.hasTags()) {
                PoiCatalog.Category category = categoryOfNamed(node);
                if (category != null) {
                    sink.accept(toPoi(node, category, node.getLat(), node.getLon()));
                }
            }
        });
    }

    private void scan(SkipOptions skip, Consumer<ReaderElement> visitor) throws IOException, XMLStreamException {
        try (OSMInputFile input = new OSMInputFile(file.toFile())
                .setWorkerThreads(workerThreads)
                .setSkipOptions(skip)
                .open()) {
            ReaderElement element;
            while ((element = input.getNext()) != null) {
                visitor.accept(element);
            }
        }
    }

    /** Categorie d'un objet porteur d'un nom ou d'une enseigne ; un objet anonyme n'est pas cherchable. */
    private static PoiCatalog.Category categoryOfNamed(ReaderElement element) {
        if (element.getTag("name") == null && element.getTag("brand") == null) {
            return null;
        }
        return PoiCatalog.classify(element);
    }

    /** La liste des noeuds d'une grande way ne doit pas rester en memoire : seuls ses tags nous interessent. */
    private static ReaderElement keepTagsOnly(ReaderElement element) {
        ReaderWay copy = new ReaderWay(element.getId());
        copy.setTags(element.getTags());
        return copy;
    }

    private static void sampleNodes(ReaderWay way, PendingArea area, LongLongHashMap coordinates) {
        LongArrayList nodes = way.getNodes();
        int count = nodes.size();
        int step = Math.max(1, count / MAX_SAMPLED_NODES);
        for (int i = 0; i < count; i += step) {
            long id = nodes.get(i);
            area.nodes.add(id);
            coordinates.put(id, UNSEEN);
        }
    }

    private static void emitArea(PendingArea area, LongLongHashMap coordinates, Consumer<OsmPoi> sink) {
        double lat = 0;
        double lon = 0;
        int seen = 0;
        for (int i = 0; i < area.nodes.size(); i++) {
            long packed = coordinates.get(area.nodes.get(i));
            if (packed != UNSEEN) {
                lat += unpackLat(packed);
                lon += unpackLon(packed);
                seen++;
            }
        }
        if (seen > 0) {
            sink.accept(toPoi(area.tags, area.category, lat / seen, lon / seen));
        }
    }

    private static OsmPoi toPoi(ReaderElement tags, PoiCatalog.Category category, double lat, double lon) {
        String brand = tag(tags, "brand");
        String name = tag(tags, "name");
        return new OsmPoi(name.isEmpty() ? brand : name, brand, category, PoiCatalog.importance(tags, category), lat, lon,
                tag(tags, "addr:housenumber"), tag(tags, "addr:street"), tag(tags, "addr:postcode"), tag(tags, "addr:city"));
    }

    private static String tag(ReaderElement element, String key) {
        String value = element.getTag(key);
        return value == null ? "" : value.trim();
    }

    static long pack(double lat, double lon) {
        int latInt = (int) Math.round(lat * COORDINATE_FACTOR);
        int lonInt = (int) Math.round(lon * COORDINATE_FACTOR);
        return ((long) latInt << 32) | (lonInt & 0xFFFFFFFFL);
    }

    static double unpackLat(long packed) {
        return (int) (packed >> 32) / COORDINATE_FACTOR;
    }

    static double unpackLon(long packed) {
        return (int) packed / COORDINATE_FACTOR;
    }
}
