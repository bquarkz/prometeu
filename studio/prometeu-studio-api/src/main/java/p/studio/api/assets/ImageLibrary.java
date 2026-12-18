package p.studio.api.assets;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/** Confirmed image results and reproducible PNG import recipes, independent of banks. */
public interface ImageLibrary {
    record Crop(String id, int column, int row, int width, int height) {
        public Crop(String id, int column, int row) {
            this(id, column, row, 0, 0);
        }

        public int x(int tile) {
            return width == 0 ? Math.multiplyExact(column, tile) : column;
        }

        public int y(int tile) {
            return height == 0 ? Math.multiplyExact(row, tile) : row;
        }

        public int w(int tile) {
            return width == 0 ? tile : width;
        }

        public int h(int tile) {
            return height == 0 ? tile : height;
        }

        public Crop pixels(int tile) {
            return new Crop(id, x(tile), y(tile), w(tile), h(tile));
        }
    }

    record Bitmap(
            int schemaVersion,
            int width,
            int height,
            List<String> rgba8888,
            List<List<Integer>> rows) {
        public Bitmap {
            rgba8888 = List.copyOf(rgba8888);
            rows = rows.stream().map(List::copyOf).toList();
        }

        public int argb(int x, int y) {
            long rgba = Long.parseUnsignedLong(rgba8888.get(rows.get(y).get(x)), 16);
            return (int) ((rgba >>> 8) | ((rgba & 255) << 24));
        }
    }

    record Recipe(String importer, int version, String mode, int cellWidth, int cellHeight) {}

    record Provenance(
            String producer,
            String version,
            String sourceId,
            String sourceRevision,
            String recipe) {}

    /** Editable assembly and its accepted materialized frames, independent of any provider. */
    record Sequence(ImageComposition composition, List<Bitmap> frames) {
        public Sequence {
            frames = List.copyOf(frames);
        }
    }

    record Entry(String id, String path, String displayName) {
        public Entry(String id, String path) {
            this(id, path, null);
        }

        public String label() {
            return displayName == null ? path : displayName;
        }

        @Override
        public String toString() {
            return label();
        }
    }

    record CropIndex(Entry source, Map<String, Crop> cropsById) {
        public CropIndex {
            cropsById = Map.copyOf(cropsById);
        }
    }

    record Source(
            String id,
            String path,
            int width,
            int height,
            int tileSize,
            List<Crop> crops,
            Recipe recipe,
            Bitmap bitmap,
            String displayName,
            Provenance provenance,
            Sequence sequence) {
        public Source(
                String id,
                String path,
                int width,
                int height,
                int tileSize,
                List<Crop> crops,
                Recipe recipe,
                Bitmap bitmap,
                String displayName,
                Provenance provenance) {
            this(
                    id,
                    path,
                    width,
                    height,
                    tileSize,
                    crops,
                    recipe,
                    bitmap,
                    displayName,
                    provenance,
                    null);
        }

        public Source(
                String id,
                String path,
                int width,
                int height,
                int tileSize,
                List<Crop> crops,
                Recipe recipe,
                Bitmap bitmap) {
            this(id, path, width, height, tileSize, crops, recipe, bitmap, null, null);
        }

        public Entry entry() {
            return new Entry(id, path, displayName);
        }

        public boolean generated() {
            return provenance != null;
        }

        public String label() {
            return entry().label();
        }

        public Source {
            crops = List.copyOf(crops);
        }

        public Source(
                String id, String path, int width, int height, int tileSize, List<Crop> crops) {
            this(id, path, width, height, tileSize, crops, null, null);
        }

        @Override
        public String toString() {
            return label();
        }
    }

    /** A stable ordering for one browsing session. Read only the requested record headers. */
    record EntryIndex(List<String> ids, Function<List<String>, List<Entry>> reader) {
        public EntryIndex {
            ids = List.copyOf(ids);
        }

        public List<Entry> read(int offset, int limit) {
            Objects.checkFromIndexSize(offset, 0, ids.size());
            if (limit < 0) throw new IllegalArgumentException("Negative page size");
            return reader.apply(ids.subList(offset, offset + Math.min(limit, ids.size() - offset)));
        }
    }

    default EntryIndex openEntryIndex() {
        var all = entries();
        var entries = new LinkedHashMap<String, Entry>();
        for (var entry : all) entries.put(entry.id(), entry);
        return new EntryIndex(
                List.copyOf(entries.keySet()), ids -> ids.stream().map(entries::get).toList());
    }

    List<Entry> entries();

    List<Source> list();

    Source get(String id);

    /** Revision of the whole indexed bitmap, independent of crops and file location. */
    String bitmapRevision(String id);

    /** Source and crop metadata for bank labels, independent of the imported pixels. */
    CropIndex cropIndex(String id);

    /** Read/decode only: no files or bank mutations. */
    Source preview(Path origin, String existingId, Recipe recipe, List<Crop> crops);

    Source confirm(Source preview);

    Path origin(String id);

    Path origin(Source source);

    Optional<Path> readableOrigin(Source source);

    void relocate(String id, Path origin);

    Source importPng(Path source, int tileSize);

    Source saveCrops(String sourceId, List<Crop> crops);

    Source reimport(String sourceId);
}
