package bzh.stackbzh.org.routing;

import bzh.stackbzh.org.common.InvalidRequestException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MatrixServiceTest {

    private final RoutingEngine engine = mock(RoutingEngine.class);
    private final MatrixService service = new MatrixService(engine, 3, 1);

    @AfterEach
    void shutdown() {
        service.shutdown();
    }

    @Test
    void tooManyPointsIsABadRequestBeforeAnyRouting() {
        List<double[]> points = List.of(new double[]{48, -1}, new double[]{48, -2}, new double[]{48, -3},
                new double[]{48, -4});
        InvalidRequestException e = assertThrows(InvalidRequestException.class, () -> service.matrix(points));
        assertEquals("Trop de points pour une matrice de temps : 4 (maximum 3, app.routing.max-matrix-points).",
                e.getMessage());
        verify(engine, never()).matrix(anyList(), any());
    }

    @Test
    void distancesAreRoundedToTheDecimetre() {
        when(engine.matrix(anyList(), any())).thenReturn(new MatrixService.Matrix(
                new long[][]{{0, 10}, {11, 0}}, new double[][]{{0, 1234.5678}, {1234.04, 0}}));

        MatrixService.Matrix m = service.matrix(List.of(new double[]{48, -1}, new double[]{48, -2}));

        assertEquals(1234.6, m.distances()[0][1]);
        assertEquals(1234.0, m.distances()[1][0]);
        assertEquals(11, m.durations()[1][0]);
    }
}
