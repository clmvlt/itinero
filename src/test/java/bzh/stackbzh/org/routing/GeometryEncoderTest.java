package bzh.stackbzh.org.routing;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GeometryEncoderTest {

    /** Vecteur de reference de la documentation Google « Encoded Polyline Algorithm Format ». */
    @Test
    void encodesTheReferenceVectorOfTheAlgorithm() {
        double[][] points = {{38.5, -120.2}, {40.7, -120.95}, {43.252, -126.453}};
        assertEquals("_p~iF~ps|U_ulLnnqC_mqNvxq`@", GeometryEncoder.encodePolyline(points));
    }

    @Test
    void emptyOrSinglePointTraces() {
        assertEquals("", GeometryEncoder.encodePolyline(new double[0][]));
        assertEquals("_p~iF~ps|U", GeometryEncoder.encodePolyline(new double[][]{{38.5, -120.2}}));
    }

    @Test
    void roundsToFiveDecimalsAndHandlesTheSignOfEachDelta() {
        // 1e-5 pres ; un delta negatif puis positif.
        assertEquals(GeometryEncoder.encodePolyline(new double[][]{{48.11730, -1.67780}, {48.11720, -1.67770}}),
                GeometryEncoder.encodePolyline(new double[][]{{48.117304, -1.677804}, {48.117196, -1.677696}}));
    }

    @Test
    void consecutiveSegmentsShareTheirJunctionPointOnce() {
        List<double[]> trace = new ArrayList<>();
        GeometryEncoder.appendSkippingJunction(trace, new double[][]{{1, 1}, {2, 2}});
        GeometryEncoder.appendSkippingJunction(trace, new double[][]{{2, 2}, {3, 3}});
        assertEquals(3, trace.size());
        assertArrayEquals(new double[]{3, 3}, trace.get(2));
    }
}
