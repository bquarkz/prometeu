package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import javafx.geometry.BoundingBox;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;

class CodeSignaturePopupPlacementTest {
    private static final Rectangle2D SCREEN = new Rectangle2D(0, 0, 800, 600);

    @Test
    void prefersAboveThenBelowWhenCompletionIsHidden() {
        assertEquals(
                new Rectangle2D(100, 38, 200, 60),
                CodeSignaturePopupPlacement.fit(
                                new BoundingBox(100, 100, 1, 15), SCREEN, null, 200, 60)
                        .orElseThrow());
        assertEquals(
                new Rectangle2D(100, 27, 200, 60),
                CodeSignaturePopupPlacement.fit(
                                new BoundingBox(100, 10, 1, 15), SCREEN, null, 200, 60)
                        .orElseThrow());
    }

    @Test
    void usesTheActualCompletionBoundsWhenPlacingBelowOnAnotherMonitor() {
        var screen = new Rectangle2D(-800, -100, 800, 600);
        var completion = new Rectangle2D(-200, -73, 200, 115);
        var placed =
                CodeSignaturePopupPlacement.fit(
                                new BoundingBox(-100, -90, 1, 15), screen, completion, 250, 90)
                        .orElseThrow();
        assertEquals(new Rectangle2D(-250, 42, 250, 90), placed);
        assertFalse(placed.intersects(completion));
    }

    @Test
    void usesASideWhenNeitherVerticalZoneFitsAtFullSize() {
        var completion = new Rectangle2D(0, 27, 400, 560);
        var placed =
                CodeSignaturePopupPlacement.fit(
                                new BoundingBox(100, 10, 1, 15), SCREEN, completion, 200, 580)
                        .orElseThrow();
        assertEquals(new Rectangle2D(400, 20, 200, 580), placed);
        assertFalse(placed.intersects(completion));
    }

    @Test
    void reducesThePopupToTheLargestAvailableArea() {
        var completion = new Rectangle2D(0, 26, 800, 500);
        var placed =
                CodeSignaturePopupPlacement.fit(
                                new BoundingBox(100, 2, 1, 15), SCREEN, completion, 900, 400)
                        .orElseThrow();
        assertEquals(new Rectangle2D(0, 526, 800, 74), placed);
        assertFalse(placed.intersects(completion));
    }

    @Test
    void returnsEmptyWhenCompletionCoversTheScreen() {
        assertTrue(
                CodeSignaturePopupPlacement.fit(
                                new BoundingBox(100, 10, 1, 15), SCREEN, SCREEN, 200, 60)
                        .isEmpty());
    }
}
