package p.studio.core.assets.scene;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import p.studio.api.assets.AssetCatalog;
import p.studio.api.assets.AssetDiagnostic;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.metadata.AssetStudioSceneBankMetadata;
import p.studio.api.assets.metadata.AssetStudioSceneLayerBinding;
import p.studio.api.assets.metadata.AssetStudioSceneTile;
import p.studio.api.assets.scene.SceneBankWorkflow;
import p.studio.api.assets.scene.SceneBankWorkflowResult;
import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.assets.workspace.AssetWorkspaceSceneBankStatus;
import p.studio.api.assets.workspace.AssetWorkspaceSceneBankValidation;
import p.studio.api.project.ProjectReference;

public final class SceneBankWorkflowService implements SceneBankWorkflow {
    private p.studio.api.automation.ProjectAccess access =
            new p.studio.core.project.ProjectAccessRegistry();

    public SceneBankWorkflowService(
            AssetCatalog assetCatalog,
            ObjectMapper mapper,
            p.studio.api.automation.ProjectAccess access) {
        this(assetCatalog, mapper);
        this.access = java.util.Objects.requireNonNull(access);
    }

    public static final String ACCEPTED_REQUEST_FILE = "scene-bank.pack-request.json";

    private final ObjectMapper mapper;
    private final SceneBankGlyphAssetResolver glyphAssetResolver;

    public SceneBankWorkflowService(AssetCatalog assetCatalog, ObjectMapper mapper) {
        this(
                (SceneBankGlyphAssetResolver)
                        (projectReference, tilesetAssetRoot) ->
                                Objects.requireNonNull(assetCatalog, "assetCatalog")
                                        .list(projectReference, false)
                                        .stream()
                                        .filter(asset -> asset.family() == AssetFamily.GLYPH_BANK)
                                        .filter(asset ->
                                                projectReference
                                                        .rootPath()
                                                        .resolve("assets")
                                                        .resolve(tilesetAssetRoot)
                                                        .toAbsolutePath()
                                                        .normalize()
                                                        .equals(
                                                                asset.root()
                                                                        .toAbsolutePath()
                                                                        .normalize()))
                                        .findFirst()
                                        .map(asset ->
                                                asset.assetId() == null ? -1 : asset.assetId())
                                        .orElse(-1),
                mapper);
    }

    SceneBankWorkflowService(SceneBankGlyphAssetResolver glyphAssetResolver) {
        this(glyphAssetResolver, new ObjectMapper());
    }

    SceneBankWorkflowService(SceneBankGlyphAssetResolver glyphAssetResolver, ObjectMapper mapper) {
        this.glyphAssetResolver = Objects.requireNonNull(glyphAssetResolver, "glyphAssetResolver");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public SceneBankWorkflowResult inspect(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details) {
        if (details == null || details.summary().assetFamily() != AssetFamily.SCENE_BANK) {
            return new SceneBankWorkflowResult(
                    true, "", AssetWorkspaceSceneBankValidation.NOT_APPLICABLE, List.of());
        }
        final List<AssetDiagnostic> diagnostics =
                new ArrayList<>(validateDiagnostics(projectReference, details));
        if (diagnostics.stream().noneMatch(AssetDiagnostic::blocking)) {
            try (var accessLease = access.enterManual(projectReference.rootPath())) {
                writeAcceptedRequest(
                        details.summary().assetRoot().resolve(ACCEPTED_REQUEST_FILE),
                        buildCanonicalRequest(projectReference, details));
            } catch (p.studio.api.automation.ControlDeniedException locked) {
                // Inspection remains available while ceded; do not persist derived requests.
            } catch (IOException | IllegalArgumentException exception) {
                diagnostics.add(
                        error(
                                "Unable to persist canonical scene-pack request: "
                                        + exception.getMessage(),
                                details.summary().assetRoot().resolve(ACCEPTED_REQUEST_FILE)));
            }
        }
        final AssetWorkspaceSceneBankValidation validation = validationState(diagnostics);
        return new SceneBankWorkflowResult(
                diagnostics.stream().noneMatch(AssetDiagnostic::blocking),
                messageFor(validation),
                validation,
                List.copyOf(diagnostics));
    }

    @Override
    public SceneBankWorkflowResult validate(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details) {
        return inspect(projectReference, details);
    }

    @Override
    public SceneBankWorkflowResult accept(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details) {
        return inspect(projectReference, details);
    }

    @Override
    public SceneBankWorkflowResult inspectLayer(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details, int layerIndex) {
        return inspect(projectReference, details);
    }

    @Override
    public SceneBankWorkflowResult validateLayer(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details, int layerIndex) {
        return inspect(projectReference, details);
    }

    @Override
    public SceneBankWorkflowResult acceptLayer(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details, int layerIndex) {
        return inspect(projectReference, details);
    }

    private List<AssetDiagnostic> validateDiagnostics(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details) {
        final List<AssetDiagnostic> diagnostics = new ArrayList<>();
        final AssetStudioSceneBankMetadata metadata = details.sceneBankMetadata();
        if (metadata == null) {
            diagnostics.add(
                    error(
                            "Scene Bank support metadata is missing or invalid.",
                            details.summary().assetRoot().resolve("scene-bank.studio.json")));
            return diagnostics;
        }
        final SceneLayerRuntimeDefaults sceneDefaults =
                resolveSceneLayerRuntimeDefaults(projectReference, metadata.layerBindings());
        for (AssetStudioSceneLayerBinding binding : metadata.layerBindings()) {
            if (!binding.enabled()) {
                if (resolveLayerRuntimeDefaults(projectReference, binding, sceneDefaults) == null) {
                    diagnostics.add(
                            error(
                                    "Unable to resolve runtime glyph/tile_size defaults for inactive layer "
                                            + binding.index()
                                            + ".",
                                    metadata.supportFile()));
                }
                continue;
            }
            if (binding.tilesetAssetRoot().isBlank()) {
                String missing =
                        binding.glyphBankUuid() == null
                                ? "missing tileset_asset_root"
                                : "missing glyph bank " + binding.glyphBankUuid();
                diagnostics.add(
                        error("Layer " + binding.index() + ": " + missing, metadata.supportFile()));
                continue;
            }
            if (binding.tiles().size() != binding.width() * binding.height()) {
                diagnostics.add(
                        error(
                                "Canonical scene tile count does not match width * height for layer "
                                        + binding.index()
                                        + ".",
                                metadata.supportFile()));
                continue;
            }
            if (resolveGlyphAssetId(projectReference, binding) < 0) {
                diagnostics.add(
                        error(
                                "Unable to resolve glyph_asset_id for layer "
                                        + binding.index()
                                        + ": "
                                        + binding.tilesetAssetRoot(),
                                metadata.supportFile()));
            }
            if (resolveTileSize(projectReference, binding) <= 0) {
                diagnostics.add(
                        error(
                                "Unable to resolve tile_size for layer "
                                        + binding.index()
                                        + ": "
                                        + binding.tilesetAssetRoot(),
                                metadata.supportFile()));
            }
            for (AssetStudioSceneTile tile : binding.tiles()) {
                if (tile.glyphId() < 0) {
                    diagnostics.add(
                            error(
                                    "Canonical scene tile glyph_id must be non-negative for layer "
                                            + binding.index()
                                            + ".",
                                    metadata.supportFile()));
                    break;
                }
                if (tile.paletteId() < 0) {
                    diagnostics.add(
                            error(
                                    "Canonical scene tile palette_id must be non-negative for layer "
                                            + binding.index()
                                            + ".",
                                    metadata.supportFile()));
                    break;
                }
            }
        }
        return List.copyOf(diagnostics);
    }

    private ScenePackRequest buildCanonicalRequest(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details)
            throws IOException {
        return buildCanonicalRequest(
                projectReference,
                Objects.requireNonNull(details.sceneBankMetadata(), "sceneBankMetadata"));
    }

    /** Shared canonical scene emitter; the caller owns authority and staged publication. */
    public void writeComposition(
            ProjectReference project, Path root, AssetStudioSceneBankMetadata metadata)
            throws IOException {
        writeAcceptedRequest(
                root.resolve(ACCEPTED_REQUEST_FILE), buildCanonicalRequest(project, metadata));
    }

    private ScenePackRequest buildCanonicalRequest(
            ProjectReference projectReference, AssetStudioSceneBankMetadata metadata)
            throws IOException {
        final SceneLayerRuntimeDefaults sceneDefaults =
                resolveSceneLayerRuntimeDefaults(projectReference, metadata.layerBindings());
        final List<ScenePackLayerRequest> layers = new ArrayList<>();
        for (AssetStudioSceneLayerBinding binding : metadata.layerBindings()) {
            if (!binding.enabled()) {
                layers.add(inactiveLayer(projectReference, binding, sceneDefaults));
                continue;
            }
            layers.add(activeLayer(projectReference, binding));
        }
        return new ScenePackRequest(1, layers);
    }

    private ScenePackLayerRequest inactiveLayer(
            ProjectReference projectReference,
            AssetStudioSceneLayerBinding binding,
            SceneLayerRuntimeDefaults sceneDefaults) {
        final SceneLayerRuntimeDefaults defaults =
                resolveLayerRuntimeDefaults(projectReference, binding, sceneDefaults);
        if (defaults == null) {
            throw new IllegalArgumentException(
                    "Unable to resolve runtime defaults for inactive layer " + binding.index());
        }
        final List<ScenePackTileRequest> tiles = new ArrayList<>(binding.tiles().size());
        for (AssetStudioSceneTile tile : binding.tiles()) {
            tiles.add(new ScenePackTileRequest(false, 0, tile.paletteId(), false, false));
        }
        return new ScenePackLayerRequest(
                false,
                defaults.glyphAssetId(),
                defaults.tileSize(),
                binding.parallaxFactorX(),
                binding.parallaxFactorY(),
                binding.width(),
                binding.height(),
                tiles,
                defaults.bankUuid());
    }

    private ScenePackLayerRequest activeLayer(
            ProjectReference projectReference, AssetStudioSceneLayerBinding binding)
            throws IOException {
        final int glyphAssetId = resolveGlyphAssetId(projectReference, binding);
        if (glyphAssetId < 0) {
            throw new IllegalArgumentException(
                    "Unable to resolve glyph_asset_id for " + binding.tilesetAssetRoot());
        }
        final int tileSize = resolveTileSize(projectReference, binding);
        if (tileSize <= 0) {
            throw new IllegalArgumentException(
                    "Unable to resolve tile_size for " + binding.tilesetAssetRoot());
        }
        final List<ScenePackTileRequest> tiles = new ArrayList<>(binding.tiles().size());
        for (AssetStudioSceneTile tile : binding.tiles()) {
            if (!tile.active()) {
                tiles.add(new ScenePackTileRequest(false, 0, tile.paletteId(), false, false));
                continue;
            }
            tiles.add(
                    new ScenePackTileRequest(
                            true,
                            tile.glyphId(),
                            tile.paletteId(),
                            tile.flipX(),
                            tile.flipY(),
                            tile.paletteRef(),
                            tile.artifactId()));
        }
        return new ScenePackLayerRequest(
                true,
                glyphAssetId,
                tileSize,
                binding.parallaxFactorX(),
                binding.parallaxFactorY(),
                binding.width(),
                binding.height(),
                tiles,
                binding.glyphBankUuid());
    }

    private SceneLayerRuntimeDefaults resolveSceneLayerRuntimeDefaults(
            ProjectReference projectReference, List<AssetStudioSceneLayerBinding> bindings) {
        for (AssetStudioSceneLayerBinding binding : bindings) {
            final SceneLayerRuntimeDefaults defaults =
                    resolveLayerOwnRuntimeDefaults(projectReference, binding);
            if (defaults != null) {
                return defaults;
            }
        }
        return null;
    }

    private SceneLayerRuntimeDefaults resolveLayerRuntimeDefaults(
            ProjectReference projectReference,
            AssetStudioSceneLayerBinding binding,
            SceneLayerRuntimeDefaults sceneDefaults) {
        final SceneLayerRuntimeDefaults ownDefaults =
                resolveLayerOwnRuntimeDefaults(projectReference, binding);
        return ownDefaults != null ? ownDefaults : sceneDefaults;
    }

    private SceneLayerRuntimeDefaults resolveLayerOwnRuntimeDefaults(
            ProjectReference projectReference, AssetStudioSceneLayerBinding binding) {
        if (binding.tilesetAssetRoot().isBlank()) {
            return null;
        }
        final int glyphAssetId = resolveGlyphAssetId(projectReference, binding);
        final int tileSize = resolveTileSize(projectReference, binding);
        if (glyphAssetId < 0 || tileSize <= 0) {
            return null;
        }
        return new SceneLayerRuntimeDefaults(glyphAssetId, tileSize, binding.glyphBankUuid());
    }

    private void writeAcceptedRequest(Path path, ScenePackRequest request) throws IOException {
        // Scene remains the current Studio vocabulary. This resolved single-layer request
        // publishes tilemap data; Packer emits the native TILEMAP bank with a TMAP payload.
        final var root = mapper.createObjectNode();
        root.put("schema_version", 1);
        root.put("format", "SCENE/tilemap_v1");
        root.put("version", request.version());
        final var layersNode = root.putArray("layers");
        for (ScenePackLayerRequest layer : request.layers()) {
            final var layerNode = layersNode.addObject();
            layerNode.put("active", layer.active());
            if (layer.glyphBankUuid() == null)
                layerNode.put("glyph_asset_id", layer.glyphAssetId());
            else layerNode.put("glyph_bank_uuid", layer.glyphBankUuid());
            layerNode.put("tile_size", layer.tileSize());
            layerNode.put("parallax_factor_x", layer.parallaxFactorX());
            layerNode.put("parallax_factor_y", layer.parallaxFactorY());
            layerNode.put("width", layer.width());
            layerNode.put("height", layer.height());
            final var tilesNode = layerNode.putArray("tiles");
            for (ScenePackTileRequest tile : layer.tiles()) {
                final var tileNode = tilesNode.addObject();
                tileNode.put("active", tile.active());
                if (tile.artifactId() == null) tileNode.put("glyph_id", tile.glyphId());
                else tileNode.put("artifact_id", tile.artifactId());
                if (tile.paletteRef() == null) tileNode.put("palette_id", tile.paletteId());
                else tileNode.put("palette_ref", tile.paletteRef());
                tileNode.put("flip_x", tile.flipX());
                tileNode.put("flip_y", tile.flipY());
            }
        }
        mapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), root);
    }

    private int resolveGlyphAssetId(
            ProjectReference projectReference, AssetStudioSceneLayerBinding binding) {
        // UUID-bound layers acquire their runtime asset ID only when the packer captures the pack
        // set.
        if (binding.glyphBankUuid() != null) return 0;
        String tilesetAssetRoot = binding.tilesetAssetRoot();
        try {
            return glyphAssetResolver.resolveGlyphAssetId(projectReference, tilesetAssetRoot);
        } catch (IOException exception) {
            return -1;
        }
    }

    private int resolveTileSize(
            ProjectReference projectReference, AssetStudioSceneLayerBinding binding) {
        String tilesetAssetRoot = binding.tilesetAssetRoot();
        final Path declarationPath =
                projectReference
                        .rootPath()
                        .resolve("assets")
                        .resolve(tilesetAssetRoot)
                        .resolve("asset.json")
                        .toAbsolutePath()
                        .normalize();
        if (!Files.isRegularFile(declarationPath)) {
            return -1;
        }
        try {
            final JsonNode root = mapper.readTree(declarationPath.toFile());
            if (binding.glyphBankUuid() != null
                    && !binding.glyphBankUuid().equals(root.path("asset_uuid").textValue()))
                return -1;
            final String value =
                    root.path("output")
                            .path("metadata")
                            .path("tile_size")
                            .asText("")
                            .trim()
                            .toLowerCase();
            return switch (value) {
                case "8x8" -> 8;
                case "16x16" -> 16;
                case "32x32" -> 32;
                case "64x64" -> 64;
                case "128x128" -> 128;
                default -> -1;
            };
        } catch (IOException exception) {
            return -1;
        }
    }

    private AssetWorkspaceSceneBankValidation validationState(List<AssetDiagnostic> diagnostics) {
        if (diagnostics.stream().anyMatch(AssetDiagnostic::blocking)) {
            return new AssetWorkspaceSceneBankValidation(
                    AssetWorkspaceSceneBankStatus.VALIDATION_FAILED, false, false, "", "", "");
        }
        return new AssetWorkspaceSceneBankValidation(
                AssetWorkspaceSceneBankStatus.READY, false, false, "", "", "");
    }

    private String messageFor(AssetWorkspaceSceneBankValidation validation) {
        return switch (validation.status()) {
            case NOT_APPLICABLE -> "";
            case PENDING_VALIDATION, VALIDATED_PENDING_ACCEPTANCE ->
                    "Scene Bank canonical workflow no longer uses validation/acceptance staging.";
            case READY -> "Scene Bank canonical scene is ready.";
            case VALIDATION_FAILED -> "Scene Bank validation failed.";
        };
    }

    private AssetDiagnostic error(String message, Path path) {
        return new AssetDiagnostic("ERROR", "STRUCTURAL", message, path, true);
    }

    @FunctionalInterface
    interface SceneBankGlyphAssetResolver {
        int resolveGlyphAssetId(ProjectReference projectReference, String tilesetAssetRoot)
                throws IOException;
    }

    private record SceneLayerRuntimeDefaults(int glyphAssetId, int tileSize, String bankUuid) {}
}
