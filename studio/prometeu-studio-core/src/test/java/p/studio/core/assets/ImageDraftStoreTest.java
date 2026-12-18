package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageLibrary;

class ImageDraftStoreTest {
    @TempDir Path temp;

    @Test
    void revisionsDiscardAndSourceChangesPreventStaleConfirmation() {
        var library = new FileImageLibrary(temp, ignored -> () -> {});
        var palette = List.of("00000000", "FFFFFFFF");
        var bitmap = new ImageLibrary.Bitmap(1, 1, 1, palette, List.of(List.of(1)));
        var provenance = new ImageLibrary.Provenance("Pixelbolt", "0.23.0", null, null, null);
        var original =
                new ImageLibrary.Source(
                        UUID.randomUUID().toString(),
                        null,
                        1,
                        1,
                        1,
                        List.of(),
                        null,
                        bitmap,
                        "Base",
                        provenance);
        library.confirm(original);
        var layer =
                new ImageComposition.Layer(
                        original.id(), ImageDraftStore.bitmapRevision(bitmap), 0, 0, bitmap);
        var composition =
                new ImageComposition(
                        1, 1, palette, 0, List.of(new ImageComposition.Frame(100, List.of(layer))));
        var store = new ImageDraftStore(library);
        var draft = store.create("Walk", provenance, composition);
        var next = store.update(draft.id(), draft.revision(), composition);
        assertThrows(
                IllegalStateException.class, () -> store.confirm(draft.id(), draft.revision()));
        assertEquals(next, store.get(draft.id()));
        var changed = new ImageLibrary.Bitmap(1, 1, 1, palette, List.of(List.of(0)));
        library.confirm(
                new ImageLibrary.Source(
                        original.id(),
                        null,
                        1,
                        1,
                        1,
                        List.of(),
                        null,
                        changed,
                        "Base",
                        provenance));
        assertThrows(IllegalStateException.class, () -> store.confirm(next.id(), next.revision()));
        store.discard(next.id(), next.revision());
        assertThrows(NoSuchElementException.class, () -> store.get(next.id()));
    }

    @Test
    void confirmationPersistsTheReviewedFramesAndRemovesTheDraft() {
        var library = new FileImageLibrary(temp, ignored -> () -> {});
        var palette = List.of("00000000", "FFFFFFFF");
        var bitmap = new ImageLibrary.Bitmap(1, 1, 1, palette, List.of(List.of(1)));
        var composition =
                new ImageComposition(
                        1,
                        1,
                        palette,
                        0,
                        List.of(
                                new ImageComposition.Frame(
                                        150,
                                        List.of(
                                                new ImageComposition.Layer(
                                                        null, null, 0, 0, bitmap)))));
        var store = new ImageDraftStore(library);
        var draft =
                store.create(
                        "Glow",
                        new ImageLibrary.Provenance("Pixelbolt", "0.23.0", null, null, null),
                        composition);
        var result = store.confirm(draft.id(), draft.revision());
        assertEquals(draft.id(), result.id());
        assertEquals(draft.frames(), result.sequence().frames());
        assertEquals(result, new FileImageLibrary(temp, ignored -> () -> {}).get(result.id()));
        assertThrows(NoSuchElementException.class, () -> store.get(draft.id()));
    }
}
