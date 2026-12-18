package p.packer.repositories;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import p.packer.messages.assets.AssetFamilyCatalog;
import p.packer.messages.assets.OutputFormatCatalog;
import p.packer.messages.assets.SceneLayerBank;
import p.packer.messages.assets.ScenePackLayerRequest;
import p.packer.messages.assets.ScenePackRequest;
import p.packer.messages.assets.ScenePackTileRequest;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;
import p.packer.models.*;
import p.packer.services.AudioBankPacker;

public class PackerAssetWalker {
    private static final int GLYPH_BANK_EMITTED_SHEET_SIZE = 256;
    private static final int GLYPH_BANK_MAX_PALETTES = 64;
    private static final Set<OutputFormatCatalog> GLYPH_BANK_SUPPORTED_FORMATS =
            Set.of(OutputFormatCatalog.GLYPH_INDEXED_V1);

    private static final String SCENE_PACK_REQUEST_FILE = SceneLayerBank.REQUEST_FILE;

    private final ObjectMapper mapper;
    private final PackerGlyphBankWalker glyphBankWalker;

    private final Predicate<Path> glyphFileFilter;

    public PackerAssetWalker(final ObjectMapper mapper) {
        this(mapper, file -> true);
    }

    public PackerAssetWalker(ObjectMapper mapper, Predicate<Path> glyphFileFilter) {
        this.glyphFileFilter = glyphFileFilter;
        this.mapper = mapper;
        this.glyphBankWalker = new PackerGlyphBankWalker(mapper);
    }

    public PackerWalkResult walk(final Path assetRoot, final PackerAssetDeclaration declaration) {
        return walk(assetRoot, declaration, Optional.empty());
    }

    public PackerWalkResult walk(
            final Path assetRoot,
            final PackerAssetDeclaration declaration,
            final Optional<PackerAssetCacheEntry> priorAssetCache) {
        final List<PackerDiagnostic> diagnostics = new ArrayList<>();
        switch (declaration.assetFamily()) {
            case GLYPH_BANK -> {
                var metadata = declaration.outputMetadata();
                if (MapUtils.isEmpty(metadata)) {
                    diagnostics.add(
                            new PackerDiagnostic(
                                    PackerDiagnosticSeverity.WARNING,
                                    PackerDiagnosticCategory.HYGIENE,
                                    "Output metadata for glyph bank cannot be empty, using default values",
                                    assetRoot,
                                    false));
                    metadata = Map.of("tile_size", "16x16");
                }
                final var requirementBuildResult =
                        buildGlyphBankRequirements(declaration, metadata);
                if (requirementBuildResult.hasError()) {
                    diagnostics.add(
                            new PackerDiagnostic(
                                    PackerDiagnosticSeverity.ERROR,
                                    PackerDiagnosticCategory.STRUCTURAL,
                                    requirementBuildResult.errorMessage(),
                                    assetRoot,
                                    true));
                    return new PackerWalkResult(List.of(), diagnostics);
                }
                diagnostics.addAll(
                        glyphBankDeclarationDiagnostics(
                                assetRoot, declaration, requirementBuildResult.requirements));
                final var walkResult =
                        glyphBankWalker.walk(
                                assetRoot,
                                requirementBuildResult.requirements,
                                priorAssetCache,
                                glyphFileFilter);
                diagnostics.addAll(walkResult.diagnostics());
                diagnostics.addAll(
                        glyphBankSelectedArtifactDiagnostics(assetRoot, declaration, walkResult));
                diagnostics.addAll(glyphBankFragileIndexDiagnostics(declaration, walkResult));
                return new PackerWalkResult(walkResult.probeResults(), diagnostics);
            }
            case SOUND_BANK, MUSIC_BANK -> {
                return walkAudioBank(assetRoot, declaration, diagnostics, null);
            }
            case SCENE_BANK -> {
                return walkSceneBank(assetRoot, declaration, diagnostics);
            }
            case UNKNOWN -> {
                diagnostics.add(
                        new PackerDiagnostic(
                                PackerDiagnosticSeverity.WARNING,
                                PackerDiagnosticCategory.STRUCTURAL,
                                "Unknown asset family for declaration, skipping content walk",
                                assetRoot,
                                false));
                return new PackerWalkResult(List.of(), diagnostics);
            }
        }
        return PackerWalkResult.EMPTY;
    }

    PackerWalkResult walkRegistered(
            Path root,
            PackerRegistryEntry entry,
            PackerAssetDeclaration declaration,
            Optional<PackerAssetCacheEntry> previous) {
        return switch (declaration.assetFamily()) {
            case SOUND_BANK, MUSIC_BANK -> {
                Path registeredPath = Path.of("assets").resolve(entry.root());
                Path project = null;
                if (!registeredPath.isAbsolute() && root.endsWith(registeredPath)) {
                    project = root;
                    for (int i = 0; i < registeredPath.getNameCount(); i++)
                        project = project.getParent();
                }
                yield walkAudioBank(root, declaration, new ArrayList<>(), project);
            }
            default -> walk(root, declaration, previous);
        };
    }

    private PackerWalkResult walkAudioBank(
            Path root,
            PackerAssetDeclaration declaration,
            List<PackerDiagnostic> diagnostics,
            Path projectRoot) {
        try {
            boolean music = declaration.assetFamily() == AssetFamilyCatalog.MUSIC_BANK;
            if (declaration.outputFormat()
                    != (music ? OutputFormatCatalog.MUSIC_V1 : OutputFormatCatalog.SOUND_V1))
                throw new IllegalArgumentException("Unsupported audio output format");
            if (declaration.artifacts().size() != 1)
                throw new IllegalArgumentException(
                        "Audio bank requires exactly one selected JSON composition manifest");
            Path relative = Path.of(declaration.artifacts().getFirst().file());
            Path normalized = root.toAbsolutePath().normalize();
            Path manifest = normalized.resolve(relative).normalize();
            if (relative.isAbsolute()
                    || !manifest.startsWith(normalized)
                    || !manifest.toRealPath().startsWith(normalized.toRealPath())
                    || !manifest.toString().endsWith(".json"))
                throw new IllegalArgumentException("Invalid audio composition manifest path");
            var inputs = AudioBankPacker.capture(normalized, manifest, projectRoot, music, mapper);
            var snapshot = new LinkedHashMap<Path, byte[]>();
            for (var source : inputs) snapshot.put(source.key(), source.bytes());
            var packed =
                    AudioBankPacker.packSnapshot(normalized, manifest, music, mapper, snapshot);
            List<PackerProbeResult> probes = new ArrayList<>();
            for (var source : inputs) {
                byte[] bytes = source.bytes();
                Map<String, Object> metadata =
                        source.key().equals(manifest)
                                ? Map.of(
                                        "audio_pcm_bytes",
                                        packed.pcmBytes(),
                                        "audio_cartridge_bytes",
                                        packed.payload().length,
                                        "audio_decoded_size",
                                        packed.decodedSize())
                                : Map.of();
                probes.add(
                        new PackerProbeResult(
                                new PackerFileProbe(
                                        source.key(),
                                        source.key().equals(manifest)
                                                ? "application/json"
                                                : "audio/wav",
                                        bytes.length,
                                        Math.max(
                                                0L,
                                                Files.getLastModifiedTime(source.origin())
                                                        .toMillis()),
                                        bytes),
                                metadata,
                                List.of()));
            }
            return new PackerWalkResult(probes, diagnostics);
        } catch (IOException | IllegalArgumentException | ArithmeticException error) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Unable to pack audio bank: " + error.getMessage(),
                            root,
                            true));
            return new PackerWalkResult(List.of(), diagnostics);
        }
    }

    private PackerWalkResult walkSceneBank(
            Path assetRoot,
            PackerAssetDeclaration declaration,
            List<PackerDiagnostic> diagnostics) {
        if (declaration.outputFormat() != OutputFormatCatalog.SCENE_TILED_V1) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Unsupported output format for Scene Bank: "
                                    + declaration.outputFormat(),
                            assetRoot,
                            true));
            return new PackerWalkResult(List.of(), diagnostics);
        }
        final Path requestPath =
                assetRoot.resolve(SCENE_PACK_REQUEST_FILE).toAbsolutePath().normalize();
        if (!Files.isRegularFile(requestPath)) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Accepted Scene Bank request artifact is missing: "
                                    + SCENE_PACK_REQUEST_FILE,
                            requestPath,
                            true,
                            "SCENE_REQUEST_MISSING",
                            Map.of("assetRoot", assetRoot.toString(), "family", "SCENE_BANK")));
            return new PackerWalkResult(List.of(), diagnostics);
        }
        try {
            final byte[] bytes = Files.readAllBytes(requestPath);
            final ScenePackRequest request = parseScenePackRequest(bytes);
            final PackerFileProbe probe =
                    new PackerFileProbe(
                            requestPath,
                            "application/json",
                            bytes.length,
                            Math.max(0L, Files.getLastModifiedTime(requestPath).toMillis()),
                            bytes);
            return new PackerWalkResult(
                    List.of(
                            new PackerProbeResult(
                                    probe, Map.of("scenePackRequest", request), List.of())),
                    diagnostics);
        } catch (IOException | IllegalArgumentException exception) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Unable to read accepted Scene Bank request artifact: "
                                    + exception.getMessage(),
                            requestPath,
                            true));
            return new PackerWalkResult(List.of(), diagnostics);
        }
    }

    private ScenePackRequest parseScenePackRequest(byte[] bytes) throws IOException {
        final JsonNode root = mapper.readTree(bytes);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("request root must be a JSON object");
        }
        // Input keeps Studio's Scene request tag; it describes the tilemaps published as
        // TILEMAP/TMAP.
        final String format = root.path("format").asText("SCENE/tilemap_v1").trim();
        if (!"SCENE/tilemap_v1".equals(format)) {
            throw new IllegalArgumentException("request format must be SCENE/tilemap_v1");
        }
        if (!(root.path("layers") instanceof ArrayNode layersNode) || layersNode.size() != 4) {
            throw new IllegalArgumentException("request must contain exactly 4 layers");
        }
        final List<ScenePackLayerRequest> layers = new ArrayList<>();
        for (JsonNode layerNode : layersNode) {
            final int width = layerNode.path("width").asInt(0);
            final int height = layerNode.path("height").asInt(0);
            if (!(layerNode.path("tiles") instanceof ArrayNode tilesNode)) {
                throw new IllegalArgumentException("each layer must contain a tiles array");
            }
            final List<ScenePackTileRequest> tiles = new ArrayList<>();
            for (JsonNode tileNode : tilesNode) {
                String artifactId = tileNode.path("artifact_id").textValue();
                if (tileNode.has("artifact_id")
                        && (artifactId == null || artifactId.isBlank() || tileNode.has("glyph_id")))
                    throw new IllegalArgumentException(
                            "An artifact_id requires a non-blank identity and excludes glyph_id");
                String paletteRef = tileNode.path("palette_ref").textValue();
                if (tileNode.has("palette_ref")
                        && (paletteRef == null
                                || paletteRef.isBlank()
                                || tileNode.has("palette_id")))
                    throw new IllegalArgumentException(
                            "A palette_ref requires a non-blank identity and excludes palette_id");
                tiles.add(
                        new ScenePackTileRequest(
                                tileNode.path("active").asBoolean(false),
                                tileNode.path("glyph_id").asInt(0),
                                tileNode.path("palette_id").asInt(0),
                                tileNode.path("flip_x").asBoolean(false),
                                tileNode.path("flip_y").asBoolean(false),
                                paletteRef,
                                artifactId));
            }
            String bankUuid = layerNode.path("glyph_bank_uuid").textValue();
            if (layerNode.has("glyph_bank_uuid")
                    && (bankUuid == null || bankUuid.isBlank() || layerNode.has("glyph_asset_id")))
                throw new IllegalArgumentException(
                        "A glyph_bank_uuid requires a non-blank identity and excludes glyph_asset_id");
            layers.add(
                    new ScenePackLayerRequest(
                            layerNode.path("active").asBoolean(false),
                            layerNode.path("glyph_asset_id").asInt(0),
                            layerNode.path("tile_size").asInt(0),
                            (float) layerNode.path("parallax_factor_x").asDouble(0.0d),
                            (float) layerNode.path("parallax_factor_y").asDouble(0.0d),
                            width,
                            height,
                            tiles,
                            bankUuid));
        }
        return new ScenePackRequest(root.path("version").asInt(0), layers);
    }

    private RequirementBuildResult<PackerGlyphBankRequirements> buildGlyphBankRequirements(
            final PackerAssetDeclaration declaration, final Map<String, String> metadata) {
        if (!GLYPH_BANK_SUPPORTED_FORMATS.contains(declaration.outputFormat())) {
            return RequirementBuildResult.fail(
                    "Unsupported output format for glyph bank: " + declaration.outputFormat());
        }
        final var tileSizeStr = metadata.get("tile_size");
        if (StringUtils.isBlank(tileSizeStr)) {
            return RequirementBuildResult.fail("Tile size metadata for glyph bank cannot be empty");
        }
        final int tileSize;
        switch (tileSizeStr) {
            case "8x8":
                {
                    tileSize = 8;
                }
                break;
            case "16x16":
                {
                    tileSize = 16;
                }
                break;
            case "32x32":
                {
                    tileSize = 32;
                }
                break;
            case "64x64":
                {
                    tileSize = 64;
                }
                break;
            case "128x128":
                {
                    tileSize = 128;
                }
                break;
            default:
                {
                    return RequirementBuildResult.fail(
                            "Unsupported tile size for glyph bank: " + tileSizeStr);
                }
        }
        return RequirementBuildResult.success(
                new PackerGlyphBankRequirements(
                        tileSize,
                        Set.of("sprite", "ui")
                                .contains(metadata.getOrDefault("specialization", ""))));
    }

    private List<PackerDiagnostic> glyphBankDeclarationDiagnostics(
            final Path assetRoot,
            final PackerAssetDeclaration declaration,
            final PackerGlyphBankRequirements requirements) {
        final List<PackerDiagnostic> diagnostics = new ArrayList<>();
        final List<PackerAssetArtifactSelection> artifacts = declaration.artifacts();
        final Set<Integer> seenIndices = new HashSet<>();
        final List<Integer> duplicateIndices = new ArrayList<>();
        for (var artifact : artifacts)
            if (!seenIndices.add(artifact.index())) duplicateIndices.add(artifact.index());
        final List<Integer> missingIndices = new ArrayList<>();
        if (declaration.schemaVersion() == 1) {
            for (int index = 0; index < artifacts.size(); index++) {
                if (!seenIndices.contains(index)) missingIndices.add(index);
            }
        }
        var indexFacts = new LinkedHashMap<String, Object>();
        indexFacts.put("assetRoot", assetRoot.toString());
        indexFacts.put("family", "GLYPH_BANK");
        indexFacts.put("missingIndices", List.copyOf(missingIndices));
        indexFacts.put("duplicateIndices", List.copyOf(duplicateIndices));
        if (!duplicateIndices.isEmpty())
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Tile bank artifacts contain duplicate index "
                                    + duplicateIndices.getFirst()
                                    + ".",
                            assetRoot,
                            true,
                            "GLYPH_INDICES_DUPLICATE",
                            indexFacts));
        if (!missingIndices.isEmpty())
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Tile bank artifacts must form a contiguous index range starting at 0.",
                            assetRoot,
                            true,
                            "GLYPH_INDICES_NONCONTIGUOUS",
                            indexFacts));

        final List<DeclaredPalette> declaredPalettes = declaredPalettes(declaration);
        if (!artifacts.isEmpty() && declaredPalettes.isEmpty()) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Tile bank must declare at least one palette in output.pipeline.palettes.",
                            assetRoot,
                            true,
                            "GLYPH_PALETTE_REQUIRED",
                            Map.of("family", "GLYPH_BANK")));
        }
        if (declaredPalettes.size() > GLYPH_BANK_MAX_PALETTES) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            "Glyph bank cannot declare more than "
                                    + GLYPH_BANK_MAX_PALETTES
                                    + " palettes.",
                            assetRoot,
                            true));
        }
        return diagnostics;
    }

    private List<PackerDiagnostic> glyphBankSelectedArtifactDiagnostics(
            final Path assetRoot,
            final PackerAssetDeclaration declaration,
            final PackerWalkResult walkResult) {
        final List<PackerDiagnostic> diagnostics = new ArrayList<>();
        final Set<String> discoveredPaths =
                walkResult.probeResults().stream()
                        .map(result ->
                                assetRoot
                                        .toAbsolutePath()
                                        .normalize()
                                        .relativize(
                                                result.fileProbe()
                                                        .path()
                                                        .toAbsolutePath()
                                                        .normalize())
                                        .toString()
                                        .replace('\\', '/'))
                        .collect(Collectors.toSet());
        declaration.artifacts().stream()
                .map(PackerAssetArtifactSelection::file)
                .filter(path -> !discoveredPaths.contains(path))
                .forEach(path ->
                        diagnostics.add(
                                new PackerDiagnostic(
                                        PackerDiagnosticSeverity.ERROR,
                                        PackerDiagnosticCategory.STRUCTURAL,
                                        "Selected tile artifact is missing or unsupported: " + path,
                                        assetRoot.resolve(path),
                                        true)));
        return diagnostics;
    }

    private List<PackerDiagnostic> glyphBankFragileIndexDiagnostics(
            final PackerAssetDeclaration declaration, final PackerWalkResult walkResult) {
        final List<DeclaredPalette> declaredPalettes = declaredPalettes(declaration);
        if (declaredPalettes.isEmpty()) {
            return List.of();
        }

        final List<PackerDiagnostic> diagnostics = new ArrayList<>();
        for (PackerProbeResult probeResult : walkResult.probeResults()) {
            if (probeResult.diagnostics().stream().anyMatch(PackerDiagnostic::blocking)) {
                continue;
            }
            final Object tileValue = probeResult.metadata().get("tile");
            if (!(tileValue instanceof PackerTileIndexedV1 tile)) {
                continue;
            }
            int maxUsedIndex = 0;
            for (byte value : tile.paletteIndices()) {
                maxUsedIndex = Math.max(maxUsedIndex, Byte.toUnsignedInt(value));
            }
            final int requiredColorCount = maxUsedIndex + 1;
            final Optional<DeclaredPalette> fragilePalette =
                    declaredPalettes.stream()
                            .filter(palette -> palette.colorCount() < requiredColorCount)
                            .findFirst();
            if (fragilePalette.isEmpty()) {
                continue;
            }
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.WARNING,
                            PackerDiagnosticCategory.HYGIENE,
                            "Tile uses fragile palette indices up to "
                                    + requiredColorCount
                                    + ", but declared palette "
                                    + fragilePalette.get().index()
                                    + " only covers "
                                    + fragilePalette.get().colorCount()
                                    + " colors.",
                            probeResult.fileProbe().path(),
                            false));
        }
        return diagnostics;
    }

    private List<DeclaredPalette> declaredPalettes(final PackerAssetDeclaration declaration) {
        final JsonNode palettesNode = declaration.outputPipelineMetadata().get("palettes");
        if (!(palettesNode instanceof ArrayNode palettesArray)) {
            return List.of();
        }
        final List<DeclaredPalette> palettes = new ArrayList<>();
        for (JsonNode paletteDeclaration : palettesArray) {
            final JsonNode indexNode = paletteDeclaration.path("index");
            final JsonNode paletteNode = paletteDeclaration.path("palette");
            if (!indexNode.isInt() || !paletteNode.isObject()) {
                continue;
            }
            final int colorCount =
                    paletteNode.path("rgba8888").isArray()
                            ? paletteNode.path("rgba8888").size()
                            : 0;
            palettes.add(new DeclaredPalette(indexNode.intValue(), colorCount));
        }
        palettes.sort(Comparator.comparingInt(DeclaredPalette::index));
        return List.copyOf(palettes);
    }

    private record RequirementBuildResult<T>(T requirements, String errorMessage) {
        static <T> RequirementBuildResult<T> success(T requirements) {
            return new RequirementBuildResult<>(requirements, null);
        }

        static <T> RequirementBuildResult<T> fail(String errorMessage) {
            return new RequirementBuildResult<>(null, errorMessage);
        }

        public boolean hasError() {
            return StringUtils.isNotBlank(errorMessage);
        }
    }

    private record DeclaredPalette(int index, int colorCount) {}
}
