package p.studio.ui.javafx.play;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ViewportTransformTest {
    @Test
    void fitExpandsOrShrinksUniformlyAndWaitsForFrameDimensions() {
        assertEquals(1.5, ViewportTransform.fit(640, 360, 1100, 540));
        assertEquals(.5, ViewportTransform.fit(640, 360, 320, 500));
        assertEquals(0, ViewportTransform.fit(0, 0, 1000, 600));
    }

    @Test
    void fractionalInputRejectsMarginsAndRightEdgeRatherThanClamping() {
        assertEquals(320, ViewportTransform.coordinate(480, 960, 640));
        assertEquals(639, ViewportTransform.coordinate(959.9, 960, 640));
        assertEquals(-1, ViewportTransform.coordinate(-.01, 960, 640));
        assertEquals(-1, ViewportTransform.coordinate(960, 960, 640));
        assertEquals(-1, ViewportTransform.coordinate(Double.NaN, 960, 640));
    }
}
