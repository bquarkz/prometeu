package p.studio.compiler.workspaces;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import p.animation.AnimationCodec;
import p.animation.AnimationDocument;
import p.animation.AnimationRevision;
import p.animation.AnimationSource;
import p.animation.AnimationValidator;
import p.animation.GlyphBankLayoutSource;
import p.assets.AssetNamespace;
import p.packer.messages.assets.PublishedBankMembers;
import p.studio.api.project.EditorScene;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.project.SceneTilemapCatalog;
import p.studio.utilities.structures.ReadOnlyList;

public final class AssetSurfaceContextLoader {
    private static final Path REGISTRY_PATH = Path.of("assets", ".prometeu", "index.json");

    private final ObjectMapper mapper;
    private final GlyphBankLayoutSource layouts;

    public AssetSurfaceContextLoader() {
        this(new ObjectMapper(), null);
    }

    AssetSurfaceContextLoader(final ObjectMapper mapper) {
        this(mapper, null);
    }

    public AssetSurfaceContextLoader(GlyphBankLayoutSource layouts) {
        this(new ObjectMapper(), layouts);
    }

    private AssetSurfaceContextLoader(ObjectMapper mapper, GlyphBankLayoutSource layouts) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.layouts = layouts;
    }

    public FESurfaceContext load(Path projectRoot, FrontendProvider provider) {
        return load(projectRoot, provider, null);
    }

    public FESurfaceContext load(
            Path projectRoot, FrontendProvider provider, ScenePlayComposition scenePlay) {
        return load(projectRoot, provider, scenePlay, false);
    }

    public FESurfaceContext load(
            Path projectRoot,
            FrontendProvider provider,
            ScenePlayComposition scenePlay,
            boolean allowIncompleteAuthoring) {
        return loadInternal(
                projectRoot, provider, scenePlay, allowIncompleteAuthoring, false, null, null);
    }

    public FESurfaceContext load(
            Path projectRoot,
            FrontendProvider provider,
            ScenePlayComposition scenePlay,
            boolean allowIncompleteAuthoring,
            Map<Path, String> capturedScenes) {
        return loadInternal(
                projectRoot,
                provider,
                scenePlay,
                allowIncompleteAuthoring,
                false,
                null,
                Map.copyOf(capturedScenes));
    }

    public FESurfaceContext loadForSourceDiagnostics(
            Path projectRoot, FrontendProvider provider, ScenePlayComposition scenePlay) {
        return loadForSourceDiagnostics(projectRoot, provider, scenePlay, null);
    }

    public FESurfaceContext loadForSourceDiagnostics(
            Path projectRoot,
            FrontendProvider provider,
            ScenePlayComposition scenePlay,
            List<FrontendSourceDocument> sources) {
        return new FESurfaceContext(
                loadInternal(projectRoot, provider, scenePlay, false, true, sources, null)
                        .assets());
    }

    private FESurfaceContext loadInternal(
            Path projectRoot,
            FrontendProvider provider,
            ScenePlayComposition scenePlay,
            boolean allowIncompleteAuthoring,
            boolean sourceDiagnostics,
            List<FrontendSourceDocument> sources,
            Map<Path, String> capturedScenes) {
        Objects.requireNonNull(provider, "provider");
        final var registryPath =
                Objects.requireNonNull(projectRoot, "projectRoot")
                        .toAbsolutePath()
                        .normalize()
                        .resolve(REGISTRY_PATH);
        if (scenePlay == null && !Files.isRegularFile(registryPath)) {
            return FESurfaceContext.empty();
        }
        try {
            final var document =
                    Files.isRegularFile(registryPath)
                            ? mapper.readValue(registryPath.toFile(), RegistryDocument.class)
                            : null;
            final var addressables = new ArrayList<Addressable>();
            final var animations = new ArrayList<AnimationSource>();
            var publishedRoots = new HashMap<String, String>();
            var publication = new ArenaBankPublication(mapper);
            var targets = new HashMap<String, List<FESurfaceContext.AssetTarget>>();
            if (document != null && document.assets != null) {
                for (final var asset : document.assets) {
                    if (asset == null) continue;
                    var relativeRoot = normalizeAssetRoot(asset.root());
                    if (relativeRoot.isEmpty())
                        throw new AssetReadException(
                                "E_ASSET_MANIFEST", "Asset registry root must not be blank");
                    if (!isIncludedInBuild(asset)) {
                        var address = "assets." + relativeRoot.replace('/', '.');
                        publication.register(
                                asset.assetId(),
                                asset.assetUuid(),
                                address,
                                null,
                                false,
                                false,
                                null);
                        indexTarget(
                                targets,
                                asset.assetUuid(),
                                asset.assetId(),
                                false,
                                null,
                                address,
                                null);
                        continue;
                    }
                    var bankRoot =
                            projectRoot
                                    .toAbsolutePath()
                                    .normalize()
                                    .resolve("assets")
                                    .resolve(relativeRoot);
                    var manifest = bankRoot.resolve("asset.json");
                    var doc =
                            readAssetManifest(
                                    manifest,
                                    registryPath.getParent().getParent(),
                                    asset.assetId());
                    var declaredUuid = doc.path("asset_uuid").textValue();
                    var family = doc.path("type").asText().trim();
                    var namespace = AssetNamespace.fromManifestType(family);
                    var address = namespace.address(relativeRoot);
                    String previous = publishedRoots.putIfAbsent(address, relativeRoot);
                    if (previous != null) {
                        throw new AssetReadException(
                                "E_ASSET_MANIFEST",
                                "Duplicate address "
                                        + address
                                        + " for "
                                        + previous
                                        + " and "
                                        + relativeRoot);
                    }
                    String legacy = namespace.legacyAddress(relativeRoot);
                    // Typed ROM references resolve registry UUIDs and diagnose ambiguity at the
                    // referencing field.
                    if (!"rom".equalsIgnoreCase(family)
                            && asset.assetUuid() != null
                            && declaredUuid != null
                            && !asset.assetUuid().equalsIgnoreCase(declaredUuid)) {
                        throw new AssetReadException(
                                "E_ASSET_MANIFEST",
                                "Asset UUID differs from registry at " + manifest);
                    }
                    var assetUuid = asset.assetUuid() == null ? declaredUuid : asset.assetUuid();
                    boolean published =
                            !"glyph_bank".equalsIgnoreCase(family)
                                    || !doc.path("artifacts").isEmpty();
                    publication.register(
                            asset.assetId(),
                            assetUuid,
                            address,
                            family,
                            published,
                            doc.at("/preload/enabled").asBoolean(),
                            bankRoot);
                    if ("rom".equalsIgnoreCase(family)) {
                        var model = doc.path("model");
                        var fields = doc.path("values");
                        var authoring = doc.path("authoring");
                        boolean projected = !authoring.isMissingNode();
                        if (!model.isTextual()
                                || model.asText().isBlank()
                                || (projected
                                        ? !authoring.isObject()
                                                || authoring.isEmpty()
                                                || !fields.isMissingNode()
                                        : !fields.isObject())) {
                            throw new AssetReadException(
                                    "E_ROM_ASSET_MODEL",
                                    "Invalid ROM model or values for asset ID "
                                            + asset.assetId()
                                            + " at "
                                            + manifest);
                        }
                        var values = new LinkedHashMap<String, Object>();
                        fields.properties()
                                .forEach(field ->
                                        values.put(
                                                field.getKey(),
                                                mapper.convertValue(
                                                        field.getValue(), Object.class)));
                        indexTarget(
                                targets,
                                assetUuid,
                                asset.assetId(),
                                true,
                                model.asText(),
                                address,
                                null);
                        var binding = new LinkedHashMap<String, Object>();
                        authoring
                                .properties()
                                .forEach(field ->
                                        binding.put(
                                                field.getKey(),
                                                mapper.convertValue(
                                                        field.getValue(), Object.class)));
                        addressables.add(
                                new Addressable(
                                        address,
                                        asset.assetId(),
                                        model.asText(),
                                        values,
                                        binding,
                                        null,
                                        true,
                                        Map.of(),
                                        Map.of(),
                                        legacy));
                        continue;
                    }
                    indexTarget(targets, assetUuid, asset.assetId(), true, null, address, family);
                    var aliases = new LinkedHashMap<String, Integer>();
                    var stable = new LinkedHashMap<String, Integer>();
                    try {
                        for (var member : PublishedBankMembers.read(mapper, bankRoot, doc).rows()) {
                            var prefix = member.route() + ":";
                            stable.put(prefix + member.id(), member.index());
                            for (var alias : member.aliases())
                                aliases.put(prefix + alias, member.index());
                        }
                    } catch (IOException | IllegalArgumentException invalid) {
                        throw new AssetReadException(
                                "E_ASSET_MANIFEST",
                                manifest + ": " + invalid.getMessage(),
                                invalid);
                    }
                    var metadata = new LinkedHashMap<String, Object>();
                    if ("glyph_bank".equalsIgnoreCase(family)) {
                        var tileSize = doc.at("/output/metadata/tile_size").asText("16x16");
                        metadata.put("tile_size", tileSize);
                    }
                    addressables.add(
                            new Addressable(
                                    address,
                                    asset.assetId(),
                                    null,
                                    metadata,
                                    Map.of(),
                                    family,
                                    true,
                                    aliases,
                                    stable,
                                    legacy));
                    var definition = bankRoot.resolve(AnimationDocument.FILE_NAME);
                    if (!sourceDiagnostics && Files.isRegularFile(definition)) {
                        if (layouts == null)
                            throw new IllegalStateException(
                                    "E_ANIMATION_LAYOUT_RESOLVER: included animation bank requires GlyphBankLayoutSource");
                        String text = Files.readString(definition, StandardCharsets.UTF_8);
                        var animation = new AnimationCodec().decode(text);
                        var uuid = UUID.fromString(animation.bankAssetUuid());
                        var bank = layouts.resolve(projectRoot, uuid);
                        if (!bank.assetRoot().toRealPath().equals(bankRoot.toRealPath()))
                            throw new IllegalArgumentException(
                                    "Animation UUID does not identify its containing registered bank");
                        new AnimationValidator().requireValid(animation, bank);
                        String projectName =
                                mapper.readTree(projectRoot.resolve("prometeu.json").toFile())
                                        .path("name")
                                        .asText();
                        animations.add(
                                new AnimationSource(
                                        projectName,
                                        projectRoot.toAbsolutePath().normalize(),
                                        definition,
                                        AnimationRevision.of(text),
                                        animation,
                                        bank));
                    }
                }
            }
            var maps =
                    capturedScenes == null
                            ? null
                            : ProjectSceneFiles.capturedWithSchemas(
                                            projectRoot, Map.of(), capturedScenes)
                                    .stream()
                                    .collect(
                                            Collectors.toUnmodifiableMap(
                                                    EditorScene::name,
                                                    EditorScene::authoredTilemaps));
            var sceneAssets =
                    maps == null
                            ? SceneTilemapCatalog.read(projectRoot)
                            : SceneTilemapCatalog.read(projectRoot, maps);
            for (var generated : sceneAssets) {
                var uuid = generated.map().id().toString();
                var address = AssetNamespace.SCENE_BANK.address(generated.root());
                indexTarget(targets, uuid, generated.assetId(), true, null, address, "scene_bank");
                addressables.add(
                        new Addressable(
                                address,
                                generated.assetId(),
                                null,
                                Map.of(),
                                Map.of(),
                                "scene_bank",
                                true,
                                Map.of(),
                                Map.of()));
            }
            var surface =
                    new FESurfaceContext(
                            ReadOnlyList.wrap(addressables),
                            ReadOnlyList.wrap(animations),
                            targets,
                            scenePlay,
                            publication);
            if (scenePlay == null
                    && addressables.stream().noneMatch(asset -> !asset.authoring().isEmpty()))
                return surface;
            try {
                return capturedScenes != null
                        ? provider.projectAuthoredRom(projectRoot, surface, capturedScenes)
                        : sourceDiagnostics && sources != null
                                ? provider.projectAuthoredRom(projectRoot, surface, sources)
                                : provider.projectAuthoredRom(projectRoot, surface);
            } catch (IllegalArgumentException | UncheckedIOException failure) {
                if (allowIncompleteAuthoring) return surface;
                throw new AssetReadException("E_ROM_AUTHORING", failure.getMessage(), failure);
            }
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Unable to load asset surface registry: " + registryPath, exception);
        }
    }

    private static void indexTarget(
            Map<String, List<FESurfaceContext.AssetTarget>> targets,
            String uuid,
            int id,
            boolean included,
            String model,
            String address,
            String bankFamily) {
        if (uuid != null && !uuid.isBlank()) {
            targets.computeIfAbsent(uuid.toLowerCase(Locale.ROOT), ignored -> new ArrayList<>())
                    .add(
                            new FESurfaceContext.AssetTarget(
                                    id, included, model, address, bankFamily));
        }
    }

    private JsonNode readAssetManifest(Path manifest, Path assetsRoot, int assetId) {
        String location = "asset ID " + assetId + " at " + manifest;
        try {
            var realPath = manifest.toRealPath();
            if (!realPath.startsWith(assetsRoot.toRealPath())) {
                throw new AssetReadException(
                        "E_ASSET_MANIFEST", "Manifest escapes the asset directory for " + location);
            }
            var source = Files.readAllBytes(realPath);
            JsonNode doc =
                    mapper.readerFor(JsonNode.class)
                            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .readValue(source);
            if (doc == null
                    || !doc.path("type").isTextual()
                    || doc.path("type").asText().isBlank()) {
                throw new AssetReadException(
                        "E_ASSET_MANIFEST",
                        "Expected a manifest with an asset type for " + location);
            }
            if ("rom".equalsIgnoreCase(doc.path("type").asText().trim())) {
                try (var parser = mapper.getFactory().createParser(source)) {
                    parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
                    try {
                        while (parser.nextToken() != null) {
                            /* check original object members */
                        }
                    } catch (JsonParseException invalid) {
                        throw new AssetReadException(
                                "E_ROM_ASSET_FIELD",
                                location
                                        + " "
                                        + parser.getParsingContext().pathAsPointer()
                                        + ": "
                                        + invalid.getOriginalMessage(),
                                invalid);
                    }
                }
            }
            return doc;
        } catch (IOException failure) {
            throw new AssetReadException(
                    "E_ASSET_MANIFEST",
                    "Unable to read " + location + ": " + failure.getMessage(),
                    failure);
        }
    }

    public static final class AssetReadException extends IllegalArgumentException {
        private final String code;

        AssetReadException(String code, String message) {
            this(code, message, null);
        }

        AssetReadException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private boolean isIncludedInBuild(final RegistryAssetDocument asset) {
        return asset.includedInBuild() == null || asset.includedInBuild();
    }

    public static String normalizeAssetRoot(final String root) {
        if (root == null) {
            return "";
        }
        final var trimmed = root.trim().replace('\\', '/');
        final List<String> segments = new ArrayList<>();
        for (final var rawSegment : trimmed.split("/")) {
            final var segment = rawSegment.trim();
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                throw new IllegalStateException("Asset root escapes trusted boundary: " + root);
            }
            segments.add(segment);
        }
        return String.join("/", segments);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RegistryDocument(@JsonProperty("assets") List<RegistryAssetDocument> assets) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RegistryAssetDocument(
            @JsonProperty("asset_id") int assetId,
            @JsonProperty("asset_uuid") String assetUuid,
            @JsonProperty("root") String root,
            @JsonProperty("included_in_build") Boolean includedInBuild) {}
}
