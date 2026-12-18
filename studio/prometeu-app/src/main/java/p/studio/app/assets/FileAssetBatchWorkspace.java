package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Function;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.packer.messages.UpdateGlyphBankSettingsRequest;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.automation.*;
import p.studio.api.project.ProjectReference;
import p.studio.core.assets.*;
import p.studio.core.assets.metadata.AssetStudioMetadataService;

/** Durable request correlation over the packer's shared transactional project boundary. */
public final class FileAssetBatchWorkspace implements AssetBatchWorkspace {
    record Scope(String task, String request, Request parameters) {}

    record Commit(String task, String request, String batch, Revision expected) {}

    private final ObjectMapper json;
    private final PackerWorkspaceService packer;
    private final AssetCatalog catalog;
    private final AssetPngSources sources = new AssetPngSources();
    private final Function<ProjectReference, AssetBudgets.Snapshot> budgets;

    public FileAssetBatchWorkspace(
            ObjectMapper mapper,
            PackerWorkspaceService packer,
            Function<ProjectReference, AssetBudgets.Snapshot> budgets) {
        this.json = AssetBatchJson.mapper(mapper);
        this.packer = packer;
        this.catalog = new PackerAssetCatalog(packer);
        this.budgets = budgets;
    }

    private PackerProjectContext context(ProjectReference p) {
        return new PackerProjectContext(p.name(), p.rootPath());
    }

    private <T> T exclusive(ProjectReference p, Callable<T> work) {
        return packer.withProject(context(p), work);
    }

    private Path home(ProjectReference p) throws Exception {
        return AssetWorkspaceFiles.path(p.rootPath(), ".studio/asset-batches");
    }

    private Path batch(ProjectReference p, String id) throws Exception {
        UUID.fromString(id);
        return AssetWorkspaceFiles.path(p.rootPath(), ".studio/asset-batches/" + id);
    }

    private List<Path> batches(ProjectReference p) throws Exception {
        Path home = home(p);
        if (!Files.exists(home)) return List.of();
        try (var dirs = Files.list(home)) {
            return dirs.filter(
                            d -> {
                                if (Files.isSymbolicLink(d))
                                    throw new IllegalArgumentException(
                                            "Batch directory cannot be a symbolic link");
                                return Files.isDirectory(d);
                            })
                    .filter(d -> d.getFileName().toString().matches("[0-9a-f-]{36}"))
                    .sorted()
                    .toList();
        }
    }

    private <T> T read(Path path, Class<T> type) throws Exception {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path))
            throw new IllegalArgumentException("Batch record not found or unsafe");
        return json.readValue(path.toFile(), type);
    }

    @Override
    public List<AssetSummary> catalog(ProjectReference p) {
        return exclusive(p, () -> catalog.list(p, false));
    }

    @Override
    public List<ArtifactInfo> artifacts(ProjectReference p, AssetReference reference) {
        return exclusive(
                p,
                () -> {
                    var asset =
                            catalog.list(p, false).stream()
                                    .filter(a ->
                                            a.matches(reference, p.rootPath().resolve("assets")))
                                    .findFirst()
                                    .orElseThrow(() ->
                                            new IllegalArgumentException("Unknown glyph bank"));
                    if (asset.family() != AssetFamily.GLYPH_BANK)
                        throw new IllegalArgumentException(
                                "Artifact catalog requires a glyph bank");
                    var layout =
                            packer.getGlyphBankLayoutFromSnapshot(
                                    new p.packer.messages.GetGlyphBankLayoutRequest(
                                            context(p), UUID.fromString(asset.assetUuid())));
                    return layout.glyphs().stream()
                            .map(g ->
                                    new ArtifactInfo(
                                            new Artifact(asset.reference(), g.artifactId()),
                                            g.authoredIndex(),
                                            g.fingerprint(),
                                            g.imagePath().toString(),
                                            g.width(),
                                            g.height()))
                            .toList();
                });
    }

    @Override
    public List<ReferenceUse> references(ProjectReference p, AssetReference bank) {
        return exclusive(
                p,
                () -> {
                    var assets = catalog.list(p, false);
                    var asset =
                            assets.stream()
                                    .filter(a -> a.reference().equals(bank))
                                    .findFirst()
                                    .orElseThrow();
                    var references =
                            new AssetBatchReferences(
                                    catalog,
                                    new AssetStudioMetadataService(json, packer),
                                    packer,
                                    json);
                    return references.uses(p, references.glyphs(p, assets), assets).stream()
                            .filter(use -> use.target().bank().equals(asset.reference()))
                            .filter(use ->
                                    !(use.owner().equals(asset.reference())
                                            && use.location().contains("glyph-material.json#")))
                            .toList();
                });
    }

    @Override
    public Revision revision(ProjectReference p) {
        return exclusive(p, () -> AssetWorkspaceFiles.revision(p.rootPath()));
    }

    @Override
    public AssetDetailsSnapshot inspect(ProjectReference p, AssetReference bank) {
        return exclusive(p, () -> new PackerAssetDetails(packer, false).get(p, bank));
    }

    @Override
    public BankIndex<GlyphBanks.Composition> openGlyphBankIndex(ProjectReference project) {
        try {
            var index = packer.openGlyphBankIndex(context(project));
            return new BankIndex<>(
                    index.roots(),
                    paths ->
                            index.reader().apply(paths).stream()
                                    .map(row ->
                                            new GlyphBanks.Composition(
                                                    PackerAssetDetails.summary(row.summary()),
                                                    row.tileSize(),
                                                    row.selectedFiles()))
                                    .toList());
        } catch (UnsupportedOperationException unavailable) {
            return AssetBatchWorkspace.super.openGlyphBankIndex(project);
        }
    }

    @Override
    public boolean saveImageRecipe(
            ProjectReference project,
            ImageLibrary.Source expected,
            ImageLibrary.Source draft,
            Runnable confirmImage) {
        if (!expected.id().equals(draft.id()))
            throw new IllegalArgumentException("Image identity changed");
        return exclusive(
                project,
                () -> {
                    var next = new HashMap<String, ImageLibrary.Crop>();
                    for (var crop : draft.crops())
                        next.put(crop.id(), crop.pixels(draft.tileSize()));
                    var changed = new HashSet<String>();
                    for (var crop : expected.crops())
                        if (!crop.pixels(expected.tileSize()).equals(next.get(crop.id())))
                            changed.add(crop.id());

                    if (!changed.isEmpty()) {
                        var index = openGlyphBankIndex(project);
                        boolean refreshTiles = false;
                        for (var bank : index.roots()) {
                            var relative = project.rootPath().relativize(bank);
                            AssetWorkspaceFiles.path(
                                    project.rootPath(),
                                    relative.resolve(LibraryGlyphEdits.FILE).toString());
                            var links =
                                    LibraryGlyphEdits.links(json, bank).stream()
                                            .filter(link ->
                                                    link.sourceId().equals(draft.id())
                                                            && changed.contains(link.cropId()))
                                            .toList();
                            if (links.isEmpty()) continue;
                            var selected = new HashSet<String>();
                            var manifest =
                                    AssetWorkspaceFiles.path(
                                            project.rootPath(),
                                            relative.resolve("asset.json").toString());
                            json.readTree(manifest.toFile())
                                    .path("artifacts")
                                    .forEach(item -> selected.add(item.path("file").asText()));
                            for (var link : links) {
                                if (!selected.contains(link.path())) continue;
                                if (!next.containsKey(link.cropId()))
                                    throw new GlyphBanks.CropInUse(
                                            p.assets.AssetNamespace.GLYPH_BANK.address(
                                                    project.rootPath()
                                                            .resolve("assets")
                                                            .relativize(bank)
                                                            .toString()));
                                refreshTiles =
                                        true; // Moving or resizing an active crop needs the bank
                                // transaction.
                            }
                        }
                        if (refreshTiles) return false;
                    }
                    if (!samePixels(expected.bitmap(), draft.bitmap())) return false;
                    confirmImage.run();
                    return true;
                });
    }

    private static boolean samePixels(ImageLibrary.Bitmap a, ImageLibrary.Bitmap b) {
        if (a == null || b == null || a.width() != b.width() || a.height() != b.height())
            return false;
        if (a.rgba8888().equals(b.rgba8888())) return a.rows().equals(b.rows());
        // A PNG decoder may enumerate the same colours in a different order.
        for (int y = 0; y < a.height(); y++) {
            var left = a.rows().get(y);
            var right = b.rows().get(y);
            for (int x = 0; x < a.width(); x++)
                if (!a.rgba8888().get(left.get(x)).equals(b.rgba8888().get(right.get(x))))
                    return false;
        }
        return true;
    }

    @Override
    public List<GlyphBanks.Composition> glyphBankCompositions(ProjectReference project) {
        try {
            return packer.listGlyphBankCompositions(context(project)).stream()
                    .map(row ->
                            new GlyphBanks.Composition(
                                    PackerAssetDetails.summary(row.summary()),
                                    row.tileSize(),
                                    row.selectedFiles()))
                    .toList();
        } catch (UnsupportedOperationException unavailable) {
            return AssetBatchWorkspace.super.glyphBankCompositions(project);
        }
    }

    @Override
    public List<AssetDetailsSnapshot> inspectGlyphBanks(ProjectReference p) {
        return exclusive(
                p,
                () -> {
                    var assets = catalog.list(p, false);
                    var details = new PackerAssetDetails(packer, false);
                    return assets.stream()
                            .filter(a -> a.family() == AssetFamily.GLYPH_BANK)
                            .map(a -> details.getFromCurrentSnapshot(p, a.reference()))
                            .toList();
                });
    }

    private Path glyphRoot(ProjectReference project, AssetReference ref) {
        try {
            return packer.resolveGlyphBankRoot(
                    context(project), p.packer.messages.AssetReference.of(ref.value()));
        } catch (UnsupportedOperationException unavailable) {
            return catalog.list(project, false).stream()
                    .filter(a -> a.family() == AssetFamily.GLYPH_BANK && a.reference().equals(ref))
                    .findFirst()
                    .orElseThrow()
                    .root();
        }
    }

    @Override
    public boolean glyphBankLocked(ProjectReference p, AssetReference ref) {
        return exclusive(p, () -> GlyphBankLock.read(json, glyphRoot(p, ref)));
    }

    @Override
    public void setGlyphBankLocked(ProjectReference p, AssetReference ref, boolean locked) {
        exclusive(
                p,
                () -> {
                    var bank = glyphRoot(p, ref);
                    GlyphBankLock.write(json, p.rootPath(), bank, locked);
                    return null;
                });
    }

    private GlyphBanks.Details details(ProjectReference p, Path asset) throws Exception {
        var path =
                AssetWorkspaceFiles.path(
                        p.rootPath(),
                        p.rootPath()
                                .relativize(asset)
                                .resolve("asset-details.studio.json")
                                .toString());
        if (!Files.exists(path)) return new GlyphBanks.Details(asset.getFileName().toString(), "");
        var data = json.readTree(path.toFile());
        if (data.path("version").asInt() != 1
                || !data.path("name").isTextual()
                || !data.path("description").isTextual())
            throw new IllegalArgumentException("Invalid asset details");
        return new GlyphBanks.Details(
                asset.getFileName().toString(), data.path("description").asText());
    }

    @Override
    public GlyphBanks.Details glyphDetails(ProjectReference p, AssetReference ref) {
        return exclusive(p, () -> details(p, glyphRoot(p, ref)));
    }

    @Override
    public void saveGlyphDetails(
            ProjectReference p,
            AssetReference ref,
            GlyphBanks.Details expected,
            GlyphBanks.Details value) {
        exclusive(
                p,
                () -> {
                    var asset = glyphRoot(p, ref);
                    GlyphBankLock.requireUnlocked(json, asset);
                    if (!details(p, asset).equals(expected))
                        throw new IllegalStateException("Asset details changed; reopen the editor");
                    String name = value.name().trim();
                    String description = value.description();
                    if (!name.equals(asset.getFileName().toString()) || description.length() > 4096)
                        throw new IllegalArgumentException(
                                "Renaming requires the project relocation workflow; description must have at most 4096 characters");
                    var target =
                            AssetWorkspaceFiles.path(
                                    p.rootPath(),
                                    p.rootPath()
                                            .relativize(asset)
                                            .resolve("asset-details.studio.json")
                                            .toString());
                    AssetWorkspaceFiles.write(
                            json,
                            target,
                            Map.of("version", 1, "name", name, "description", description));
                    return null;
                });
    }

    @Override
    public boolean renameGlyphBank(
            ProjectReference project,
            Path expectedRoot,
            MoveGlyphBank move,
            EditGlyphProperties properties) {
        return exclusive(
                project,
                () -> {
                    Path root = project.rootPath();
                    Path source = glyphRoot(project, move.bank());
                    Path target = AssetWorkspaceFiles.path(root, "assets/" + move.destination());
                    if (!source.equals(expectedRoot))
                        throw new IllegalStateException("Bank moved; reopen the editor");
                    if (!source.getParent().equals(target.getParent())
                            || !move.bank().isAssetIdReference()) return false;
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                        throw new FileAlreadyExistsException(target.toString());
                    GlyphBankLock.requireUnlocked(json, source);
                    var rename = new GlyphBankRename(json, project, source, target);
                    List<PublishWorkspaceFilesRequest.Edit> settings = List.of();
                    if (properties != null) {
                        if (!move.bank().equals(properties.bank())
                                || !properties.expected().equals(move.expectedDetails())
                                || !target.getFileName().toString().equals(move.details().name()))
                            throw new IllegalArgumentException(
                                    "Bank rename does not match the edited sheet");
                        var settingsRequest =
                                settingsRequest(project, source, properties, move.details());
                        try {
                            settings = packer.prepareGlyphBankSettings(settingsRequest);
                        } catch (UnsupportedOperationException unavailable) {
                            return false;
                        }
                    }
                    var request = rename.prepare(move, settings);
                    if (request == null) return false;
                    publishRecoverably(root, request);
                    return true;
                });
    }

    private void publishRecoverably(Path root, PublishWorkspaceFilesRequest request) {
        try {
            packer.publishWorkspaceFiles(request);
        } catch (RuntimeException uncertain) {
            var journal =
                    root.resolve(".studio/asset-transactions").resolve(request.transactionId());
            if (!Files.isRegularFile(journal.resolve("commit"))) throw uncertain;
            if (!Files.isRegularFile(journal.resolve("done")))
                packer.publishWorkspaceFiles(request);
        }
    }

    @Override
    public boolean publishGlyphComposition(ProjectReference project, Mutation edit) {
        AssetReference reference =
                switch (edit) {
                    case LibraryGlyphs append -> append.bank();
                    case EditGlyphGroup group -> group.bank();
                    case EditGlyphPalette variant -> variant.bank();
                    case DeleteGlyphPalette variant -> variant.bank();
                    case EditGlyphAtlas atlas when atlas.copies().isEmpty() -> atlas.bank();
                    default ->
                            throw new IllegalArgumentException(
                                    "Expected a single glyph composition edit");
                };
        return exclusive(
                project,
                () -> {
                    Path bank = glyphRoot(project, reference);
                    GlyphBankLock.requireUnlocked(json, bank);
                    if (edit instanceof EditGlyphAtlas atlas && atlas.expectedPixels() != null) {
                        var manifest = json.readTree(bank.resolve("asset.json").toFile());
                        var entries = new ArrayList<GlyphBanks.Entry>();
                        manifest.path("artifacts")
                                .forEach(a ->
                                        entries.add(
                                                new GlyphBanks.Entry(
                                                        a.path("artifact_id").asText(),
                                                        a.path("index").asInt(),
                                                        a.path("file").asText(),
                                                        null,
                                                        null,
                                                        "")));
                        if (entries.stream()
                                .map(GlyphBanks.Entry::path)
                                .toList()
                                .equals(atlas.paths())) {
                            String size =
                                    manifest.path("output")
                                            .path("metadata")
                                            .path("tile_size")
                                            .asText("16x16");
                            int capacity =
                                    new DefaultAssetCapacityPolicy()
                                            .maxArtifactsForGlyphBank(Map.of("tile_size", size));
                            int tileSize = Integer.parseInt(size.split("x")[0]);
                            var bankView =
                                    new GlyphBanks.Bank(
                                            reference,
                                            bank.getFileName().toString(),
                                            bank,
                                            tileSize,
                                            entries.size(),
                                            capacity,
                                            false);
                            var cache = GlyphAtlasCache.forProject(project.rootPath());
                            var measured = cache.measureDimensions(bankView, entries);
                            var dimensions =
                                    measured.isPresent()
                                            ? measured.get().sizes()
                                            : StudioGlyphLayout.dimensions(bank, entries);
                            if (!StudioGlyphLayout.readPixels(
                                            json, bank, entries, capacity, dimensions)
                                    .equals(atlas.expectedPixels()))
                                throw new IllegalStateException(
                                        "Atlas changed since it was opened");
                            StudioGlyphLayout.validate(atlas.positionsPixels(), dimensions);
                            if (measured.isPresent()
                                    && !cache.dimensionsStillCurrent(
                                            bankView, entries, measured.get()))
                                throw new IllegalStateException(
                                        "Bank images changed while saving the atlas");
                            var layout =
                                    AssetWorkspaceFiles.path(
                                            project.rootPath(),
                                            project.rootPath()
                                                    .relativize(bank)
                                                    .resolve(StudioGlyphLayout.FILE)
                                                    .toString());
                            if (!atlas.expectedPixels().equals(atlas.positionsPixels())
                                    || !Files.exists(layout)
                                    || json.readTree(layout.toFile()).path("version").asInt() != 3)
                                AssetWorkspaceFiles.write(
                                        json,
                                        layout,
                                        StudioGlyphLayout.pixelDocument(atlas.positionsPixels()));
                            return true;
                        }
                    }
                    PublishWorkspaceFilesRequest publication = null;
                    if (edit instanceof EditGlyphPalette || edit instanceof DeleteGlyphPalette) {
                        try {
                            publication =
                                    new GlyphVariantPublication(json, packer, project, bank)
                                            .prepare(edit);
                        } catch (UnsupportedOperationException unavailable) {
                            return false;
                        } catch (IllegalArgumentException invalid) {
                            throw new IllegalStateException(invalid.getMessage(), invalid);
                        }
                    }
                    if (edit instanceof EditGlyphGroup group
                            && !group.remove()
                            && group.expected().isEmpty()) {
                        try {
                            publication =
                                    new GlyphGroupPublication(json, packer, context(project), bank)
                                            .prepare(group);
                        } catch (UnsupportedOperationException unavailable) {
                            /* Use the reviewed bank candidate below. */
                        } catch (IllegalArgumentException invalid) {
                            throw new IllegalStateException(invalid.getMessage(), invalid);
                        }
                    }
                    if (publication == null)
                        publication =
                                new GlyphCompositionPublication(json, project, bank, edit)
                                        .prepare();
                    if (publication == null) return false;
                    if (!publication.edits().isEmpty())
                        publishRecoverably(project.rootPath(), publication);
                    return true;
                });
    }

    @Override
    public boolean appendAtlasCopies(ProjectReference project, EditGlyphAtlas edit) {
        return exclusive(
                project,
                () -> {
                    Path bank = glyphRoot(project, edit.bank());
                    GlyphBankLock.requireUnlocked(json, bank);
                    var copy = new AtlasCopyPublication(json, packer, context(project), bank);
                    PublishWorkspaceFilesRequest request;
                    try {
                        request = copy.prepare(edit);
                    } catch (UnsupportedOperationException unavailable) {
                        return false;
                    }
                    if (request == null) return false;
                    publishRecoverably(project.rootPath(), request);
                    return true;
                });
    }

    @Override
    public boolean saveGlyphProperties(ProjectReference project, EditGlyphProperties edit) {
        return exclusive(
                project,
                () -> {
                    Path bank = glyphRoot(project, edit.bank());
                    GlyphBankLock.requireUnlocked(json, bank);
                    try {
                        packer.updateGlyphBankSettings(
                                settingsRequest(project, bank, edit, edit.details()));
                    } catch (UnsupportedOperationException unavailable) {
                        return false;
                    }
                    return true;
                });
    }

    private UpdateGlyphBankSettingsRequest settingsRequest(
            ProjectReference project,
            Path bank,
            EditGlyphProperties edit,
            GlyphBanks.Details finalDetails)
            throws Exception {
        var expected = edit.expectedSettings();
        var next = edit.settings();
        var actualDetails = details(project, bank);
        var subtypePath =
                AssetWorkspaceFiles.path(
                        project.rootPath(),
                        project.rootPath()
                                .relativize(bank.resolve("studio.asset.json"))
                                .toString());
        var subtype =
                new AssetStudioMetadataService(json)
                        .readGlyphSpecialization(bank, AssetFamily.GLYPH_BANK);
        if (!actualDetails.equals(edit.expected()) || subtype != expected.specialization())
            throw new IllegalStateException("Bank properties changed; reopen the editor");
        String publishedType =
                json.readTree(bank.resolve("asset.json").toFile())
                        .path("output")
                        .path("metadata")
                        .path("specialization")
                        .asText("");
        if (!publishedType.isEmpty() && !publishedType.equals(next.specialization().packerValue()))
            throw new IllegalArgumentException("Bank type cannot be changed after it is defined");
        if (!actualDetails.name().equals(edit.details().name())
                || finalDetails.description().length() > 4096
                || expected.registered() != next.registered())
            throw new IllegalArgumentException("Invalid bank properties");

        var sidecars = new ArrayList<PublishWorkspaceFilesRequest.Edit>();
        if (!actualDetails.equals(finalDetails)) {
            sidecars.add(
                    sidecar(
                            project,
                            bank.resolve("asset-details.studio.json"),
                            Map.of(
                                    "version",
                                    1,
                                    "name",
                                    finalDetails.name(),
                                    "description",
                                    finalDetails.description())));
        }
        if (next.specialization() != subtype) {
            var value =
                    next.specialization()
                                    == p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                            .NONE
                            ? null
                            : Map.of(
                                    "schema_version",
                                    1,
                                    "glyph_bank_specialization",
                                    next.specialization().manifestValue());
            sidecars.add(sidecar(project, subtypePath, value));
        }
        return new UpdateGlyphBankSettingsRequest(
                context(project),
                p.packer.messages.AssetReference.of(edit.bank().value()),
                expected.registered(),
                expected.included(),
                expected.preload(),
                next.included(),
                next.preload(),
                next.specialization() != subtype || next.specialization().packerValue() != null,
                next.specialization().packerValue(),
                sidecars);
    }

    private PublishWorkspaceFilesRequest.Edit sidecar(
            ProjectReference project, Path file, Object value) throws Exception {
        String relative = project.rootPath().relativize(file).toString().replace('\\', '/');
        var path = AssetWorkspaceFiles.path(project.rootPath(), relative);
        String before =
                Files.exists(path) ? AssetWorkspaceFiles.hash(Files.readAllBytes(path)) : null;
        return new PublishWorkspaceFilesRequest.Edit(
                relative, before, value == null ? null : json.writeValueAsBytes(value));
    }

    @Override
    public void moveStudioGlyph(
            ProjectReference p,
            AssetReference reference,
            String id,
            int expected,
            int destination) {
        exclusive(
                p,
                () -> {
                    var asset = glyphRoot(p, reference);
                    GlyphBankLock.requireUnlocked(json, asset);
                    var manifest = json.readTree(asset.resolve("asset.json").toFile());
                    String size =
                            manifest.path("output")
                                    .path("metadata")
                                    .path("tile_size")
                                    .asText("16x16");
                    int capacity =
                            new DefaultAssetCapacityPolicy()
                                    .maxArtifactsForGlyphBank(Map.of("tile_size", size));
                    var entries = new ArrayList<GlyphBanks.Entry>();
                    manifest.path("artifacts")
                            .forEach(a ->
                                    entries.add(
                                            new GlyphBanks.Entry(
                                                    a.path("artifact_id").asText(),
                                                    a.path("index").asInt(),
                                                    a.path("file").asText(),
                                                    null,
                                                    null,
                                                    "")));
                    var layout = StudioGlyphLayout.read(json, asset, entries, capacity);
                    if (destination < 0
                            || destination >= GlyphBanks.ATLAS_SLOTS
                            || !Objects.equals(layout.get(id), expected))
                        throw new IllegalStateException(
                                "Atlas selection changed; refresh and try again");
                    var displaced =
                            layout.entrySet().stream()
                                    .filter(e -> e.getValue() == destination)
                                    .map(Map.Entry::getKey)
                                    .findFirst()
                                    .orElse(null);
                    if (displaced != null && !displaced.equals(id)) layout.put(displaced, expected);
                    layout.put(id, destination);
                    var target =
                            AssetWorkspaceFiles.path(
                                    p.rootPath(),
                                    p.rootPath()
                                            .relativize(asset)
                                            .resolve(StudioGlyphLayout.FILE)
                                            .toString());
                    AssetWorkspaceFiles.write(
                            json,
                            target,
                            StudioGlyphLayout.legacyDocument(
                                    json, asset, entries, entries, capacity, layout));
                    return null;
                });
    }

    @Override
    public Map<String, GlyphBanks.Point> studioGlyphPixels(
            ProjectReference p, AssetReference reference) {
        return exclusive(
                p,
                () -> {
                    var asset = glyphRoot(p, reference);
                    var manifest = json.readTree(asset.resolve("asset.json").toFile());
                    String size =
                            manifest.path("output")
                                    .path("metadata")
                                    .path("tile_size")
                                    .asText("16x16");
                    int capacity =
                            new DefaultAssetCapacityPolicy()
                                    .maxArtifactsForGlyphBank(Map.of("tile_size", size));
                    var entries = new ArrayList<GlyphBanks.Entry>();
                    manifest.path("artifacts")
                            .forEach(a ->
                                    entries.add(
                                            new GlyphBanks.Entry(
                                                    a.path("artifact_id").asText(),
                                                    a.path("index").asInt(),
                                                    a.path("file").asText(),
                                                    null,
                                                    null,
                                                    "")));
                    int tileSize = Integer.parseInt(size.split("x")[0]);
                    var bankView =
                            new GlyphBanks.Bank(
                                    reference,
                                    asset.getFileName().toString(),
                                    asset,
                                    tileSize,
                                    entries.size(),
                                    capacity,
                                    false);
                    var measured =
                            GlyphAtlasCache.forProject(p.rootPath())
                                    .measuredDimensions(bankView, entries);
                    var positions =
                            measured.isPresent()
                                    ? StudioGlyphLayout.readPixels(
                                            json, asset, entries, capacity, measured.get())
                                    : StudioGlyphLayout.readPixels(json, asset, entries, capacity);
                    var target =
                            AssetWorkspaceFiles.path(
                                    p.rootPath(),
                                    p.rootPath()
                                            .relativize(asset)
                                            .resolve(StudioGlyphLayout.FILE)
                                            .toString());
                    if ((!Files.exists(target)
                                    || json.readTree(target.toFile()).path("version").asInt() != 3)
                            && !GlyphBankLock.read(json, asset))
                        AssetWorkspaceFiles.write(
                                json, target, StudioGlyphLayout.pixelDocument(positions));
                    return Map.copyOf(positions);
                });
    }

    @Override
    public void saveStudioGlyphLayout(
            ProjectReference p,
            AssetReference reference,
            Map<String, Integer> expected,
            Map<String, Integer> draft) {
        exclusive(
                p,
                () -> {
                    var asset = glyphRoot(p, reference);
                    var manifest = json.readTree(asset.resolve("asset.json").toFile());
                    String size =
                            manifest.path("output")
                                    .path("metadata")
                                    .path("tile_size")
                                    .asText("16x16");
                    int capacity =
                            new DefaultAssetCapacityPolicy()
                                    .maxArtifactsForGlyphBank(Map.of("tile_size", size));
                    var entries = new ArrayList<GlyphBanks.Entry>();
                    manifest.path("artifacts")
                            .forEach(a ->
                                    entries.add(
                                            new GlyphBanks.Entry(
                                                    a.path("artifact_id").asText(),
                                                    a.path("index").asInt(),
                                                    a.path("file").asText(),
                                                    null,
                                                    null,
                                                    "")));
                    var actual = StudioGlyphLayout.read(json, asset, entries, capacity);
                    if (!actual.equals(expected))
                        throw new IllegalStateException(
                                "Atlas changed since it was opened; reload before saving");
                    if (!actual.equals(draft)) GlyphBankLock.requireUnlocked(json, asset);
                    if (!draft.keySet().equals(actual.keySet())
                            || draft.values().stream()
                                    .anyMatch(slot ->
                                            slot == null
                                                    || slot < 0
                                                    || slot >= GlyphBanks.ATLAS_SLOTS)
                            || new HashSet<>(draft.values()).size() != draft.size())
                        throw new IllegalArgumentException(
                                "Atlas positions must uniquely cover the bank's artifacts");
                    if (!actual.equals(draft)
                            || StudioGlyphLayout.needsMigration(json, asset)
                                    && !GlyphBankLock.read(json, asset)) {
                        var target =
                                AssetWorkspaceFiles.path(
                                        p.rootPath(),
                                        p.rootPath()
                                                .relativize(asset)
                                                .resolve(StudioGlyphLayout.FILE)
                                                .toString());
                        AssetWorkspaceFiles.write(
                                json,
                                target,
                                StudioGlyphLayout.legacyDocument(
                                        json, asset, entries, entries, capacity, draft));
                    }
                    return null;
                });
    }

    @Override
    public List<ArtifactInfo> previewArtifacts(ProjectReference p, String id, AssetReference bank) {
        return exclusive(
                p,
                () -> {
                    Path root = batch(p, id).resolve("candidate");
                    read(batch(p, id).resolve("preview.json"), Preview.class);
                    return artifacts(
                            new ProjectReference(
                                    p.name(),
                                    p.version(),
                                    p.languageId(),
                                    p.stdlibVersion(),
                                    p.target(),
                                    root,
                                    p.appId(),
                                    p.identitySha256(),
                                    p.memcardSlots()),
                            bank);
                });
    }

    @Override
    public List<Ownership> dependencies(ProjectReference p, AssetReference asset) {
        return exclusive(
                p,
                () -> {
                    var graph = new AssetOwnershipGraph(json, catalog);
                    var reference = graph.resolve(p, asset);
                    return graph.list(p).stream()
                            .filter(o ->
                                    o.owner().equals(reference)
                                            || o.dependencies().contains(reference))
                            .toList();
                });
    }

    @Override
    public AssetBudgets.Snapshot budget(ProjectReference p) {
        return exclusive(p, () -> budgets.apply(p));
    }

    @Override
    public AuthorizedPng authorize(ProjectReference p, Path source) {
        return exclusive(p, () -> sources.authorize(p.rootPath(), source));
    }

    @Override
    public Preview preview(ProjectReference p, String task, String id) {
        return exclusive(p, () -> read(batch(p, id).resolve("preview.json"), Preview.class));
    }

    @Override
    public Preview preview(ProjectReference p, String task, String request, Request changes) {
        return exclusive(
                p,
                () -> {
                    for (Path directory : batches(p))
                        if (Files.exists(directory.resolve("scope.json"))) {
                            var scope = read(directory.resolve("scope.json"), Scope.class);
                            if (Objects.equals(scope.task(), task)
                                    && scope.request().equals(request)) {
                                if (!scope.parameters().equals(changes))
                                    throw conflict("Preview request parameters changed");
                                return read(directory.resolve("preview.json"), Preview.class);
                            }
                        }
                    String id = UUID.randomUUID().toString();
                    Path directory = batch(p, id);
                    Files.createDirectories(directory);
                    var actual = AssetWorkspaceFiles.revision(p.rootPath());
                    var conflicts =
                            AssetWorkspaceFiles.conflicts(changes.expectedRevision(), actual);
                    var diagnostics = new ArrayList<Diagnostic>();
                    var affected = List.<ReferenceUse>of();
                    var files = List.<FileChange>of();
                    var assets = List.<AssetReference>of();
                    var ownership = List.<Ownership>of();
                    PreviewState state = PreviewState.conflict;
                    if (conflicts.isEmpty()) {
                        Path stageRoot = directory.resolve("candidate");
                        AssetWorkspaceFiles.copy(p.rootPath(), stageRoot, actual.inputSha256());
                        var stage =
                                new ProjectReference(
                                        p.name(),
                                        p.version(),
                                        p.languageId(),
                                        p.stdlibVersion(),
                                        p.target(),
                                        stageRoot,
                                        p.appId(),
                                        p.identitySha256(),
                                        p.memcardSlots());
                        var stagedCatalog = new PackerAssetCatalog(packer);
                        var stagedMetadata = new AssetStudioMetadataService(json, packer);
                        var stagedCommands =
                                new PackerAssetCommands(
                                        packer,
                                        path -> {
                                            if (!path.toAbsolutePath()
                                                    .normalize()
                                                    .equals(stageRoot))
                                                throw new IllegalArgumentException(
                                                        "Staged asset command escaped its workspace");
                                            return () -> {};
                                        });
                        var edits =
                                new AssetBatchMutations(
                                        stagedCommands,
                                        stagedCatalog,
                                        stagedMetadata,
                                        json,
                                        sources,
                                        packer);
                        try {
                            for (var mutation : changes.mutations()) {
                                if (Thread.currentThread().isInterrupted())
                                    throw new java.util.concurrent.CancellationException(
                                            "Cancelled asset preview");
                                edits.apply(p, stage, mutation);
                            }
                            var references =
                                    new AssetBatchReferences(
                                            stagedCatalog, stagedMetadata, packer, json);
                            boolean paletteGroupsOnly =
                                    !changes.mutations().isEmpty()
                                            && changes.rebinds().isEmpty()
                                            && changes.mutations().stream()
                                                    .allMatch(m -> m instanceof EditGlyphGroup);
                            var preserve = new HashSet<AssetReference>();
                            if (!paletteGroupsOnly)
                                for (var mutation : changes.mutations()) {
                                    if (mutation instanceof LibraryGlyphs c)
                                        preserve.add(edits.asset(stage, c.bank()).reference());
                                    else if (mutation instanceof OrganizeGlyphs c)
                                        preserve.add(edits.asset(stage, c.bank()).reference());
                                    else if (mutation instanceof EditGlyphAtlas c)
                                        preserve.add(edits.asset(stage, c.bank()).reference());
                                    else if (mutation instanceof EditGlyphPalette c)
                                        preserve.add(edits.asset(stage, c.bank()).reference());
                                    else if (mutation instanceof DeleteGlyphPalette c)
                                        preserve.add(edits.asset(stage, c.bank()).reference());
                                    else if (mutation instanceof EditGlyphGroup c)
                                        preserve.add(edits.asset(stage, c.bank()).reference());
                                    else if (mutation instanceof RefreshLibraryGlyphs c)
                                        for (var bank : stagedCatalog.list(stage, false))
                                            if (bank.family() == AssetFamily.GLYPH_BANK
                                                    && LibraryGlyphEdits.links(json, bank.root())
                                                            .stream()
                                                            .anyMatch(l ->
                                                                    l.sourceId()
                                                                            .equals(c.sourceId())))
                                                preserve.add(bank.reference());
                                }
                            // Group edits only change color schemas and palettes: their glyph IDs,
                            // indices, image files and scene bindings remain unchanged. A
                            // whole-project
                            // glyph scan would only rebind each scene tile to itself.
                            affected =
                                    paletteGroupsOnly
                                            ? List.of()
                                            : references.apply(
                                                    p, stage, changes.rebinds(), preserve);
                            if (!affected.isEmpty())
                                diagnostics.add(
                                        diagnostic(
                                                "REFERENCE_REBIND_REQUIRED",
                                                "Explicit rebind is required for affected references",
                                                affected));
                            var graph = new AssetOwnershipGraph(json, stagedCatalog);
                            graph.update(stage, changes.ownership());
                            ownership = graph.list(stage);
                            // Asset drafts may coexist with other unfinished banks. Cartridge
                            // validation
                            // still sees the original blocking producer fact for every included
                            // bank.
                            var candidateChanges =
                                    AssetWorkspaceFiles.changes(
                                            p.rootPath(), stageRoot, json, actual.inputSha256());
                            var validation =
                                    packer.validatePackWorkspace(
                                            new p.packer.messages.ValidatePackWorkspaceRequest(
                                                    context(stage)));
                            for (var asset : validation.assets())
                                for (var diagnostic : asset.diagnostics())
                                    if (diagnostic.blocking()) {
                                        var fact =
                                                AssetBatchDiagnostics.from(
                                                        diagnostic, stageRoot, p.rootPath());
                                        boolean changed =
                                                candidateChanges.stream()
                                                        .anyMatch(file ->
                                                                stageRoot
                                                                        .resolve(file.path())
                                                                        .startsWith(
                                                                                asset.assetPath()));
                                        boolean unpublishedChoice =
                                                "SCENE_PALETTE_UNAVAILABLE".equals(fact.code())
                                                        && fact.context().containsKey("paletteRef");
                                        if (!changed
                                                || unpublishedChoice
                                                || Set.of(
                                                                "SCENE_REQUEST_MISSING",
                                                                "GLYPH_GROUP_REQUIRED",
                                                                "GLYPH_PALETTE_REQUIRED")
                                                        .contains(fact.code())) {
                                            var details = new LinkedHashMap<>(fact.context());
                                            details.put("cartridgeBlocking", true);
                                            details.put("publicationScope", "asset_draft");
                                            fact =
                                                    new Diagnostic(
                                                            fact.producer(),
                                                            fact.code(),
                                                            fact.severity(),
                                                            fact.message(),
                                                            false,
                                                            fact.assetRoot(),
                                                            fact.path(),
                                                            fact.family(),
                                                            fact.missingIndices(),
                                                            fact.duplicateIndices(),
                                                            fact.references(),
                                                            fact.used(),
                                                            fact.required(),
                                                            fact.limit(),
                                                            details);
                                        }
                                        diagnostics.add(fact);
                                    }
                        } catch (java.util.concurrent.CancellationException stop) {
                            throw stop;
                        } catch (Exception invalid) {
                            diagnostics.add(
                                    diagnostic(
                                            "ASSET_MUTATION_REJECTED",
                                            Objects.requireNonNullElse(
                                                    invalid.getMessage(),
                                                    invalid.getClass().getSimpleName()),
                                            List.of()));
                        }
                        files =
                                AssetWorkspaceFiles.changes(
                                        p.rootPath(), stageRoot, json, actual.inputSha256());
                        var changedFiles = files;
                        var groupTargets =
                                changes.mutations().stream()
                                        .filter(m -> m instanceof EditGlyphGroup)
                                        .map(m -> edits.groupAsset(((EditGlyphGroup) m).bank()))
                                        .filter(Objects::nonNull)
                                        .distinct()
                                        .toList();
                        boolean knownGroupFiles =
                                !changes.mutations().isEmpty()
                                        && changes.mutations().stream()
                                                .allMatch(m -> m instanceof EditGlyphGroup)
                                        && !groupTargets.isEmpty()
                                        && changedFiles.stream()
                                                .allMatch(file ->
                                                        groupTargets.stream()
                                                                .anyMatch(target ->
                                                                        stageRoot
                                                                                .resolve(
                                                                                        file.path())
                                                                                .startsWith(
                                                                                        target
                                                                                                .root())));
                        assets =
                                (knownGroupFiles ? groupTargets : stagedCatalog.list(stage, false))
                                        .stream()
                                                .filter(asset ->
                                                        changedFiles.stream()
                                                                .anyMatch(file ->
                                                                        stageRoot
                                                                                .resolve(
                                                                                        file.path())
                                                                                .startsWith(
                                                                                        asset
                                                                                                .root())))
                                                .map(AssetSummary::reference)
                                                .toList();
                        conflicts =
                                AssetWorkspaceFiles.conflicts(
                                        actual, AssetWorkspaceFiles.revision(p.rootPath()));
                        state =
                                !conflicts.isEmpty()
                                        ? PreviewState.conflict
                                        : diagnostics.stream().anyMatch(Diagnostic::blocking)
                                                ? PreviewState.rejected
                                                : files.isEmpty()
                                                        ? PreviewState.no_op
                                                        : PreviewState.ready;
                    }
                    var preview =
                            new Preview(
                                    id,
                                    request,
                                    changes.expectedRevision(),
                                    changes,
                                    state,
                                    files,
                                    assets,
                                    affected,
                                    ownership,
                                    conflicts,
                                    diagnostics);
                    AssetWorkspaceFiles.write(json, directory.resolve("preview.json"), preview);
                    AssetWorkspaceFiles.write(
                            json,
                            directory.resolve("scope.json"),
                            new Scope(task, request, changes));
                    return preview;
                });
    }

    @Override
    public Result commit(
            ProjectReference p, String task, String request, String id, Revision expected) {
        return exclusive(
                p,
                () -> {
                    Commit parameters = new Commit(task, request, id, expected);
                    for (Path directory : batches(p))
                        if (Files.exists(directory.resolve("commit-request.json"))) {
                            var prior =
                                    read(directory.resolve("commit-request.json"), Commit.class);
                            if (Objects.equals(prior.task(), task)
                                    && prior.request().equals(request)) {
                                if (!prior.equals(parameters))
                                    throw conflict("Commit request parameters changed");
                                if (Files.exists(directory.resolve("result.json")))
                                    return resultInLane(p, directory.getFileName().toString());
                            }
                        }
                    Path directory = batch(p, id);
                    var scope = read(directory.resolve("scope.json"), Scope.class);
                    if (!Objects.equals(scope.task(), task))
                        throw new IllegalArgumentException(
                                "Commit requires the preview's current task authority");
                    var preview = read(directory.resolve("preview.json"), Preview.class);
                    if (Files.exists(directory.resolve("result.json")))
                        throw conflict("Batch already has a different commit request");
                    if (!expected.equals(preview.revision()))
                        throw conflict("Commit revision does not match the reviewed preview");
                    AssetWorkspaceFiles.write(
                            json, directory.resolve("commit-request.json"), parameters);
                    var before = AssetWorkspaceFiles.revision(p.rootPath());
                    var conflicts = AssetWorkspaceFiles.conflicts(expected, before);
                    var diagnostics = new ArrayList<>(preview.diagnostics());
                    try {
                        for (var mutation : preview.request().mutations())
                            if (mutation instanceof ImportPng png)
                                sources.bytes(p.rootPath(), png.source());
                    } catch (Exception changed) {
                        diagnostics.add(
                                diagnostic(
                                        "PNG_SOURCE_CHANGED",
                                        Objects.requireNonNullElse(
                                                changed.getMessage(),
                                                "Source no longer authorized"),
                                        List.of()));
                    }
                    CommitState state =
                            !conflicts.isEmpty()
                                    ? CommitState.conflict
                                    : !preview.canCommit()
                                                    || diagnostics.stream()
                                                            .anyMatch(Diagnostic::blocking)
                                            ? CommitState.rejected
                                            : preview.files().isEmpty()
                                                    ? CommitState.no_op
                                                    : CommitState.committed;
                    if (Thread.currentThread().isInterrupted()) state = CommitState.cancelled;
                    if (state != CommitState.committed) {
                        var result =
                                new Result(
                                        id,
                                        request,
                                        state,
                                        before,
                                        before,
                                        List.of(),
                                        preview.assets(),
                                        conflicts,
                                        diagnostics);
                        boolean stop = Thread.interrupted();
                        try {
                            AssetWorkspaceFiles.write(
                                    json, directory.resolve("result.json"), result);
                        } finally {
                            if (stop) Thread.currentThread().interrupt();
                        }
                        return result;
                    }
                    Path candidate = directory.resolve("candidate");
                    var current = AssetWorkspaceFiles.inputs(candidate);
                    var reviewed = new java.util.TreeMap<>(expected.inputSha256());
                    for (var file : preview.files())
                        if (file.afterSha256() == null) reviewed.remove(file.path());
                        else reviewed.put(file.path(), file.afterSha256());
                    if (!reviewed.equals(current))
                        throw new IllegalStateException(
                                "Staged candidate differs from the reviewed file set");
                    for (var file : preview.files())
                        if (!Objects.equals(current.get(file.path()), file.afterSha256()))
                            throw new IllegalStateException(
                                    "Staged candidate was modified after preview");
                    var after = AssetWorkspaceFiles.revision(candidate);
                    var result =
                            new Result(
                                    id,
                                    request,
                                    state,
                                    before,
                                    after,
                                    preview.files(),
                                    preview.assets(),
                                    List.of(),
                                    diagnostics);
                    var publication = new ArrayList<PublishWorkspaceFilesRequest.Edit>();
                    for (var file : preview.files())
                        publication.add(
                                new PublishWorkspaceFilesRequest.Edit(
                                        file.path(),
                                        file.beforeSha256(),
                                        file.afterSha256() == null
                                                ? null
                                                : Files.readAllBytes(
                                                        AssetWorkspaceFiles.path(
                                                                candidate, file.path()))));
                    publication.add(
                            new PublishWorkspaceFilesRequest.Edit(
                                    p.rootPath()
                                            .relativize(directory.resolve("result.json"))
                                            .toString(),
                                    null,
                                    json.writeValueAsBytes(result)));
                    packer.publishWorkspaceFiles(
                            new PublishWorkspaceFilesRequest(context(p), id, publication));
                    return result;
                });
    }

    @Override
    public Result result(ProjectReference p, String task, String id) {
        return exclusive(p, () -> resultInLane(p, id));
    }

    private Result resultInLane(ProjectReference p, String id) throws Exception {
        var result = read(batch(p, id).resolve("result.json"), Result.class);
        if (result.applied()
                && Files.exists(
                        AssetWorkspaceFiles.path(
                                p.rootPath(), ".studio/asset-transactions/" + id + "/recovered")))
            return new Result(
                    result.batchId(),
                    result.requestId(),
                    CommitState.recovered,
                    result.before(),
                    result.after(),
                    result.files(),
                    result.assets(),
                    result.conflicts(),
                    result.diagnostics());
        return result;
    }

    private static AutomationException conflict(String message) {
        return new AutomationException(AutomationFailure.Code.CLIENT_REQUEST_CONFLICT, message);
    }

    private static Diagnostic diagnostic(
            String code, String message, List<ReferenceUse> references) {
        return new Diagnostic(
                "studio",
                code,
                "ERROR",
                message,
                true,
                null,
                null,
                null,
                List.of(),
                List.of(),
                references,
                null,
                null,
                null,
                Map.of());
    }
}
