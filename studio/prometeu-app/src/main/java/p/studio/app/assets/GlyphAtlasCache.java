package p.studio.app.assets;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import p.studio.api.assets.GlyphBanks;

/** Local projection of original tile pixels, packed in stable glyph ID order. */
final class GlyphAtlasCache {
    private static final Logger LOG = LoggerFactory.getLogger(GlyphAtlasCache.class);
    private static final int SIDE = 256;
    private static final int MIN_TILES = 64;
    private static final int HASH_BYTES = 32;
    private static final int MAX_FILE_BYTES = SIDE * SIDE * 5;
    private static final int MAX_BUFFERED_TILE_BYTES = 64 * 1024;
    // Unknown or coarse-timestamp mounts use content validation, including on Unix hosts.
    private static final Set<String> CHANGE_TIME_STORES =
            Set.of("apfs", "ext4", "xfs", "btrfs", "tmpfs", "zfs");
    private final Path directory;

    GlyphAtlasCache(Path directory) {
        this.directory = directory;
    }

    static GlyphAtlasCache forProject(Path root) {
        return new GlyphAtlasCache(root.resolve(".cache/glyph-atlases/v1"));
    }

    record MeasuredDimensions(Map<String, int[]> sizes, byte[] signature) {}

    Optional<MeasuredDimensions> measureDimensions(
            GlyphBanks.Bank bank, List<GlyphBanks.Entry> entries) {
        var key = snapshot(bank, entries, () -> {});
        if (key == null) return Optional.empty();
        var pixels = read(key);
        if (pixels == null || pixels.size() != entries.size()) return Optional.empty();
        var sizes = new LinkedHashMap<String, int[]>();
        for (var entry : entries) {
            var tile = pixels.get(entry.id());
            if (tile == null) return Optional.empty();
            sizes.put(entry.id(), new int[] {tile.width(), tile.height()});
        }
        return Optional.of(new MeasuredDimensions(sizes, key.signature));
    }

    Optional<Map<String, int[]>> measuredDimensions(
            GlyphBanks.Bank bank, List<GlyphBanks.Entry> entries) {
        return measureDimensions(bank, entries).map(MeasuredDimensions::sizes);
    }

    boolean dimensionsStillCurrent(
            GlyphBanks.Bank bank, List<GlyphBanks.Entry> entries, MeasuredDimensions measurement) {
        var current = snapshot(bank, entries, () -> {});
        return current != null && Arrays.equals(current.signature, measurement.signature());
    }

    OptionalLong measuredPixels(GlyphBanks.Bank bank, List<GlyphBanks.Entry> entries) {
        var key = snapshot(bank, entries, () -> {});
        if (key == null) return OptionalLong.empty();
        var pixels = read(key);
        if (pixels == null || pixels.size() != entries.size()) return OptionalLong.empty();
        return OptionalLong.of(
                pixels.values().stream()
                        .mapToLong(tile -> (long) tile.width() * tile.height())
                        .sum());
    }

    Map<String, GlyphBanks.Tile> load(
            GlyphBanks.Bank bank,
            List<GlyphBanks.Entry> entries,
            Executor writer,
            Runnable checkLoad) {
        var key = snapshot(bank, entries, checkLoad);
        if (key != null) {
            var cached = read(key);
            if (cached != null) return cached;
        }
        var pixels = new HashMap<String, GlyphBanks.Tile>();
        for (var entry : entries) {
            checkLoad.run();
            try {
                byte[] validated = key == null ? null : key.sourceBytes.get(entry.id());
                var image =
                        validated == null
                                ? ImageIO.read(bank.root().resolve(entry.path()).toFile())
                                : ImageIO.read(new ByteArrayInputStream(validated));
                if (image == null) {
                    LOG.warn(
                            "Unsupported tile image {} in bank {}",
                            entry.path(),
                            bank.reference().value());
                    continue;
                }
                pixels.put(entry.id(), tile(image, 0, 0, image.getWidth(), image.getHeight()));
            } catch (IOException unavailable) {
                LOG.warn(
                        "Unable to read tile {} in bank {}",
                        entry.path(),
                        bank.reference().value(),
                        unavailable);
            }
        }
        if (key != null
                && pixels.size() == entries.size()
                && pixels.values().stream()
                        .allMatch(tile -> tile.width() == key.size && tile.height() == key.size)) {
            try {
                writer.execute(() -> write(key, pixels));
            } catch (RejectedExecutionException closing) {
                LOG.debug("Skipping atlas cache write during shutdown", closing);
            }
        }
        return pixels;
    }

    private record Snapshot(
            Path file,
            byte[] signature,
            int size,
            List<String> ids,
            Map<String, byte[]> sourceBytes) {
        int columns() {
            return SIDE / size;
        }

        int height() {
            return Math.ceilDiv(ids.size(), columns()) * size;
        }
    }

    private Snapshot snapshot(
            GlyphBanks.Bank bank, List<GlyphBanks.Entry> entries, Runnable checkLoad) {
        int size = bank.tileSize();
        if (entries.size() < MIN_TILES
                || (size != 8 && size != 16 && size != 32)
                || entries.size() > (SIDE / size) * (SIDE / size)) return null;
        var sorted = entries.stream().sorted(Comparator.comparing(GlyphBanks.Entry::id)).toList();
        var digest = sha256();
        var sourceBytes = new HashMap<String, byte[]>();
        try (var signature =
                new DataOutputStream(
                        new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
            signature.writeInt(size);
            boolean useChangeTime =
                    bank.root().getFileSystem().supportedFileAttributeViews().contains("unix")
                            && CHANGE_TIME_STORES.contains(
                                    Files.getFileStore(bank.root())
                                            .type()
                                            .toLowerCase(Locale.ROOT));
            signature.writeBoolean(useChangeTime);
            for (var entry : sorted) {
                checkLoad.run();
                signature.writeUTF(entry.id());
                signature.writeUTF(entry.path());
                Path source = bank.root().resolve(entry.path());
                if (useChangeTime) {
                    // ctime changes even for an in-place replacement that restores size and mtime.
                    var attrs =
                            Files.readAttributes(
                                    source, "unix:dev,ino,size,ctime,lastModifiedTime");
                    signature.writeLong(((Number) attrs.get("dev")).longValue());
                    signature.writeLong(((Number) attrs.get("ino")).longValue());
                    signature.writeLong(((Number) attrs.get("size")).longValue());
                    signature.writeLong(((FileTime) attrs.get("ctime")).to(TimeUnit.NANOSECONDS));
                    signature.writeLong(
                            ((FileTime) attrs.get("lastModifiedTime")).to(TimeUnit.NANOSECONDS));
                } else {
                    // Decode these same bytes on a miss, even if a concurrent edit replaces the
                    // file.
                    try (var input = Files.newInputStream(source)) {
                        byte[] bytes = input.readNBytes(MAX_BUFFERED_TILE_BYTES + 1);
                        if (bytes.length > MAX_BUFFERED_TILE_BYTES) return null;
                        signature.write(sha256().digest(bytes));
                        sourceBytes.put(entry.id(), bytes);
                    }
                }
            }
            String name = fileKey(bank.reference().value());
            return new Snapshot(
                    directory.resolve(name + ".atlas"),
                    digest.digest(),
                    size,
                    sorted.stream().map(GlyphBanks.Entry::id).toList(),
                    sourceBytes);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            LOG.debug("Cannot validate atlas cache for {}", bank.root(), unavailable);
            return null;
        }
    }

    private Map<String, GlyphBanks.Tile> read(Snapshot key) {
        // Two SHA-256 values followed by a single PNG. Check the payload before decoding it.
        try (var input = Files.newInputStream(key.file)) {
            if (!Arrays.equals(key.signature, input.readNBytes(HASH_BYTES))) return null;
            var checksum = input.readNBytes(HASH_BYTES);
            var png = input.readNBytes(MAX_FILE_BYTES + 1);
            if (png.length > MAX_FILE_BYTES || !Arrays.equals(checksum, sha256().digest(png)))
                return null;
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
                var reader = ImageIO.getImageReadersByFormatName("png").next();
                try {
                    reader.setInput(stream);
                    if (reader.getWidth(0) != SIDE || reader.getHeight(0) != key.height())
                        return null;
                    var sheet = reader.read(0);
                    var pixels = new HashMap<String, GlyphBanks.Tile>();
                    for (int i = 0; i < key.ids.size(); i++)
                        pixels.put(
                                key.ids.get(i),
                                tile(
                                        sheet,
                                        i % key.columns() * key.size,
                                        i / key.columns() * key.size,
                                        key.size,
                                        key.size));
                    return pixels;
                } finally {
                    reader.dispose();
                }
            }
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException | SecurityException unavailable) {
            LOG.debug("Cannot read atlas cache {}", key.file, unavailable);
            return null;
        }
    }

    private static GlyphBanks.Tile tile(BufferedImage image, int x, int y, int width, int height) {
        return new GlyphBanks.Tile(
                width, height, image.getRGB(x, y, width, height, null, 0, width));
    }

    private void write(Snapshot key, Map<String, GlyphBanks.Tile> pixels) {
        try {
            var sheet = new BufferedImage(SIDE, key.height(), BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < key.ids.size(); i++) {
                var tile = pixels.get(key.ids.get(i));
                sheet.setRGB(
                        i % key.columns() * key.size,
                        i / key.columns() * key.size,
                        key.size,
                        key.size,
                        tile.argb(),
                        0,
                        key.size);
            }
            var buffer = new ByteArrayOutputStream();
            try (var stream = new MemoryCacheImageOutputStream(buffer)) {
                ImageIO.write(sheet, "png", stream);
            }
            byte[] png = buffer.toByteArray();
            Files.createDirectories(directory);
            Path ignore = directory.resolve(".gitignore");
            if (Files.notExists(ignore)) {
                try {
                    Files.writeString(ignore, "*\n", StandardOpenOption.CREATE_NEW);
                } catch (FileAlreadyExistsException concurrentWriter) {
                    // Another bank initialized the same cache directory.
                }
            }
            var temp = Files.createTempFile(directory, "atlas-", ".tmp");
            try {
                try (var out = Files.newOutputStream(temp)) {
                    out.write(key.signature);
                    out.write(sha256().digest(png));
                    out.write(png);
                }
                Files.move(
                        temp,
                        key.file,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | SecurityException unavailable) {
            LOG.debug("Cannot persist atlas cache {}", key.file, unavailable);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String fileKey(String identity) {
        return HexFormat.of().formatHex(sha256().digest(identity.getBytes(StandardCharsets.UTF_8)));
    }
}
