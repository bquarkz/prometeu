package p.studio.app;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

/** Replays small native captures from WRK-0001/ART-0003 without starting JavaFX or native input. */
class StudioEditorBenchmarkProbeTest {
    @Test void sharedCaptureMapsLogicalRoisToRetinaPixels() {
        var raster = new StudioEditorBenchmark.Raster(4, 4, new int[]{0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15});
        var roi = raster.logicalRegion(1,1,1,1,2,2);
        assertEquals(2, roi.width());
        assertEquals(2, roi.height());
        assertArrayEquals(new int[]{10,11,14,15}, roi.pixels());
    }

    @Test void sharedCaptureRegionsKeepRowsAndRejectOutsidePixels() {
        var raster = new StudioEditorBenchmark.Raster(4, 3, new int[]{0,1,2,3,4,5,6,7,8,9,10,11});
        assertArrayEquals(new int[]{5,6,9,10}, raster.region(1,1,2,2).pixels());
        assertThrows(IllegalArgumentException.class, () -> raster.region(3,1,2,1));
        assertThrows(IllegalArgumentException.class, () -> raster.region(-1,0,1,1));
    }

    @Test
    void omittedInputChangesRasterPhaseWithoutHidingTheAcceptedGlyph() throws Exception {
        var references = new StudioEditorBenchmark.Reference[6];
        for (int i = 0; i < references.length; i++) {
            references[i] = new StudioEditorBenchmark.Reference(image("ideal-after-" + i), image("ideal-before-" + i));
        }
        var visible = image("real-after-omitted");
        var absent = image("real-before-omitted");
        assertFalse(references[3].matches(visible), "The recorded ideal-prefix false negative must remain reproducible");
        var bank = StudioEditorBenchmark.Reference.editBank(references);
        assertTrue(bank.matches(visible), "The bank must recognize the native glyph after a known omission");
        assertFalse(bank.matches(absent), "Accepting a raster phase must not admit the before frame");
        for (int i = 0; i < references.length; i++) {
            assertTrue(bank.matches(image("ideal-after-" + i)));
            assertFalse(bank.matches(image("ideal-before-" + i)));
        }
        assertFalse(bank.matches(new StudioEditorBenchmark.Raster(1, 1, new int[]{0})), "Wrong ROI dimensions cannot match");
    }

    private static StudioEditorBenchmark.Raster image(String name) throws Exception {
        try (var stream = StudioEditorBenchmarkProbeTest.class.getResourceAsStream("/studio-benchmark-probe/" + name + ".png")) {
            assertNotNull(stream);
            BufferedImage image = ImageIO.read(stream);
            int width = image.getWidth(), height = image.getHeight();
            return new StudioEditorBenchmark.Raster(width, height, image.getRGB(0, 0, width, height, null, 0, width));
        }
    }
}
