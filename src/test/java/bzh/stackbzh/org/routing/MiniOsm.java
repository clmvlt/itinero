package bzh.stackbzh.org.routing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Petit reseau routier synthetique au format OSM XML (lu par le meme lecteur GraphHopper que le .osm.pbf) : une
 * grille de rues residentielles a double sens, assez grande pour que des itineraires aient un sens, assez petite
 * pour etre importee (avec CH) en moins d'une seconde. Sert aux tests sans donnees ni reseau.
 */
public final class MiniOsm {

    /** Coin sud-ouest de la grille (Rennes). */
    public static final double LAT0 = 48.100;
    public static final double LON0 = -1.700;
    /** Ecart entre deux rues, en degres (~550 m en latitude, ~370 m en longitude). */
    public static final double STEP = 0.005;
    public static final int SIZE = 8;

    private MiniOsm() {
    }

    /** Coordonnees [lat, lon] de l'intersection (row, col), 0 <= row, col < {@link #SIZE}. */
    public static double[] node(int row, int col) {
        return new double[]{LAT0 + row * STEP, LON0 + col * STEP};
    }

    public static Path write(Path dir) throws IOException {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<osm version=\"0.6\">\n");
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                double[] p = node(r, c);
                xml.append(String.format(Locale.ROOT, "  <node id=\"%d\" lat=\"%.6f\" lon=\"%.6f\"/>%n",
                        id(r, c), p[0], p[1]));
            }
        }
        long way = 1;
        for (int r = 0; r < SIZE; r++) {
            xml.append("  <way id=\"").append(way++).append("\">\n");
            for (int c = 0; c < SIZE; c++) {
                xml.append("    <nd ref=\"").append(id(r, c)).append("\"/>\n");
            }
            xml.append("    <tag k=\"highway\" v=\"residential\"/>\n  </way>\n");
        }
        for (int c = 0; c < SIZE; c++) {
            xml.append("  <way id=\"").append(way++).append("\">\n");
            for (int r = 0; r < SIZE; r++) {
                xml.append("    <nd ref=\"").append(id(r, c)).append("\"/>\n");
            }
            xml.append("    <tag k=\"highway\" v=\"secondary\"/>\n  </way>\n");
        }
        xml.append("</osm>\n");
        Path file = dir.resolve("mini.osm");
        Files.writeString(file, xml);
        return file;
    }

    private static long id(int row, int col) {
        return 1000L + row * SIZE + col;
    }
}
