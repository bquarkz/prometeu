package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageComposition.Frame;
import p.studio.api.assets.ImageComposition.Layer;
import p.studio.api.assets.ImageLibrary.*;

class FileImageLibraryTest {
    @TempDir Path temp;

    FileImageLibrary library(Path root) {
        return new FileImageLibrary(root, path -> () -> {});
    }

    Path png(String name, int w, int h) throws Exception {
        var p = temp.resolve(name);
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) image.setRGB(x, y, 0xff207040 + x);
        ImageIO.write(image, "png", p.toFile());
        return p;
    }

    @Test
    void previewCancelConfirmReopenMissingOriginAndRelocate() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var original = png("forest.png", 32, 32);
        var crop = new Crop(UUID.randomUUID().toString(), 3, 4, 8, 8);
        var recipe = new Recipe("png", 1, "free", 16, 16);
        var draft = lib.preview(original, null, recipe, List.of(crop));
        assertTrue(lib.list().isEmpty());
        assertFalse(Files.exists(root.resolve("assets")));
        var saved = lib.confirm(draft);
        var record = root.resolve("assets/.library/" + saved.id() + ".json");
        var bytes = Files.readAllBytes(record);
        assertEquals(32, saved.bitmap().rgba8888().size());
        assertEquals(0xff207043, saved.bitmap().argb(3, 4));
        var image = ImageIO.read(original.toFile());
        image.setRGB(3, 4, 0xffee1100);
        ImageIO.write(image, "png", original.toFile());
        assertEquals(saved, library(root).list().getFirst());
        assertArrayEquals(bytes, Files.readAllBytes(record));
        var updated = lib.reimport(saved.id());
        assertEquals(crop, updated.crops().getFirst());
        assertEquals(0xffee1100, updated.bitmap().argb(3, 4));
        bytes = Files.readAllBytes(record);
        lib.reimport(saved.id());
        assertArrayEquals(bytes, Files.readAllBytes(record));
        Files.delete(original);
        Files.delete(root.resolve("assets/.library/local/" + saved.id() + ".origin"));
        assertEquals(updated, library(root).list().getFirst());
        assertThrows(RuntimeException.class, () -> lib.reimport(saved.id()));
        var other = png("new.png", 32, 32);
        lib.relocate(saved.id(), other);
        assertEquals(saved.id(), lib.list().getFirst().id());
        assertEquals(updated.bitmap(), lib.list().getFirst().bitmap());
        assertFalse(Files.readString(record).contains(temp.toString()));
    }

    @Test
    void migratesLegacyWithFourCropsAndKeepsOriginalBytes() throws Exception {
        var root = temp.resolve("game");
        Files.createDirectories(root.resolve("assets/.library"));
        var png = png("old.png", 32, 32);
        Files.copy(png, root.resolve("assets/old.png"));
        var id = UUID.randomUUID().toString();
        var crops = new ArrayList<Crop>();
        for (int y = 0; y < 2; y++)
            for (int x = 0; x < 2; x++) crops.add(new Crop(UUID.randomUUID().toString(), x, y));
        new ObjectMapper()
                .writeValue(
                        root.resolve("assets/.library/" + id + ".json").toFile(),
                        new Source(id, "old.png", 32, 32, 16, crops));
        var migrated = library(root).get(id);
        assertEquals(crops, migrated.crops());
        assertEquals(id, migrated.id());
        assertArrayEquals(
                Files.readAllBytes(png), Files.readAllBytes(root.resolve("assets/old.png")));
        assertEquals(migrated, library(root).list().getFirst());
    }

    @Test
    void listsOnlyIdentityAndPathAndLoadsPayloadOnDemand() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var source = lib.importPng(png("art.png", 16, 16), 16);
        var record = root.resolve("assets/.library/" + source.id() + ".json");
        var json = new ObjectMapper();
        var reordered = json.createObjectNode();
        reordered.put("path", source.path());
        reordered.set("crops", json.readTree("[{\"id\":\"nested\"}]"));
        reordered.put("id", source.id());
        reordered.put("bitmap", "invalid");
        json.writeValue(record.toFile(), reordered);
        assertEquals(List.of(source.entry()), lib.entries());
        assertThrows(UncheckedIOException.class, () -> lib.get(source.id()));
        reordered.put("path", "../outside.png");
        json.writeValue(record.toFile(), reordered);
        assertThrows(IllegalArgumentException.class, lib::entries);
    }

    @Test
    void indexesCropsByIdIndependentlyOfPixelDataAndFieldOrder() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var imported = lib.importPng(png("art.png", 32, 16), 16);
        var source =
                lib.saveCrops(
                        imported.id(),
                        List.of(
                                new Crop(UUID.randomUUID().toString(), 0, 0),
                                new Crop(UUID.randomUUID().toString(), 1, 0)));
        var record = root.resolve("assets/.library/" + source.id() + ".json");
        var json = new ObjectMapper();
        var reordered = json.createObjectNode();
        reordered.putObject("bitmap").put("id", "nested").put("path", "ignored");
        reordered.set("crops", json.valueToTree(source.crops()));
        reordered.put("path", source.path()).put("id", source.id());
        json.writeValue(record.toFile(), reordered);

        var index = lib.cropIndex(source.id());
        assertEquals(source.entry(), index.source());
        assertEquals(2, index.cropsById().size());
        for (var crop : source.crops()) assertEquals(crop, index.cropsById().get(crop.id()));
        reordered.putArray("crops");
        json.writeValue(record.toFile(), reordered);
        assertTrue(lib.cropIndex(source.id()).cropsById().isEmpty());
    }

    @Test
    void readsOnlyTheRequestedImage() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var image = lib.importPng(png("solo.png", 16, 16), 16);
        var directory = root.resolve("assets/.library");
        var other = UUID.randomUUID().toString();
        Files.writeString(directory.resolve(other + ".json"), "{");
        assertEquals(image, lib.get(image.id()));
        assertThrows(UncheckedIOException.class, lib::list);
        assertThrows(NoSuchElementException.class, () -> lib.get(UUID.randomUUID().toString()));
        assertThrows(IllegalArgumentException.class, () -> lib.get("../" + image.id()));
        Files.copy(
                directory.resolve(image.id() + ".json"),
                directory.resolve(other + ".json"),
                StandardCopyOption.REPLACE_EXISTING);
        assertThrows(IllegalArgumentException.class, () -> lib.get(other));
    }

    @Test
    void retainsMoreThanByteSizedPaletteAndRejectsBadPixelRows() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var file = png("many.png", 300, 1);
        var draft = lib.preview(file, null, new Recipe("png", 1, "free", 1, 1), List.of());
        assertEquals(300, draft.bitmap().rgba8888().size());
        var saved = lib.confirm(draft);
        assertEquals(0xff207040 + 299, library(root).list().getFirst().bitmap().argb(299, 0));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        lib.confirm(
                                new Source(
                                        saved.id(),
                                        saved.path(),
                                        300,
                                        1,
                                        1,
                                        List.of(),
                                        saved.recipe(),
                                        new Bitmap(
                                                1,
                                                300,
                                                1,
                                                List.of("FFFFFFFF"),
                                                List.of(List.of(2))))));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        lib.saveCrops(
                                saved.id(),
                                List.of(
                                        new Crop(
                                                UUID.randomUUID().toString(),
                                                Integer.MAX_VALUE,
                                                0))));
    }

    @Test
    void retainsUnusedAndDuplicatePaletteEntries() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var draft =
                lib.preview(
                        png("one.png", 1, 1), null, new Recipe("png", 1, "free", 1, 1), List.of());
        var bitmap =
                new Bitmap(
                        1,
                        1,
                        1,
                        List.of("00000000", "112233FF", "112233FF", "00000000"),
                        List.of(List.of(2)));
        var source =
                new Source(draft.id(), draft.path(), 1, 1, 1, List.of(), draft.recipe(), bitmap);
        lib.confirm(source);
        assertEquals(bitmap, library(root).get(source.id()).bitmap());
    }

    @Test
    void generatedImageReopensWithoutAnOriginAndRetainsIdentityAndCrops() throws Exception {
        var root = temp.resolve("game");
        var lib = library(root);
        var id = UUID.randomUUID().toString();
        var bitmap =
                new Bitmap(
                        1,
                        8,
                        8,
                        List.of("00000000", "FFFFFFFF", "FFFFFFFF"),
                        IntStream.range(0, 8).mapToObj(y -> Collections.nCopies(8, 2)).toList());
        var provenance = new Provenance("Pixelbolt", "0.23.0", null, null, "recipe");
        var generated = new Source(id, null, 8, 8, 8, List.of(), null, bitmap, "Glow", provenance);
        lib.confirm(generated);
        var reopened = library(root);
        assertEquals(generated, reopened.get(id));
        assertEquals("Glow", reopened.entries().getFirst().label());
        assertTrue(reopened.readableOrigin(generated).isEmpty());
        assertThrows(IllegalStateException.class, () -> reopened.reimport(id));
        var crop = new Crop(UUID.randomUUID().toString(), 0, 0, 8, 8);
        var withCrop = reopened.saveCrops(id, List.of(crop));
        assertEquals(provenance, withCrop.provenance());
        assertEquals(bitmap, library(root).get(id).bitmap());
        assertEquals(crop, library(root).cropIndex(id).cropsById().get(crop.id()));
    }

    @Test
    void persistsEditableSequenceAndMaterializedFrames() {
        var root = temp.resolve("game");
        var lib = library(root);
        var id = UUID.randomUUID().toString();
        var colors = List.of("00000000", "FFFFFFFF");
        var layer =
                new Bitmap(
                        1,
                        8,
                        8,
                        colors,
                        IntStream.range(0, 8).mapToObj(y -> Collections.nCopies(8, 1)).toList());
        var composition =
                new ImageComposition(
                        8,
                        8,
                        colors,
                        0,
                        List.of(
                                new Frame(500, List.of(new Layer(null, null, 0, 0, layer))),
                                new Frame(150, List.of(new Layer(null, null, -1, 0, layer)))));
        var frames = ImageCompositionRenderer.render(composition);
        var source =
                new Source(
                        id,
                        null,
                        8,
                        8,
                        8,
                        List.of(),
                        null,
                        frames.getFirst(),
                        "Walk",
                        new Provenance("Pixelbolt", "0.23.0", null, null, null),
                        new Sequence(composition, frames));
        lib.confirm(source);
        assertEquals(source, library(root).get(id));
        var crop = new Crop(UUID.randomUUID().toString(), 0, 0, 8, 8);
        lib.saveCrops(id, List.of(crop));
        assertEquals(source.sequence(), library(root).get(id).sequence());
        var invalid =
                new Source(
                        UUID.randomUUID().toString(),
                        null,
                        8,
                        8,
                        8,
                        List.of(),
                        null,
                        frames.getFirst(),
                        "Invalid",
                        source.provenance(),
                        new Sequence(composition, List.of(frames.getFirst())));
        assertThrows(IllegalArgumentException.class, () -> lib.confirm(invalid));
    }

    @Test
    void confirmsOnlyBankSizedDisjointSquares() throws Exception {
        var lib = library(temp.resolve("game"));
        var original = png("shapes.png", 32, 32);
        var recipe = new Recipe("png", 1, "free", 16, 16);
        var first = new Crop(UUID.randomUUID().toString(), 1, 1, 16, 16);
        for (var invalid :
                List.of(
                        new Crop(UUID.randomUUID().toString(), 16, 16, 8, 8),
                        new Crop(UUID.randomUUID().toString(), 20, 1, 8, 9),
                        new Crop(UUID.randomUUID().toString(), 22, 1, 7, 7))) {
            var draft = lib.preview(original, null, recipe, List.of(first, invalid));
            assertThrows(IllegalArgumentException.class, () -> lib.confirm(draft));
        }
        var adjacent = new Crop(UUID.randomUUID().toString(), 17, 1, 8, 8);
        assertEquals(
                List.of(first, adjacent),
                lib.confirm(lib.preview(original, null, recipe, List.of(first, adjacent))).crops());
    }

    @Test
    void relativeOriginAndValidation() throws Exception {
        var root = temp.resolve("game");
        Files.createDirectories(root.resolve("art"));
        var file = root.resolve("art/forest.png");
        Files.copy(png("x.png", 32, 32), file);
        var lib = library(root);
        var s = lib.importPng(file, 16);
        assertEquals("art/forest.png", s.path());
        assertEquals(file.toRealPath(), lib.origin(s.id()));
        assertThrows(IllegalArgumentException.class, () -> lib.importPng(file, 16));
        assertThrows(
                IllegalArgumentException.class,
                () -> lib.preview(file, null, new Recipe("png", 1, "grid", 7, 7), List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        lib.saveCrops(
                                s.id(),
                                List.of(new Crop(UUID.randomUUID().toString(), 32, 0, 1, 1))));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        lib.confirm(
                                new Source(
                                        s.id(),
                                        s.path(),
                                        32,
                                        32,
                                        16,
                                        List.of(),
                                        s.recipe(),
                                        new Bitmap(9, 32, 32, List.of("BAD"), List.of()))));
        var denied =
                new FileImageLibrary(
                        root,
                        path -> {
                            throw new IllegalStateException("Denied");
                        });
        assertThrows(IllegalStateException.class, denied::list);
        assertThrows(
                IllegalStateException.class,
                () -> denied.preview(file, null, s.recipe(), List.of()));
    }
}
