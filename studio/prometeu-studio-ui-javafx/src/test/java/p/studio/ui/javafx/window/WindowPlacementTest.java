package p.studio.ui.javafx.window;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;
import p.studio.api.preferences.WindowGeometry;

class WindowPlacementTest {
    @Test
    void preservesNegativeMonitorAndUsesItsSizeInsteadOfPrimary() {
        var screens =
                List.of(
                        new Rectangle2D(0, 30, 1280, 700),
                        new Rectangle2D(-2560, -1440, 2560, 1440));
        var result =
                WindowPlacement.fit(
                        new WindowGeometry(-2400, -1300, 2000, 1100, true),
                        screens,
                        680,
                        480,
                        1200,
                        850);
        assertEquals(2000, result.width());
        assertEquals(-2400, result.x());
        assertTrue(result.maximized());
    }

    @Test
    void removedMonitorAndTinyScreenKeepWholeWindowReachable() {
        var result =
                WindowPlacement.fit(
                        new WindowGeometry(-2400, -1300, 2000, 1100, false),
                        List.of(new Rectangle2D(0, 20, 640, 400)),
                        680,
                        480,
                        1200,
                        850);
        assertEquals(new WindowGeometry(0, 20, 640, 400, false), result);
    }

    @Test
    void invalidDimensionsAndCoordinatesUseSafeDefaults() {
        var result =
                WindowPlacement.fit(
                        new WindowGeometry(
                                Double.NaN, Double.POSITIVE_INFINITY, -2, Double.NaN, false),
                        List.of(new Rectangle2D(0, 30, 1920, 1000)),
                        680,
                        480,
                        1200,
                        850);
        assertTrue(Double.isFinite(result.x()));
        assertTrue(result.y() >= 30);
        assertEquals(1200, result.width());
    }
}
