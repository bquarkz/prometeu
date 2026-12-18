package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks;

class GlyphAtlasCacheTest {
    @TempDir Path temp;

    private byte[] png(int red) throws Exception {
        byte[] reds = {(byte) red, 12},
                greens = {27, 44},
                blues = {99, 73},
                alpha = {(byte) 128, 0};
        var palette = new IndexColorModel(8, 2, reds, greens, blues, alpha);
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_BYTE_INDEXED, palette);
        image.getRaster().setSample(1, 0, 0, 1);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    private List<GlyphBanks.Entry> sources(Path root) throws Exception {
        var entries = new ArrayList<GlyphBanks.Entry>();
        for (int i = 0; i < 64; i++) {
            var name = i + ".png";
            Files.write(root.resolve(name), png(i));
            entries.add(new GlyphBanks.Entry("glyph-" + i, i, name, null, null, name));
        }
        return entries;
    }

    private GlyphBanks.Bank bank(Path root) {
        return new GlyphBanks.Bank(
                AssetReference.forAssetId(1), "terrain", root, 8, 64, 1024, true);
    }

    @Test
    void reusesOriginalRgbaByStableIdAndDetectsExternalEditsAndCorruption() throws Exception {
        var root = Files.createDirectory(temp.resolve("bank"));
        var dir = temp.resolve("cache");
        var entries = sources(root);
        var bank = bank(root);
        var queue = new ArrayDeque<Runnable>();
        var cold = new GlyphAtlasCache(dir).load(bank, entries, queue::add, () -> {});
        assertFalse(Files.exists(dir));
        queue.remove().run();

        var reordered =
                entries.reversed().stream()
                        .map(e ->
                                new GlyphBanks.Entry(
                                        e.id(),
                                        63 - e.index(),
                                        e.path(),
                                        e.sourceId(),
                                        e.cropId(),
                                        "new label"))
                        .toList();
        var cache = new GlyphAtlasCache(dir);
        assertEquals(OptionalLong.of(64L * 8 * 8), cache.measuredPixels(bank, entries));
        var measurement = cache.measureDimensions(bank, entries).orElseThrow();
        var dimensions = measurement.sizes();
        assertEquals(64, dimensions.size());
        assertArrayEquals(new int[] {8, 8}, dimensions.get("glyph-0"));
        assertTrue(cache.dimensionsStillCurrent(bank, entries, measurement));
        var hit = cache.load(bank, reordered, queue::add, () -> {});
        assertTrue(queue.isEmpty());
        for (var entry : entries)
            assertArrayEquals(cold.get(entry.id()).argb(), hit.get(entry.id()).argb());
        assertEquals(0x000c2c49, hit.get("glyph-0").argb()[1]);

        var tile = root.resolve(entries.getFirst().path());
        var stamp = Files.getLastModifiedTime(tile);
        var changed = png(99);
        assertEquals(Files.size(tile), changed.length);
        Files.write(tile, changed);
        Files.setLastModifiedTime(tile, stamp);
        assertTrue(cache.measuredPixels(bank, entries).isEmpty());
        assertTrue(cache.measuredDimensions(bank, entries).isEmpty());
        assertFalse(cache.dimensionsStillCurrent(bank, entries, measurement));
        var fresh = cache.load(bank, entries, queue::add, () -> {});
        assertEquals(0x80631b63, fresh.get("glyph-0").argb()[0]);
        queue.remove().run();

        Path file;
        assertEquals("*\n", Files.readString(dir.resolve(".gitignore")));
        try (var files = Files.list(dir)) {
            file =
                    files.filter(path -> path.toString().endsWith(".atlas"))
                            .findFirst()
                            .orElseThrow();
        }
        var corrupt = Files.readAllBytes(file);
        corrupt[corrupt.length / 2] ^= 1;
        Files.write(file, corrupt);
        assertTrue(cache.measuredPixels(bank, entries).isEmpty());
        assertTrue(cache.measuredDimensions(bank, entries).isEmpty());
        assertFalse(cache.dimensionsStillCurrent(bank, entries, measurement));
        var recovered = cache.load(bank, entries, queue::add, () -> {});
        assertEquals(0x80631b63, recovered.get("glyph-0").argb()[0]);
        queue.remove().run();
        Files.delete(tile);
        assertFalse(cache.load(bank, entries, queue::add, () -> {}).containsKey("glyph-0"));
        assertTrue(queue.isEmpty());
    }

    @Test
    void validatesContentOnFileSystemsWithoutChangeTimes() throws Exception {
        var archive = temp.resolve("source.zip");
        try (var fs = FileSystems.newFileSystem(archive, Map.of("create", "true"))) {
            var root = Files.createDirectory(fs.getPath("/bank"));
            var cache = new GlyphAtlasCache(temp.resolve("cache"));
            var entries = sources(root);
            var queue = new ArrayDeque<Runnable>();
            cache.load(bank(root), entries, queue::add, () -> {});
            queue.remove().run();
            cache.load(bank(root), entries, queue::add, () -> {});
            assertTrue(queue.isEmpty());

            var tile = root.resolve("0.png");
            var stamp = Files.getLastModifiedTime(tile);
            Files.write(tile, png(87));
            Files.setLastModifiedTime(tile, stamp);
            var changed = cache.load(bank(root), entries, queue::add, () -> {});
            assertEquals(0x80571b63, changed.get("glyph-0").argb()[0]);
            assertEquals(1, queue.size());
        }
    }
}
