package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageLibrary.Bitmap;

class ImageCompositionRendererTest {
    private final List<String> palette =
            List.of("00000000", "FF0000FF", "FF0000FF", "00FF00FF", "00000000");

    private Bitmap bitmap(int width, List<List<Integer>> rows) {
        return new Bitmap(1, width, rows.size(), palette, rows);
    }

    private ImageComposition.Layer layer(Bitmap image, int x, int y) {
        return new ImageComposition.Layer(null, null, x, y, image);
    }

    @Test
    void movingOneOverlayChangesOnlyThatFrameAndPreservesDuplicateIndices() {
        var base = bitmap(3, List.of(List.of(1, 2, 1)));
        var glow = bitmap(1, List.of(List.of(3)));
        var frames =
                List.of(
                        new ImageComposition.Frame(500, List.of(layer(base, 0, 0))),
                        new ImageComposition.Frame(
                                150, List.of(layer(base, 0, 0), layer(glow, 1, 0))),
                        new ImageComposition.Frame(300, List.of(layer(base, 0, 0))));
        var original = new ImageComposition(3, 1, palette, 4, frames);
        var changed =
                new ImageComposition(
                        3,
                        1,
                        palette,
                        4,
                        List.of(
                                frames.get(0),
                                new ImageComposition.Frame(
                                        150, List.of(layer(base, 0, 0), layer(glow, 0, 0))),
                                frames.get(2)));
        var before = ImageCompositionRenderer.render(original);
        var after = ImageCompositionRenderer.render(changed);
        assertEquals(List.of(1, 2, 1), before.get(0).rows().getFirst());
        assertEquals(List.of(1, 3, 1), before.get(1).rows().getFirst());
        assertEquals(List.of(3, 2, 1), after.get(1).rows().getFirst());
        assertEquals(before.get(0), after.get(0));
        assertEquals(before.get(2), after.get(2));
        assertEquals(List.of(1, 2, 1), base.rows().getFirst());
    }

    @Test
    void transparentPixelsDoNotEraseAndOffscreenLayersAreClipped() {
        var image = bitmap(3, List.of(List.of(2, 0, 3)));
        var composition =
                new ImageComposition(
                        2,
                        1,
                        palette,
                        4,
                        List.of(new ImageComposition.Frame(100, List.of(layer(image, -1, 0)))));
        assertEquals(
                List.of(0, 3),
                ImageCompositionRenderer.render(composition).getFirst().rows().getFirst());
    }

    @Test
    void preservesTransparentIndicesOfTheFirstLayerAndDoesNotEraseWithLaterLayers() {
        var base = bitmap(3, List.of(List.of(0, 4, 2)));
        var overlay = bitmap(2, List.of(List.of(4, 0)));
        var composition =
                new ImageComposition(
                        3,
                        1,
                        palette,
                        0,
                        List.of(
                                new ImageComposition.Frame(
                                        100, List.of(layer(base, 0, 0), layer(overlay, 0, 0)))));
        assertEquals(
                List.of(0, 4, 2),
                ImageCompositionRenderer.render(composition).getFirst().rows().getFirst());
    }

    @Test
    void fullyOpaquePalettesCanUseAnOpaqueBackground() {
        var opaque = List.of("FFFFFFFF", "FF0000FF");
        var pixel = new Bitmap(1, 1, 1, opaque, List.of(List.of(1)));
        var composition =
                new ImageComposition(
                        2,
                        1,
                        opaque,
                        0,
                        List.of(new ImageComposition.Frame(100, List.of(layer(pixel, 1, 0)))));
        assertEquals(
                List.of(0, 1),
                ImageCompositionRenderer.render(composition).getFirst().rows().getFirst());
    }

    @Test
    void rejectsPartialAlphaWithFrameAndPixelCoordinates() {
        var colors = List.of("00000000", "00FF0080");
        var bitmap = new Bitmap(1, 2, 1, colors, List.of(List.of(0, 1)));
        var frame = new ImageComposition.Frame(100, List.of(layer(bitmap, 0, 0)));
        var error =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                ImageCompositionRenderer.render(
                                        new ImageComposition(2, 1, colors, 0, List.of(frame))));
        assertTrue(error.getMessage().contains("Frame 0"));
        assertTrue(error.getMessage().contains("(1, 0)"));
    }
}
