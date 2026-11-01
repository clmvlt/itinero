package bzh.stackbzh.org.geocoding;

import com.carrotsearch.hppc.IntArrayList;
import com.carrotsearch.hppc.LongObjectHashMap;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.BytesRef;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Commune de la voie la plus proche d'un point, en memoire. Rattacher ~1 million de POI demande une recherche
 * tres rapide : interroger l'index Lucene (arbre de points + lecture du document, sur 29 M de documents) coutait
 * plus de 30 ms par POI, soit une heure de construction. Une grille des ~3 M de voies repond en quelques dizaines
 * de microsecondes et n'occupe la memoire que le temps de la construction.
 */
final class NearestPlaceIndex {

    record Place(String postcode, String city) {
    }

    /** Une cellule fait au moins ~3,5 km de cote en France : les 9 cellules voisines couvrent {@code MAX_METERS}. */
    private static final double CELL_DEGREES = 0.05;
    private static final double MAX_METERS = 3000;
    private static final double METERS_PER_DEGREE = 111_320;

    private final LongObjectHashMap<IntArrayList> cells = new LongObjectHashMap<>();
    private final List<Place> places = new ArrayList<>();
    private float[] lats = new float[1 << 20];
    private float[] lons = new float[1 << 20];
    private int[] placeIds = new int[1 << 20];
    private int size;

    private NearestPlaceIndex() {
    }

    static NearestPlaceIndex load(IndexReader addresses) throws IOException {
        NearestPlaceIndex index = new NearestPlaceIndex();
        PostingsEnum streets = MultiTerms.getTermPostingsEnum(addresses, GeoEntry.FIELD_KIND,
                new BytesRef(GeoKind.STREET.apiName()), PostingsEnum.NONE);
        if (streets == null) {
            return index;
        }
        StoredFields storedFields = addresses.storedFields();
        Map<Place, Integer> ids = new HashMap<>();
        int doc;
        while ((doc = streets.nextDoc()) != DocIdSetIterator.NO_MORE_DOCS) {
            GeoEntry street = GeoEntry.fromDocument(storedFields.document(doc));
            Place place = new Place(street.postcode(), street.city());
            Integer id = ids.get(place);
            if (id == null) {
                id = index.places.size();
                index.places.add(place);
                ids.put(place, id);
            }
            index.add(street.lat(), street.lon(), id);
        }
        return index;
    }

    private void add(double lat, double lon, int placeId) {
        if (size == lats.length) {
            lats = Arrays.copyOf(lats, size * 2);
            lons = Arrays.copyOf(lons, size * 2);
            placeIds = Arrays.copyOf(placeIds, size * 2);
        }
        lats[size] = (float) lat;
        lons[size] = (float) lon;
        placeIds[size] = placeId;
        long cell = cell(cellOf(lat), cellOf(lon));
        IntArrayList points = cells.get(cell);
        if (points == null) {
            points = new IntArrayList();
            cells.put(cell, points);
        }
        points.add(size);
        size++;
    }

    /** @return la commune de la voie la plus proche, ou null si aucune a moins de 3 km. */
    Place nearest(double lat, double lon) {
        double lonScale = Math.cos(Math.toRadians(lat));
        double maxDegrees = MAX_METERS / METERS_PER_DEGREE;
        double best = maxDegrees * maxDegrees;
        int bestId = -1;
        int latCell = cellOf(lat);
        int lonCell = cellOf(lon);
        for (int i = latCell - 1; i <= latCell + 1; i++) {
            for (int j = lonCell - 1; j <= lonCell + 1; j++) {
                IntArrayList points = cells.get(cell(i, j));
                if (points == null) {
                    continue;
                }
                for (int k = 0; k < points.size(); k++) {
                    int point = points.get(k);
                    double dLat = lats[point] - lat;
                    double dLon = (lons[point] - lon) * lonScale;
                    double distance = dLat * dLat + dLon * dLon;
                    if (distance < best) {
                        best = distance;
                        bestId = point;
                    }
                }
            }
        }
        return bestId < 0 ? null : places.get(placeIds[bestId]);
    }

    private static int cellOf(double degrees) {
        return (int) Math.floor(degrees / CELL_DEGREES);
    }

    private static long cell(int latCell, int lonCell) {
        return ((long) latCell << 32) | (lonCell & 0xFFFFFFFFL);
    }
}
