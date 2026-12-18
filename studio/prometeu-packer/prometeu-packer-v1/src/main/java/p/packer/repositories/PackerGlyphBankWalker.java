package p.packer.repositories;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;
import p.packer.models.*;

public class PackerGlyphBankWalker extends PackerAbstractBankWalker<PackerGlyphBankRequirements> {
    private static final int MAX_COLORS_PER_PALETTE = 24;
    private static final Set<String> SUPPORTED_MIME_TYPES = Set.of("image/png");

    public PackerGlyphBankWalker(ObjectMapper mapper) {
        super(mapper);
    }

    @Override
    protected Set<String> getSupportedMimeTypes() {
        return SUPPORTED_MIME_TYPES;
    }

    @Override
    protected boolean canReuseMetadata(
            final PackerFileProbe fileProbe, final PackerFileCacheEntry cachedEntry) {
        if (!super.canReuseMetadata(fileProbe, cachedEntry)) {
            return false;
        }
        return hasReusableTileMetadata(cachedEntry.metadata());
    }

    @Override
    protected PackerProbeResult processFileProbe(
            final PackerFileProbe fileProbe,
            final Path assetRoot,
            final PackerGlyphBankRequirements requirements) {
        final List<PackerDiagnostic> diagnostics = new ArrayList<>();

        final var image = readImage(fileProbe, diagnostics);
        if (image == null) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Unable to decode tile image content: "
                                    + fileProbe.path().getFileName(),
                            fileProbe.path(),
                            true));
            return new PackerProbeResult(fileProbe, Map.of(), diagnostics);
        }

        final var width = image.getWidth();
        final var height = image.getHeight();
        if (width < 8
                || height < 8
                || width > 65535
                || height > 65535
                || width % 8 != 0
                || height % 8 != 0
                || (!requirements.variableDimensions()
                        && (width != requirements.tileSize()
                                || height != requirements.tileSize()))) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Invalid glyph dimensions for "
                                    + fileProbe.path().getFileName()
                                    + ": expected dimensions 8..65535 in multiples of 8"
                                    + " but got "
                                    + width
                                    + "x"
                                    + height,
                            fileProbe.path(),
                            true));
        }

        final Map<Integer, Integer> paletteIndexByRgba = new LinkedHashMap<>();
        final byte[] paletteIndices = new byte[image.getWidth() * image.getHeight()];
        boolean exceededPaletteLimit = false;

        int offset = 0;
        for (var y = 0; y < image.getHeight(); y++) {
            for (var x = 0; x < image.getWidth(); x++) {
                final int argb = image.getRGB(x, y);
                final int rgba = argbToRgba(argb);

                Integer paletteIndex = paletteIndexByRgba.get(rgba);
                if (paletteIndex == null) {
                    if (paletteIndexByRgba.size() >= MAX_COLORS_PER_PALETTE) {
                        exceededPaletteLimit = true;
                        paletteIndices[offset++] = 0;
                        continue;
                    }
                    paletteIndex = paletteIndexByRgba.size();
                    paletteIndexByRgba.put(rgba, paletteIndex);
                }

                paletteIndices[offset++] = paletteIndex.byteValue();
            }
        }

        if (exceededPaletteLimit) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Tile image exceeds color limit for "
                                    + fileProbe.path().getFileName()
                                    + ": expected at most "
                                    + MAX_COLORS_PER_PALETTE
                                    + " RGBA8888 colors",
                            fileProbe.path(),
                            true));
        }

        if (diagnostics.stream().anyMatch(PackerDiagnostic::blocking)) {
            return new PackerProbeResult(fileProbe, Map.of(), diagnostics);
        }

        final var tile =
                new PackerTileIndexedV1(image.getWidth(), image.getHeight(), paletteIndices);
        final var palette = buildPalette(paletteIndexByRgba);
        // Disabled for now: derived tile/palette JSON artifacts are not emitted during normal
        // walks.
        // If we want filesystem-side debug artifacts again, uncomment the call below.
        // serializeProbeArtifacts(fileProbe, assetRoot, tile, palette, diagnostics);
        return new PackerProbeResult(
                fileProbe, Map.of("tile", tile, "palette", palette), diagnostics);
    }

    private boolean hasReusableTileMetadata(final Map<String, Object> metadata) {
        final Object tileValue = metadata.get("tile");
        if (!(tileValue instanceof Map<?, ?> tile)) {
            return false;
        }
        final Object paletteValue = metadata.get("palette");
        if (!(paletteValue instanceof Map<?, ?> palette)) {
            return false;
        }
        final Object width = tile.get("width");
        final Object height = tile.get("height");
        final Object indices = tile.get("paletteIndices");
        final Object colors = palette.get("rgba8888");
        return width instanceof Number
                && height instanceof Number
                && indices instanceof List<?>
                && colors instanceof List<?>;
    }

    /*
    private void serializeProbeArtifacts(
            final PackerFileProbe fileProbe,
            final Path assetRoot,
            final PackerTileIndexedV1 tile,
            final PackerPaletteV1 palette,
            final List<PackerDiagnostic> diagnostics) {
        final Path basePath = baseOutputPath(assetRoot, fileProbe.path());
        final Path tileOutputPath = Path.of(basePath + ".tile.json");
        final Path paletteOutputPath = Path.of(basePath + ".palette.json");

        try {
            Files.createDirectories(Objects.requireNonNull(tileOutputPath.getParent()));
            mapper.writerWithDefaultPrettyPrinter().writeValue(tileOutputPath.toFile(), toTilePayload(tile));
            mapper.writerWithDefaultPrettyPrinter().writeValue(paletteOutputPath.toFile(), toPalettePayload(palette));
        } catch (IOException exception) {
            diagnostics.add(new PackerDiagnostic(
                    PackerDiagnosticSeverity.ERROR,
                    PackerDiagnosticCategory.STRUCTURAL,
                    "Unable to serialize tile/palette artifacts for " + fileProbe.path().getFileName()
                            + ": " + exception.getMessage(),
                    fileProbe.path(),
                    true
            ));
        }
    }

    private Path baseOutputPath(final Path assetRoot, final Path sourcePath) {
        final Path assetsRoot = assetsRoot(assetRoot);
        final Path relativeSourcePath = assetsRoot.relativize(sourcePath.toAbsolutePath().normalize());
        final String fileName = sourcePath.getFileName().toString();
        final int extensionStart = fileName.lastIndexOf('.');
        final String outputBaseName = extensionStart > 0 ? fileName.substring(0, extensionStart) : fileName;
        final Path relativeParent = relativeSourcePath.getParent();
        final Path outputRoot = assetsRoot.resolve(".prometeu");
        if (relativeParent == null) {
            return outputRoot.resolve(outputBaseName);
        }
        return outputRoot.resolve(relativeParent).resolve(outputBaseName);
    }

    private Path assetsRoot(final Path assetRoot) {
        Path current = assetRoot.toAbsolutePath().normalize();
        while (current != null && current.getFileName() != null) {
            if ("assets".equals(current.getFileName().toString())) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Unable to resolve assets root for tile artifact output: " + assetRoot);
    }
    */

    private Map<String, Object> toTilePayload(final PackerTileIndexedV1 tile) {
        final List<Integer> indices = new ArrayList<>(tile.paletteIndices().length);
        for (final byte value : tile.paletteIndices()) {
            indices.add(Byte.toUnsignedInt(value));
        }

        return Map.of(
                "width", tile.width(),
                "height", tile.height(),
                "paletteIndices", indices);
    }

    private Map<String, Object> toPalettePayload(final PackerPaletteV1 palette) {
        return Map.of("rgba8888", palette.rgba8888());
    }

    private PackerPaletteV1 buildPalette(final Map<Integer, Integer> paletteIndexByRgba) {
        final int[] rgba8888 = new int[paletteIndexByRgba.size()];
        for (final var entry : paletteIndexByRgba.entrySet()) {
            final int rgba = entry.getKey();
            final int index = entry.getValue();
            rgba8888[index] = rgba;
        }
        return new PackerPaletteV1(rgba8888);
    }

    private int argbToRgba(final int argb) {
        final int alpha = (argb >>> 24) & 0xFF;
        final int red = (argb >>> 16) & 0xFF;
        final int green = (argb >>> 8) & 0xFF;
        final int blue = argb & 0xFF;
        return (red << 24) | (green << 16) | (blue << 8) | alpha;
    }

    private java.awt.image.BufferedImage readImage(
            final PackerFileProbe fileProbe, final List<PackerDiagnostic> diagnostics) {
        try (var input =
                new MemoryCacheImageInputStream(new ByteArrayInputStream(fileProbe.content()))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return reader.read(0, reader.getDefaultReadParam());
            } finally {
                reader.dispose();
            }
        } catch (Exception exception) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Unable to decode tile image content: " + exception.getMessage(),
                            fileProbe.path(),
                            true));
            return null;
        }
    }
}
