package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import javax.imageio.ImageIO;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerGlyphBankLayoutDTO.Glyph;
import p.packer.messages.GetGlyphBankLayoutRequest;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.assets.metadata.*;
import p.studio.api.project.ProjectReference;
import p.studio.core.assets.DefaultAssetCapacityPolicy;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.assets.PackerAssetDetails;
import p.studio.core.assets.scene.SceneBankWorkflowService;

/** Calls the existing asset commands and canonical scene emitter on the candidate workspace. */
final class AssetBatchMutations {
    private final AssetCommands commands;
    private final AssetCatalog catalog;
    private final AssetMetadataService metadata;
    private final ObjectMapper json;
    private final AssetPngSources sources;
    private final PackerWorkspaceService packer;
    private final Map<AssetReference, AssetSummary> groupAssets = new HashMap<>();

    AssetBatchMutations(
            AssetCommands commands,
            AssetCatalog catalog,
            AssetMetadataService metadata,
            ObjectMapper json,
            AssetPngSources sources,
            PackerWorkspaceService packer) {
        this.commands = commands;
        this.catalog = catalog;
        this.metadata = metadata;
        this.json = json;
        this.sources = sources;
        this.packer = packer;
    }

    AssetSummary asset(ProjectReference project, AssetReference reference) {
        return catalog.list(project, false).stream()
                .filter(a -> a.matches(reference, project.rootPath().resolve("assets")))
                .findFirst()
                .orElseThrow(
                        () -> new IllegalArgumentException("Unknown asset: " + reference.value()));
    }

    AssetSummary groupAsset(AssetReference reference) {
        return groupAssets.get(reference);
    }

    void apply(ProjectReference original, ProjectReference stage, Mutation mutation)
            throws Exception {
        AssetReference protectedBank =
                switch (mutation) {
                    case DeleteGlyphBank c -> c.bank();
                    case MoveGlyphBank c -> c.bank();
                    case EditGlyphPalette c -> c.bank();
                    case DeleteGlyphPalette c -> c.bank();
                    case EditGlyphGroup c -> c.bank();
                    case EditGlyphProperties c -> c.bank();
                    case LibraryGlyphs c -> c.bank();
                    case OrganizeGlyphs c -> c.bank();
                    case EditGlyphAtlas c -> c.bank();
                    case ImportPng c -> c.bank();
                    case ComposeBank c -> c.bank();
                    case ComposePalettes c -> c.bank();
                    case UpdateContract c -> c.bank();
                    case BuildParticipation c -> c.bank();
                    default -> null;
                };
        var protectedAsset = protectedBank == null ? null : asset(stage, protectedBank);
        if (protectedAsset != null && protectedAsset.family() == AssetFamily.GLYPH_BANK)
            GlyphBankLock.requireUnlocked(json, protectedAsset.root());
        switch (mutation) {
            case EditGlyphProperties c -> {
                var bank = protectedAsset;
                if (bank.family() != AssetFamily.GLYPH_BANK)
                    throw new IllegalArgumentException("Select a GlyphBank");
                var detailsPath =
                        AssetWorkspaceFiles.path(
                                stage.rootPath(),
                                stage.rootPath()
                                        .relativize(bank.root())
                                        .resolve("asset-details.studio.json")
                                        .toString());
                String description = "";
                if (Files.exists(detailsPath)) {
                    var saved = json.readTree(detailsPath.toFile());
                    if (saved.path("version").asInt() != 1
                            || !saved.path("name").isTextual()
                            || !saved.path("description").isTextual())
                        throw new IllegalArgumentException("Invalid asset details");
                    description = saved.path("description").asText();
                }
                var actualDetails =
                        new GlyphBanks.Details(bank.root().getFileName().toString(), description);
                var actualSettings =
                        new GlyphBanks.Settings(
                                metadata.read(bank.root(), bank.family()).glyphSpecialization(),
                                bank.preload(),
                                bank.buildParticipation() == AssetBuildParticipation.INCLUDED,
                                bank.registrationState() == AssetRegistrationState.REGISTERED);
                String publishedType =
                        json.readTree(bank.root().resolve("asset.json").toFile())
                                .path("output")
                                .path("metadata")
                                .path("specialization")
                                .asText("");
                if (!publishedType.isEmpty()
                        && !publishedType.equals(c.settings().specialization().packerValue()))
                    throw new IllegalArgumentException(
                            "Bank type cannot be changed after it is defined");
                if (!actualDetails.equals(c.expected())
                        || !actualSettings.equals(c.expectedSettings()))
                    throw new IllegalStateException("Asset properties changed; reopen the editor");
                if (!c.details().name().equals(actualDetails.name())
                        || c.details().description().length() > 4096
                        || c.settings().registered() != actualSettings.registered())
                    throw new IllegalArgumentException("Invalid asset properties");
                if (c.settings().included() && !actualSettings.registered())
                    throw new IllegalStateException(
                            "Register the bank before including it in the build");
                if (!c.details().equals(actualDetails))
                    AssetWorkspaceFiles.write(
                            json,
                            detailsPath,
                            Map.of(
                                    "version",
                                    1,
                                    "name",
                                    c.details().name(),
                                    "description",
                                    c.details().description()));
                if (c.settings().specialization() != actualSettings.specialization()
                        || c.settings().specialization().packerValue() != null) {
                    var result =
                            metadata.writeGlyphSpecialization(
                                    bank.root(), c.settings().specialization());
                    if (!result.successful()) throw new IllegalStateException(result.message());
                    var declarationPath = bank.root().resolve("asset.json");
                    var declaration = (ObjectNode) json.readTree(declarationPath.toFile());
                    var declarationMetadata =
                            (ObjectNode) declaration.path("output").path("metadata");
                    String specialization = c.settings().specialization().packerValue();
                    if (specialization == null) declarationMetadata.remove("specialization");
                    else declarationMetadata.put("specialization", specialization);
                    AssetWorkspaceFiles.write(json, declarationPath, declaration);
                }
                if (c.settings().preload() != actualSettings.preload()) {
                    var contract =
                            new PackerAssetDetails(packer, false).get(stage, bank.reference());
                    var codecFields = new LinkedHashMap<String, String>();
                    contract.codecConfigurationFieldsByCodec()
                            .forEach((codec, fields) ->
                                    fields.forEach(field -> {
                                        if (field.value() != null)
                                            codecFields.put(
                                                    codec + ":" + field.key(), field.value());
                                    }));
                    var metadataFields = new LinkedHashMap<String, String>();
                    contract.metadataFields()
                            .forEach(field -> {
                                if (field.value() != null)
                                    metadataFields.put(field.key(), field.value());
                            });
                    check(
                            commands.updateContract(
                                    stage,
                                    bank.reference(),
                                    c.settings().preload(),
                                    contract.outputCodec(),
                                    codecFields,
                                    metadataFields));
                }
                if (c.settings().included() != actualSettings.included())
                    check(
                            commands.updateBuildParticipation(
                                    stage, bank.reference(), c.settings().included()));
            }
            case EditGlyphAtlas c -> {
                var bank = asset(stage, c.bank());
                if (bank.family() != AssetFamily.GLYPH_BANK)
                    throw new IllegalArgumentException("Select a GlyphBank");
                var manifest = json.readTree(bank.root().resolve("asset.json").toFile());
                String size =
                        manifest.path("output").path("metadata").path("tile_size").asText("16x16");
                int capacity =
                        new DefaultAssetCapacityPolicy()
                                .maxArtifactsForGlyphBank(Map.of("tile_size", size));
                var entries = new ArrayList<GlyphBanks.Entry>();
                var existing = new HashSet<String>();
                manifest.path("artifacts")
                        .forEach(a -> {
                            String path = a.path("file").asText();
                            existing.add(path);
                            entries.add(
                                    new GlyphBanks.Entry(
                                            a.path("artifact_id").asText(),
                                            a.path("index").asInt(),
                                            path,
                                            null,
                                            null,
                                            ""));
                        });
                if (c.expectedPixels() != null
                        ? !StudioGlyphLayout.readPixels(json, bank.root(), entries, capacity)
                                .equals(c.expectedPixels())
                        : !StudioGlyphLayout.read(json, bank.root(), entries, capacity)
                                .equals(c.expected()))
                    throw new IllegalStateException("Atlas changed since it was opened");
                if (c.paths().size() > capacity || !c.paths().containsAll(c.copies().keySet()))
                    throw new IllegalArgumentException("Invalid atlas composition");
                for (var entry : c.copies().entrySet()) {
                    if (!existing.contains(entry.getValue()) || existing.contains(entry.getKey()))
                        throw new IllegalArgumentException(
                                "Invalid atlas copy source or destination");
                    var source =
                            AssetWorkspaceFiles.path(
                                    stage.rootPath(),
                                    stage.rootPath()
                                            .relativize(bank.root())
                                            .resolve(entry.getValue())
                                            .toString());
                    var target =
                            AssetWorkspaceFiles.path(
                                    stage.rootPath(),
                                    stage.rootPath()
                                            .relativize(bank.root())
                                            .resolve(entry.getKey())
                                            .toString());
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                        throw new IllegalStateException("Atlas copy destination already exists");
                    Files.copy(source, target);
                }
                long pixels = 0;
                for (String path : c.paths()) {
                    var image =
                            ImageIO.read(
                                    AssetWorkspaceFiles.path(
                                                    stage.rootPath(),
                                                    stage.rootPath()
                                                            .relativize(bank.root())
                                                            .resolve(path)
                                                            .toString())
                                            .toFile());
                    if (image == null) throw new IllegalArgumentException("Invalid glyph image");
                    pixels += (long) image.getWidth() * image.getHeight();
                }
                if (pixels > 262144)
                    throw new IllegalArgumentException(
                            "The complete selection exceeds the bank pixel budget");
                if (c.paths().stream()
                        .anyMatch(
                                path -> !existing.contains(path) && !c.copies().containsKey(path)))
                    throw new IllegalArgumentException("Unknown atlas entry");
                catalog.list(stage, false);
                check(commands.applyBankComposition(stage, c.bank(), c.paths()));
                new LibraryGlyphEdits(json, commands, catalog, metadata, packer)
                        .reconcileColors(stage, bank);
                var updated = json.readTree(bank.root().resolve("asset.json").toFile());
                var ids = new HashSet<String>();
                updated.path("artifacts").forEach(a -> ids.add(a.path("artifact_id").asText()));
                if (c.positionsPixels() != null) {
                    var updatedEntries = new ArrayList<GlyphBanks.Entry>();
                    updated.path("artifacts")
                            .forEach(a ->
                                    updatedEntries.add(
                                            new GlyphBanks.Entry(
                                                    a.path("artifact_id").asText(),
                                                    a.path("index").asInt(),
                                                    a.path("file").asText(),
                                                    null,
                                                    null,
                                                    "")));
                    StudioGlyphLayout.validate(
                            c.positionsPixels(),
                            StudioGlyphLayout.dimensions(bank.root(), updatedEntries));
                    AssetWorkspaceFiles.write(
                            json,
                            bank.root().resolve(StudioGlyphLayout.FILE),
                            StudioGlyphLayout.pixelDocument(c.positionsPixels()));
                } else {
                    if (!ids.equals(c.positions().keySet())
                            || new HashSet<>(c.positions().values()).size() != ids.size()
                            || c.positions().values().stream()
                                    .anyMatch(
                                            n -> n == null || n < 0 || n >= GlyphBanks.ATLAS_SLOTS))
                        throw new IllegalArgumentException("Invalid atlas positions");
                    var updatedEntries = new ArrayList<GlyphBanks.Entry>();
                    updated.path("artifacts")
                            .forEach(a ->
                                    updatedEntries.add(
                                            new GlyphBanks.Entry(
                                                    a.path("artifact_id").asText(),
                                                    a.path("index").asInt(),
                                                    a.path("file").asText(),
                                                    null,
                                                    null,
                                                    "")));
                    AssetWorkspaceFiles.write(
                            json,
                            bank.root().resolve(StudioGlyphLayout.FILE),
                            StudioGlyphLayout.legacyDocument(
                                    json,
                                    bank.root(),
                                    entries,
                                    updatedEntries,
                                    capacity,
                                    c.positions()));
                }
            }
            case DeleteGlyphBank c -> deleteBank(stage, c.bank(), AssetFamily.GLYPH_BANK);
            case DeleteSoundBank c -> deleteBank(stage, c.bank(), AssetFamily.SOUND_BANK);
            case MoveGlyphBank c -> {
                var originalBank = asset(stage, c.bank());
                if (originalBank.family() != AssetFamily.GLYPH_BANK)
                    throw new IllegalArgumentException("Select a GlyphBank");
                if (c.details() != null) {
                    var detailsFile = originalBank.root().resolve("asset-details.studio.json");
                    String description =
                            Files.exists(detailsFile)
                                    ? json.readTree(detailsFile.toFile())
                                            .path("description")
                                            .asText()
                                    : "";
                    if (!new GlyphBanks.Details(
                                    originalBank.root().getFileName().toString(), description)
                            .equals(c.expectedDetails()))
                        throw new IllegalStateException("Asset details changed; reopen the editor");
                    if (!Path.of(c.destination())
                                    .getFileName()
                                    .toString()
                                    .equals(c.details().name())
                            || c.details().description().length() > 4096)
                        throw new IllegalArgumentException("Invalid asset details");
                }
                String previous =
                        stage.rootPath()
                                .resolve("assets")
                                .relativize(originalBank.root())
                                .toString()
                                .replace('\\', '/');
                for (var source : c.sources()) {
                    var edit = AssetWorkspaceFiles.sourceEdit(stage.rootPath(), source);
                    Files.write(stage.rootPath().resolve(edit.path()), edit.content());
                }
                check(commands.move(stage, c.bank(), c.destination()));
                if (c.details() != null) {
                    var target =
                            AssetWorkspaceFiles.path(
                                    stage.rootPath(),
                                    "assets/" + c.destination() + "/asset-details.studio.json");
                    AssetWorkspaceFiles.write(
                            json,
                            target,
                            Map.of(
                                    "version",
                                    1,
                                    "name",
                                    c.details().name(),
                                    "description",
                                    c.details().description()));
                }
                for (var consumer : catalog.list(stage, false))
                    if (consumer.family() == AssetFamily.SCENE_BANK) {
                        var path = consumer.root().resolve("scene-bank.studio.json");
                        if (!Files.exists(path)) continue;
                        var document = json.readTree(path.toFile());
                        boolean changed = false;
                        for (var layer : document.path("layers"))
                            if (!layer.has("glyph_bank_uuid")
                                    && layer.path("tileset_asset_root").asText().equals(previous)) {
                                ((ObjectNode) layer).put("tileset_asset_root", c.destination());
                                changed = true;
                            }
                        if (changed) {
                            AssetWorkspaceFiles.write(json, path, document);
                            new SceneBankWorkflowService(catalog, json)
                                    .writeComposition(
                                            stage,
                                            consumer.root(),
                                            metadata.read(consumer.root(), consumer.family())
                                                    .sceneBankMetadata());
                        }
                    }
            }
            case EditGlyphPalette c ->
                    new LibraryPaletteEdits(json, commands, catalog, metadata, packer)
                            .apply(stage, c);
            case DeleteGlyphPalette c ->
                    new LibraryPaletteEdits(json, commands, catalog, metadata, packer)
                            .delete(stage, protectedAsset, c);
            case EditGlyphGroup c -> {
                groupAssets.put(c.bank(), protectedAsset);
                new LibraryGlyphEdits(json, commands, catalog, metadata, packer)
                        .editGroup(stage, protectedAsset, c);
            }
            case LibraryGlyphs c ->
                    new LibraryGlyphEdits(json, commands, catalog, metadata, packer)
                            .append(stage, c.bank(), c.sourceId(), c.cropIds());
            case RefreshLibraryGlyphs c -> {
                if (c.imported() != null)
                    new FileImageLibrary(stage.rootPath(), path -> () -> {}).confirm(c.imported());
                new LibraryGlyphEdits(json, commands, catalog, metadata, packer)
                        .refresh(stage, c.sourceId());
            }
            case OrganizeGlyphs c -> {
                check(commands.applyBankComposition(stage, c.bank(), c.paths()));
                var edits = new LibraryGlyphEdits(json, commands, catalog, metadata, packer);
                var bank = edits.bank(stage, c.bank());
                edits.reconcileColors(stage, bank);
            }
            case CreateBank c -> {
                if (c.family() != AssetFamily.GLYPH_BANK && c.family() != AssetFamily.SCENE_BANK)
                    throw new IllegalArgumentException(
                            "This wave supports glyph and scene authoring");
                check(
                        commands.create(
                                stage,
                                c.relativeRoot(),
                                c.name(),
                                c.family(),
                                c.outputFormat(),
                                c.outputCodec(),
                                c.preload()));
            }
            case RegisterBank r -> check(commands.register(stage, r.bank()));
            case ImportPng i -> {
                var bank = asset(stage, i.bank());
                if (bank.family() != AssetFamily.GLYPH_BANK)
                    throw new IllegalArgumentException("PNG import requires a glyph bank");
                String relative =
                        stage.rootPath()
                                .relativize(bank.root())
                                .resolve(i.destination())
                                .toString();
                Path destination = AssetWorkspaceFiles.path(stage.rootPath(), relative);
                byte[] bytes = sources.bytes(original.rootPath(), i.source());
                Files.createDirectories(destination.getParent());
                Files.write(destination, bytes);
                var declaration = json.readTree(bank.root().resolve("asset.json").toFile());
                var selected = new ArrayList<String>();
                declaration.path("artifacts").forEach(a -> selected.add(a.path("file").asText()));
                if (selected.contains(i.destination()))
                    check(commands.applyBankComposition(stage, bank.reference(), selected));
            }
            case ComposeBank c -> {
                var bank = asset(stage, c.bank());
                if (bank.family() != AssetFamily.GLYPH_BANK)
                    throw new IllegalArgumentException("PNG composition requires a glyph bank");
                for (String path : c.selectedPaths())
                    AssetWorkspaceFiles.path(
                            stage.rootPath(),
                            stage.rootPath().relativize(bank.root()).resolve(path).toString());
                check(commands.applyBankComposition(stage, bank.reference(), c.selectedPaths()));
            }
            case ComposePalettes p -> {
                var bank = asset(stage, p.bank());
                if (bank.family() != AssetFamily.GLYPH_BANK)
                    throw new IllegalArgumentException("Palette composition requires a glyph bank");
                check(
                        commands.applyPaletteOverhauling(
                                stage,
                                bank.reference(),
                                p.palettes().stream()
                                        .map(palette ->
                                                Map.<String, Object>of(
                                                        "index",
                                                        palette.index(),
                                                        "rgba8888",
                                                        palette.rgba8888()))
                                        .toList()));
            }
            case ComposeTilemap c -> {
                var bank = asset(stage, c.bank());
                if (bank.family() != AssetFamily.SCENE_BANK)
                    throw new IllegalArgumentException("Scene composition requires a scene bank");
                var previous =
                        metadata.read(bank.root(), AssetFamily.SCENE_BANK).sceneBankMetadata();
                var layers = new ArrayList<AssetStudioSceneLayerBinding>();
                int index = 1;
                for (var layer : c.layers()) {
                    var source = layer.glyphBank() == null ? null : asset(stage, layer.glyphBank());
                    if (source != null && source.family() != AssetFamily.GLYPH_BANK)
                        throw new IllegalArgumentException("Scene source must be a glyph bank");
                    String glyph =
                            source == null
                                    ? ""
                                    : stage.rootPath()
                                            .resolve("assets")
                                            .relativize(source.root())
                                            .toString();
                    boolean identityGlyphs = false;
                    var glyphs = new HashMap<String, Glyph>();
                    if (source != null
                            && layer.tiles().stream().anyMatch(AssetBatches.SceneTile::active)) {
                        identityGlyphs =
                                json.readTree(source.root().resolve("asset.json").toFile())
                                                .path("schema_version")
                                                .asInt()
                                        == 2;
                        var layout =
                                packer.getGlyphBankLayout(
                                        new GetGlyphBankLayoutRequest(
                                                new PackerProjectContext(
                                                        stage.name(), stage.rootPath()),
                                                UUID.fromString(source.assetUuid())));
                        layout.glyphs().forEach(g -> glyphs.put(g.artifactId(), g));
                    }
                    var palettes = new HashSet<String>();
                    if (source != null
                            && layer.tiles().stream().anyMatch(tile -> tile.paletteRef() != null))
                        metadata.scenePalettes(source.root())
                                .forEach(palette -> palettes.add(palette.id()));
                    var tiles = new ArrayList<AssetStudioSceneTile>();
                    for (var tile : layer.tiles()) {
                        if (!tile.active()) {
                            tiles.add(AssetStudioSceneTile.inactive(tile.paletteId()));
                            continue;
                        }
                        var owner = tile.artifact().bank();
                        if (source == null
                                || !(owner.equals(layer.glyphBank())
                                        || owner.equals(source.reference())
                                        || owner.equals(
                                                AssetReference.forRelativeAssetRoot(glyph))))
                            throw new IllegalArgumentException(
                                    "Tile artifact does not belong to its declared layer bank");
                        var selected = glyphs.get(tile.artifact().artifactId());
                        if (selected == null)
                            throw new IllegalArgumentException("Unknown scene tile artifact");
                        if (layer.tileSize() != 0 && layer.tileSize() != selected.width())
                            throw new IllegalArgumentException(
                                    "Tile geometry differs from the declared layer size");
                        if (tile.paletteRef() != null && !palettes.contains(tile.paletteRef()))
                            throw new IllegalArgumentException(
                                    "Unknown palette in layer bank: " + tile.paletteRef());
                        tiles.add(
                                new AssetStudioSceneTile(
                                        true,
                                        identityGlyphs ? 0 : selected.authoredIndex(),
                                        tile.paletteRef() == null ? tile.paletteId() : 0,
                                        tile.flipX(),
                                        tile.flipY(),
                                        tile.paletteRef(),
                                        identityGlyphs ? selected.artifactId() : null));
                    }
                    int defaultPalette =
                            previous == null
                                    ? 0
                                    : previous.layerBindings().get(index - 1).defaultPaletteId();
                    layers.add(
                            new AssetStudioSceneLayerBinding(
                                    layer.active(),
                                    index,
                                    "Layer " + index,
                                    layer.width(),
                                    layer.height(),
                                    "scene.tmx",
                                    glyph,
                                    layer.parallaxFactorX(),
                                    layer.parallaxFactorY(),
                                    defaultPalette,
                                    tiles,
                                    source == null ? null : source.assetUuid()));
                    index++;
                }
                var value =
                        new AssetStudioSceneBankMetadata(
                                layers.getFirst().width(),
                                layers.getFirst().height(),
                                4,
                                layers,
                                bank.root().resolve("scene-bank.studio.json"));
                var written = metadata.writeSceneBankMetadata(bank.root(), value);
                if (!written.successful()) throw new IllegalArgumentException(written.message());
                new SceneBankWorkflowService(catalog, json)
                        .writeComposition(stage, bank.root(), value);
            }
            case UpdateContract c -> {
                var bank = asset(stage, c.bank());
                var contractMetadata = new LinkedHashMap<>(c.metadataFields());
                if (bank.family() == AssetFamily.GLYPH_BANK) {
                    String existing =
                            json.readTree(bank.root().resolve("asset.json").toFile())
                                    .path("output")
                                    .path("metadata")
                                    .path("specialization")
                                    .asText("");
                    if (!existing.isEmpty()) {
                        String requested = contractMetadata.putIfAbsent("specialization", existing);
                        if (requested != null && !existing.equals(requested))
                            throw new IllegalArgumentException(
                                    "Bank type cannot be changed after it is defined");
                    }
                }
                check(
                        commands.updateContract(
                                stage,
                                bank.reference(),
                                c.preload(),
                                c.outputCodec(),
                                c.codecFields(),
                                contractMetadata));
                if (bank.family() == AssetFamily.GLYPH_BANK
                        && c.metadataFields().containsKey("specialization")) {
                    var type =
                            switch (c.metadataFields().get("specialization")) {
                                case "sprite" -> AssetStudioGlyphSpecialization.SPRITES;
                                case "tilemap" -> AssetStudioGlyphSpecialization.TILESET;
                                case "ui" -> AssetStudioGlyphSpecialization.UI;
                                default -> throw new IllegalArgumentException("Invalid bank type");
                            };
                    var result = metadata.writeGlyphSpecialization(bank.root(), type);
                    if (!result.successful()) throw new IllegalStateException(result.message());
                }
            }
            case BuildParticipation b ->
                    check(commands.updateBuildParticipation(stage, b.bank(), b.included()));
        }
    }

    private static void check(AssetMutationResult result) {
        if (result.status() != AssetOperationStatus.SUCCESS)
            throw new IllegalArgumentException(result.summary());
    }

    private static void check(AssetUpdateResult result) {
        if (!result.success()) throw new IllegalArgumentException(result.errorMessage());
    }

    private void deleteBank(ProjectReference stage, AssetReference reference, AssetFamily family)
            throws Exception {
        var bank = asset(stage, reference);
        if (bank.family() != family) throw new IllegalArgumentException("Bank type changed");
        check(commands.delete(stage, bank.reference()));
        Files.walkFileTree(
                bank.root(),
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (!dir.equals(bank.root()) && Files.exists(dir.resolve("asset.json")))
                            return FileVisitResult.SKIP_SUBTREE;
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                            throws IOException {
                        Files.delete(file);
                        return FileVisitResult.CONTINUE;
                    }
                });
    }
}
