package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.ImageLibrary.Bitmap;

class IndexedBitmapTransferTest {
    @Test
    void preservesRepeatedAndReservedIndicesAndAppliesUniqueOpaqueEdit() {
        var palette = List.of("00000000", "FF0000FF", "FF0000FF", "00FF00FF", "00000000");
        var bitmap = new Bitmap(1, 4, 1, palette, List.of(List.of(4, 1, 2, 0)));
        var unchanged =
                IndexedBitmapTransfer.reconcile(
                        0,
                        bitmap,
                        List.of(List.of("00000000", "FF0000FF", "FF0000FF", "00000000")));
        assertEquals(bitmap, unchanged);
        var edited =
                IndexedBitmapTransfer.reconcile(
                        0,
                        bitmap,
                        List.of(List.of("00000000", "FF0000FF", "00FF00FF", "00000000")));
        assertEquals(List.of(4, 1, 3, 0), edited.rows().getFirst());
        assertEquals(palette, edited.rgba8888());
    }

    @Test
    void rejectsAmbiguousOrUnrepresentableColorWithFrameAndCoordinate() {
        var bitmap =
                new Bitmap(
                        1, 1, 1, List.of("00000000", "FF0000FF", "FF0000FF"), List.of(List.of(0)));
        for (var color : List.of("FF0000FF", "7F000080")) {
            var error =
                    assertThrows(
                            IllegalArgumentException.class,
                            () ->
                                    IndexedBitmapTransfer.reconcile(
                                            2, bitmap, List.of(List.of(color))));
            assertTrue(error.getMessage().contains("Frame 2"));
            assertTrue(error.getMessage().contains("(0, 0)"));
        }
    }
}
