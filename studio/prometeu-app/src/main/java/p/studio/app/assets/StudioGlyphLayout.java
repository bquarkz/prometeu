package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import p.studio.api.assets.GlyphBanks;

/**
 * Studio slots are presentation metadata keyed by artifact identity, not cartridge glyph indices.
 */
final class StudioGlyphLayout {
    static final String FILE = "glyph-atlas.studio.json";

    static boolean needsMigration(ObjectMapper json, Path bank) throws Exception {
        var path = bank.resolve(FILE);
        if (Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Linked atlas metadata is not supported");
        return !Files.exists(path)
                || !Set.of(2, 3).contains(json.readTree(path.toFile()).path("version").asInt());
    }

    static LinkedHashMap<String, Integer> read(
            ObjectMapper json, Path bank, List<GlyphBanks.Entry> entries, int capacity)
            throws Exception {
        var path = bank.resolve(FILE);
        if (Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Linked atlas metadata is not supported");
        if (Files.exists(path) && json.readTree(path.toFile()).path("version").asInt() == 3) {
            var pixels = readPixels(json, bank, entries, capacity);
            var manifest = json.readTree(bank.resolve("asset.json").toFile());
            int unit =
                    Integer.parseInt(
                            manifest.path("output")
                                    .path("metadata")
                                    .path("tile_size")
                                    .asText("16x16")
                                    .split("x")[0]);
            var slots = new LinkedHashMap<String, Integer>();
            var used = new HashSet<Integer>();
            for (var entry : pixels.entrySet()) {
                var point = entry.getValue();
                int x = point.x() / unit, y = point.y() / unit;
                if (x >= GlyphBanks.ATLAS_COLUMNS
                        || y >= GlyphBanks.ATLAS_ROWS
                        || !used.add(y * GlyphBanks.ATLAS_COLUMNS + x))
                    throw new IllegalStateException(
                            "Pixel layout cannot be represented by legacy slots");
                slots.put(entry.getKey(), y * GlyphBanks.ATLAS_COLUMNS + x);
            }
            return slots;
        }
        var known = new HashSet<String>();
        for (var entry : entries)
            if (entry.id() == null || entry.id().isBlank() || !known.add(entry.id()))
                throw new IllegalArgumentException("Atlas requires unique artifact identities");
        var result = new LinkedHashMap<String, Integer>();
        var occupied = new HashSet<Integer>();
        int version = 1;
        if (Files.exists(path)) {
            var document = json.readTree(path.toFile());
            version = document.path("version").asInt();
            if ((version != 1 && version != 2)
                    || !document.path("slots").isObject()
                    || (version == 2
                            && document.path("columns").asInt() != GlyphBanks.ATLAS_COLUMNS))
                throw new IllegalArgumentException("Invalid Studio atlas metadata");
            var fields = document.path("slots").fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (!known.contains(field.getKey())) continue;
                if (!field.getValue().isIntegralNumber() || !field.getValue().canConvertToInt())
                    throw new IllegalArgumentException("Invalid atlas slot");
                int slot = field.getValue().intValue();
                if (slot < 0
                        || slot >= (version == 1 ? capacity : GlyphBanks.ATLAS_SLOTS)
                        || !occupied.add(slot))
                    throw new IllegalArgumentException("Duplicate or out-of-range atlas slot");
                result.put(field.getKey(), slot);
            }
        }
        for (var entry : entries)
            if (!result.containsKey(entry.id())) {
                int limit = version == 1 ? capacity : GlyphBanks.ATLAS_SLOTS;
                int slot = entry.index();
                if (slot < 0 || slot >= limit || occupied.contains(slot)) {
                    slot = 0;
                    while (slot < limit && occupied.contains(slot)) slot++;
                }
                if (slot >= limit) throw new IllegalArgumentException("Atlas has no free slots");
                occupied.add(slot);
                result.put(entry.id(), slot);
            }
        if (version == 1) {
            var manifest = json.readTree(bank.resolve("asset.json").toFile());
            String size =
                    manifest.path("output").path("metadata").path("tile_size").asText("16x16");
            int tileSize = Integer.parseInt(size.split("x")[0]);
            int columns = Math.max(2, 256 / Math.max(1, tileSize));
            int required =
                    result.values().stream().mapToInt(Integer::intValue).max().orElse(-1) + 2;
            while (columns * columns < required && columns < 64)
                columns = Math.min(64, columns * 2);
            final int legacyColumns = columns;
            result.replaceAll((id, slot) ->
                    (slot / legacyColumns) * GlyphBanks.ATLAS_COLUMNS + slot % legacyColumns);
        }
        return result;
    }

    static Map<String, Object> document(Map<String, Integer> slots) {
        return Map.of("version", 2, "columns", GlyphBanks.ATLAS_COLUMNS, "slots", slots);
    }

    record Rect(int x, int y, int width, int height) {
        boolean overlaps(Rect other) {
            return (long) x < (long) other.x + other.width
                    && (long) other.x < (long) x + width
                    && (long) y < (long) other.y + other.height
                    && (long) other.y < (long) y + height;
        }
    }

    static Map<String, int[]> dimensions(Path bank, List<GlyphBanks.Entry> entries)
            throws Exception {
        var result = new LinkedHashMap<String, int[]>();
        for (var entry : entries) {
            if (entry.id() == null || entry.id().isBlank() || result.containsKey(entry.id()))
                throw new IllegalArgumentException("Atlas requires unique artifact identities");
            var file = AssetWorkspaceFiles.path(bank, entry.path());
            var image = ImageIO.read(file.toFile());
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0)
                throw new IllegalArgumentException("Invalid glyph image");
            result.put(entry.id(), new int[] {image.getWidth(), image.getHeight()});
        }
        return result;
    }

    static void validate(Map<String, GlyphBanks.Point> positions, Map<String, int[]> sizes) {
        if (!positions.keySet().equals(sizes.keySet()))
            throw new IllegalArgumentException("Atlas positions must cover all artifacts");
        var rects = new ArrayList<Rect>();
        for (var entry : positions.entrySet()) {
            var point = entry.getValue();
            var size = sizes.get(entry.getKey());
            if (point == null
                    || point.x() < 0
                    || point.y() < 0
                    || (long) point.x() + size[0] > Integer.MAX_VALUE
                    || (long) point.y() + size[1] > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid atlas position");
            var rect = new Rect(point.x(), point.y(), size[0], size[1]);
            for (var other : rects)
                if (rect.overlaps(other))
                    throw new IllegalArgumentException("Atlas images overlap");
            rects.add(rect);
        }
    }

    static LinkedHashMap<String, GlyphBanks.Point> readPixels(
            ObjectMapper json, Path bank, List<GlyphBanks.Entry> entries, int capacity)
            throws Exception {
        return readPixels(json, bank, entries, capacity, dimensions(bank, entries));
    }

    static LinkedHashMap<String, GlyphBanks.Point> readPixels(
            ObjectMapper json,
            Path bank,
            List<GlyphBanks.Entry> entries,
            int capacity,
            Map<String, int[]> sizes)
            throws Exception {
        if (sizes.size() != entries.size()
                || entries.stream()
                        .anyMatch(e ->
                                e.id() == null || e.id().isBlank() || !sizes.containsKey(e.id())))
            throw new IllegalArgumentException("Atlas requires unique artifact identities");
        var path = bank.resolve(FILE);
        if (Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Linked atlas metadata is not supported");
        var result = new LinkedHashMap<String, GlyphBanks.Point>();
        var occupied = new ArrayList<Rect>();
        boolean current =
                Files.exists(path) && json.readTree(path.toFile()).path("version").asInt() == 3;
        Map<String, Integer> legacy = current ? Map.of() : read(json, bank, entries, capacity);
        var manifest = json.readTree(bank.resolve("asset.json").toFile());
        int unit =
                Integer.parseInt(
                        manifest.path("output")
                                .path("metadata")
                                .path("tile_size")
                                .asText("16x16")
                                .split("x")[0]);
        var stored = current ? json.readTree(path.toFile()).path("positions") : null;
        if (current && !stored.isObject())
            throw new IllegalArgumentException("Invalid Studio atlas metadata");
        for (var entry : entries) {
            var size = sizes.get(entry.id());
            GlyphBanks.Point point = null;
            if (current && stored.has(entry.id())) {
                var value = stored.path(entry.id());
                if (!value.path("x").isIntegralNumber()
                        || !value.path("x").canConvertToInt()
                        || !value.path("y").isIntegralNumber()
                        || !value.path("y").canConvertToInt())
                    throw new IllegalArgumentException("Invalid atlas position");
                point =
                        new GlyphBanks.Point(
                                value.path("x").intValue(), value.path("y").intValue());
            } else if (!current) {
                int slot = legacy.get(entry.id());
                point =
                        new GlyphBanks.Point(
                                (slot % GlyphBanks.ATLAS_COLUMNS) * unit,
                                (slot / GlyphBanks.ATLAS_COLUMNS) * unit);
            }
            if (point != null) {
                var rect = new Rect(point.x(), point.y(), size[0], size[1]);
                if (point.x() < 0
                        || point.y() < 0
                        || (long) point.x() + size[0] > Integer.MAX_VALUE
                        || (long) point.y() + size[1] > Integer.MAX_VALUE)
                    throw new IllegalArgumentException("Invalid atlas position");
                if (occupied.stream().noneMatch(rect::overlaps)) {
                    result.put(entry.id(), point);
                    occupied.add(rect);
                } else if (current) throw new IllegalArgumentException("Atlas images overlap");
            }
        }
        for (var entry : entries)
            if (!result.containsKey(entry.id())) {
                var size = sizes.get(entry.id());
                int x = 0, y = 0, rowHeight = 0;
                while (true) {
                    var rect = new Rect(x, y, size[0], size[1]);
                    Rect collision = null;
                    for (var other : occupied)
                        if (rect.overlaps(other)) {
                            collision = other;
                            break;
                        }
                    if (collision == null) {
                        result.put(entry.id(), new GlyphBanks.Point(x, y));
                        occupied.add(rect);
                        break;
                    }
                    x = collision.x + collision.width;
                    rowHeight = Math.max(rowHeight, collision.y + collision.height);
                    if ((long) x + size[0] > 528) {
                        x = 0;
                        y = Math.max(y + 1, rowHeight);
                        rowHeight = 0;
                    }
                }
            }
        return result;
    }

    static Map<String, Object> pixelDocument(Map<String, GlyphBanks.Point> positions) {
        return Map.of("version", 3, "positions", positions);
    }

    static Object legacyDocument(
            ObjectMapper json,
            Path bank,
            List<GlyphBanks.Entry> oldEntries,
            List<GlyphBanks.Entry> newEntries,
            int capacity,
            Map<String, Integer> draft)
            throws Exception {
        var path = bank.resolve(FILE);
        if (!Files.exists(path) || json.readTree(path.toFile()).path("version").asInt() != 3)
            return document(draft);
        var oldPixels = readPixels(json, bank, oldEntries, capacity);
        var oldSlots = read(json, bank, oldEntries, capacity);
        var manifest = json.readTree(bank.resolve("asset.json").toFile());
        int unit =
                Integer.parseInt(
                        manifest.path("output")
                                .path("metadata")
                                .path("tile_size")
                                .asText("16x16")
                                .split("x")[0]);
        var pixels = new LinkedHashMap<String, GlyphBanks.Point>();
        for (var entry : draft.entrySet()) {
            int slot = entry.getValue();
            pixels.put(
                    entry.getKey(),
                    Objects.equals(oldSlots.get(entry.getKey()), slot)
                            ? oldPixels.get(entry.getKey())
                            : new GlyphBanks.Point(
                                    (slot % GlyphBanks.ATLAS_COLUMNS) * unit,
                                    (slot / GlyphBanks.ATLAS_COLUMNS) * unit));
        }
        validate(pixels, dimensions(bank, newEntries));
        return pixelDocument(pixels);
    }
}
