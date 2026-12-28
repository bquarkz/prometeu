package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import p.assets.AssetNamespace;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.session.ProjectSession;

/** New Studio gesture adapter; the shared authoring service owns publication and rollback. */
public final class ProjectGlyphBanks implements GlyphBanks {
    private final ProjectSession session;
    private final AssetAuthoringService authoring;
    private final ObjectMapper json = new ObjectMapper();
    private final p.studio.core.assets.metadata.AssetStudioMetadataService studioMetadata =
            new p.studio.core.assets.metadata.AssetStudioMetadataService(json);
    private final Map<AssetReference, Path> knownRoots =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ProjectBankRemoval removal;
    private final p.animation.GlyphBankLayoutSource layouts;

    public ProjectGlyphBanks(ProjectSession session, AssetAuthoringService authoring) {
        this(session, authoring, null);
    }

    public ProjectGlyphBanks(
            ProjectSession session,
            AssetAuthoringService authoring,
            p.animation.GlyphBankLayoutSource layouts) {
        this.session = session;
        this.authoring = authoring;
        this.layouts = layouts;
        this.removal = new ProjectBankRemoval(session, authoring, AssetFamily.GLYPH_BANK);
    }

    @Override
    public Tile publishedPixels(Bank bank, String entryId, String paletteId) {
        if (layouts == null) throw new IllegalStateException("Published glyph layout unavailable");
        GlyphBanks.PaletteInventory inventory;
        try {
            inventory = LibraryPaletteEdits.inventory(json, bank.root());
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot read published palettes", failure);
        }
        var option =
                inventory.palettes().stream()
                        .filter(palette -> palette.id().equals(paletteId) && palette.published())
                        .findFirst()
                        .orElseThrow(() ->
                                new GlyphBanks.PublishedResourceMissing(
                                        GlyphBanks.PublishedResourceMissing.Route.PALETTE,
                                        "Palette is not published"));
        var manifest = readPaletteManifest(bank.root());
        Integer slot = BankPalettePublication.slot(manifest, paletteId);
        if (slot == null) {
            for (var row : manifest.path("output").path("pipeline").path("palettes")) {
                var colors = new ArrayList<Long>();
                row.path("palette")
                        .path("rgba8888")
                        .forEach(value -> colors.add(Integer.toUnsignedLong(value.intValue())));
                if (colors.equals(option.colors())) {
                    slot = row.path("index").intValue();
                    break;
                }
            }
        }
        if (slot == null)
            throw new GlyphBanks.PublishedResourceMissing(
                    GlyphBanks.PublishedResourceMissing.Route.PALETTE,
                    "Published palette slot unavailable");
        var uuid = UUID.fromString(manifest.path("asset_uuid").asText());
        return layoutPixels(layouts.resolve(root(), uuid), entryId, slot);
    }

    private com.fasterxml.jackson.databind.JsonNode readPaletteManifest(Path root) {
        try {
            return json.readTree(root.resolve("asset.json").toFile());
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    static Tile layoutPixels(p.animation.GlyphBankLayout layout, String entryId, int paletteSlot) {
        var glyph =
                layout.glyphs().stream()
                        .filter(item -> item.artifactId().equals(entryId))
                        .findFirst()
                        .orElseThrow(() ->
                                new GlyphBanks.PublishedResourceMissing(
                                        GlyphBanks.PublishedResourceMissing.Route.TILE,
                                        "Glyph is not published"));
        var indices = glyph.indices();
        var palettes = layout.rgbaPalettes();
        int base = Math.multiplyExact(paletteSlot, 24 * 4);
        if (paletteSlot < 0
                || base > palettes.length - 24 * 4
                || indices.length != glyph.width() * glyph.height())
            throw new IllegalArgumentException("Invalid published glyph layout");
        int[] pixels = new int[indices.length];
        for (int i = 0; i < indices.length; i++) {
            int index = Byte.toUnsignedInt(indices[i]);
            if (index >= 24) throw new IllegalArgumentException("Invalid glyph palette index");
            int offset = base + index * 4;
            pixels[i] =
                    (Byte.toUnsignedInt(palettes[offset + 3]) << 24)
                            | (Byte.toUnsignedInt(palettes[offset]) << 16)
                            | (Byte.toUnsignedInt(palettes[offset + 1]) << 8)
                            | Byte.toUnsignedInt(palettes[offset + 2]);
        }
        return new Tile(glyph.width(), glyph.height(), pixels);
    }

    private Path root() {
        if (session.automation().snapshot().closed())
            throw new IllegalStateException("Project closed");
        return session.projectReference().rootPath();
    }

    private Map<AssetReference, CatalogRow> catalog;
    private final Set<AssetReference> changedRows = new LinkedHashSet<>();
    private final Map<AssetReference, Membership> memberships = new HashMap<>();
    private final Map<AssetReference, PixelMeasurement> pixelMeasurements =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record PixelMeasurement(Map<String, List<Object>> signature, long pixels) {}

    private record CatalogRow(Bank bank, Set<String> selectedPaths) {}

    private record Membership(boolean locked, Map<String, Set<String>> cropsBySource) {}

    private Bank bank(Composition composition) {
        var asset = composition.summary();
        var size = composition.tileSize();
        int tile = Integer.parseInt(size.split("x")[0]);
        int capacity =
                new p.studio.core.assets.DefaultAssetCapacityPolicy()
                        .maxArtifactsForGlyphBank(Map.of("tile_size", size));
        return new Bank(
                asset.reference(),
                asset.name(),
                asset.root(),
                tile,
                composition.selectedFiles().size(),
                capacity,
                asset.buildParticipation() == AssetBuildParticipation.INCLUDED,
                asset.preload(),
                studioMetadata.readGlyphSpecialization(asset.root(), asset.family()),
                asset.registrationState() == AssetRegistrationState.REGISTERED);
    }

    private CatalogRow row(Composition composition) {
        return new CatalogRow(bank(composition), Set.copyOf(composition.selectedFiles()));
    }

    private synchronized void forgetCatalog() {
        catalog = null;
        knownRoots.clear();
        changedRows.clear();
        memberships.clear();
        pixelMeasurements.clear();
    }

    private synchronized void changed(AssetReference bank) {
        if (catalog == null) return;
        if (!catalog.containsKey(bank)) {
            forgetCatalog();
            return;
        }
        changedRows.add(bank);
        memberships.remove(bank);
        pixelMeasurements.remove(bank);
    }

    // Called under the adapter lock so readers never combine rows from different refreshes.
    private void loadCatalog() {
        var path = root();
        if (catalog == null) {
            var next = new LinkedHashMap<AssetReference, CatalogRow>();
            var roots = new HashMap<AssetReference, Path>();
            for (var detail : authoring.glyphBankCompositions(path, null)) {
                var row = row(detail);
                next.put(row.bank().reference(), row);
                roots.put(row.bank().reference(), row.bank().root());
            }
            catalog = next;
            knownRoots.putAll(roots);
        } else if (!changedRows.isEmpty()) {
            var index = authoring.openGlyphBankIndex(path, null);
            var roots = changedRows.stream().map(knownRoots::get).toList();
            for (var detail : index.reader().apply(roots)) {
                var row = row(detail);
                catalog.put(row.bank().reference(), row);
            }
            changedRows.clear();
        }
    }

    @Override
    public synchronized List<Bank> list() {
        forgetCatalog();
        return hierarchy();
    }

    @Override
    public synchronized List<Bank> hierarchy() {
        loadCatalog();
        return catalog.values().stream().map(CatalogRow::bank).toList();
    }

    @Override
    public synchronized BankIndex<Bank> openHierarchy(boolean refresh) {
        if (refresh) forgetCatalog();
        if (catalog != null) return BankIndex.of(hierarchy(), Bank::root);
        var index = authoring.openGlyphBankIndex(root(), null);
        return new BankIndex<>(
                index.roots(),
                paths -> {
                    var banks = index.reader().apply(paths).stream().map(this::bank).toList();
                    banks.forEach(bank -> knownRoots.put(bank.reference(), bank.root()));
                    return banks;
                });
    }

    private Membership membership(CatalogRow row) {
        try {
            var bank = row.bank().root();
            var links = new HashMap<String, Set<String>>();
            for (var link : LibraryGlyphEdits.links(json, bank)) {
                if (row.selectedPaths().contains(link.path()))
                    links.computeIfAbsent(link.sourceId(), ignored -> new HashSet<>())
                            .add(link.cropId());
            }
            return new Membership(GlyphBankLock.read(json, bank), links);
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot read glyph bank " + row.bank().name(), failure);
        }
    }

    private AssetSummary summary(AssetReference reference) {
        return authoring.catalog(root(), null).stream()
                .filter(a ->
                        a.family() == AssetFamily.GLYPH_BANK && a.reference().equals(reference))
                .findFirst()
                .orElseThrow();
    }

    private Path bankRoot(AssetReference reference) {
        var path = knownRoots.get(reference);
        return path != null && Files.isRegularFile(path.resolve("asset.json"))
                ? path
                : summary(reference).root();
    }

    private ImageLibrary.Source source(String id) {
        return session.images().orElseThrow().get(id);
    }

    private void selection(ImageLibrary.Source source, List<String> ids) {
        if (ids.isEmpty()
                || new HashSet<>(ids).size() != ids.size()
                || ids.stream()
                        .anyMatch(id -> source.crops().stream().noneMatch(c -> c.id().equals(id))))
            throw new IllegalArgumentException("Select existing crops");
    }

    private boolean geometry(ImageLibrary.Source source, List<String> ids, int tile) {
        return source.crops().stream()
                .filter(c -> ids.contains(c.id()))
                .allMatch(c -> c.w(source.tileSize()) == tile && c.h(source.tileSize()) == tile);
    }

    @Override
    public synchronized Choices choices(ImageLibrary.Source source, List<String> ids) {
        var selected = Set.copyOf(ids);
        int matched = 0;
        int tile = 0;
        for (var crop : source.crops()) {
            if (!selected.contains(crop.id())) continue;
            int width = crop.w(source.tileSize());
            if (matched == 0) tile = width;
            if (width != tile || crop.h(source.tileSize()) != tile) tile = -1;
            matched++;
        }
        if (matched != ids.size() || selected.size() != ids.size())
            throw new IllegalArgumentException("Select existing crops");
        loadCatalog();
        var destinations = new ArrayList<Bank>();
        var unmeasured = new HashSet<AssetReference>();
        var uses = new ArrayList<Bank>();
        var usedCropIds = new HashSet<String>();
        for (var row : catalog.values()) {
            var bank = row.bank();
            var membership =
                    memberships.computeIfAbsent(bank.reference(), ignored -> membership(row));
            var existing = membership.cropsBySource().getOrDefault(source.id(), Set.of());
            if (!existing.isEmpty()) {
                uses.add(bank);
                usedCropIds.addAll(existing);
            }
            if (matched == 0 || membership.locked()) continue;
            if ((bank.specialization()
                                    == p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                            .TILESET
                            || bank.specialization()
                                    == p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                            .NONE)
                    && bank.tileSize() != tile) continue;
            long additions =
                    source.crops().stream()
                            .filter(c -> selected.contains(c.id()) && !existing.contains(c.id()))
                            .mapToLong(c -> (long) c.w(source.tileSize()) * c.h(source.tileSize()))
                            .sum();
            var measured = pixelMeasurements.get(bank.reference());
            var signature =
                    measured == null ? null : pixelSignature(bank.root(), row.selectedPaths());
            boolean known =
                    row.selectedPaths().isEmpty()
                            || (measured != null
                                    && signature != null
                                    && signature.equals(measured.signature()));
            long used = !row.selectedPaths().isEmpty() && known ? measured.pixels() : 0;
            if (additions > 262144 || known && used + additions > 262144) continue;
            destinations.add(bank);
            if (!known) unmeasured.add(bank.reference());
        }
        return new Choices(
                destinations,
                uses,
                usedCropIds,
                matched > 0 && selectedPixels(source, ids) <= 262144,
                unmeasured);
    }

    @Override
    public synchronized List<Bank> destinations(String sourceId, List<String> ids) {
        if (ids.isEmpty()) throw new IllegalArgumentException("Select existing crops");
        forgetCatalog();
        return choices(source(sourceId), ids).destinations();
    }

    @Override
    public Map<String, Tile> pixels(
            Bank bank,
            List<Entry> entries,
            java.util.concurrent.Executor writer,
            Runnable checkLoad) {
        var paths = entries.stream().map(Entry::path).collect(java.util.stream.Collectors.toSet());
        var before = pixelSignature(bank.root(), paths);
        var pixels = GlyphAtlasCache.forProject(root()).load(bank, entries, writer, checkLoad);
        var after = pixelSignature(bank.root(), paths);
        if (before != null && before.equals(after) && pixels.size() == entries.size()) {
            long total =
                    pixels.values().stream()
                            .mapToLong(tile -> (long) tile.width() * tile.height())
                            .sum();
            pixelMeasurements.put(bank.reference(), new PixelMeasurement(before, total));
        } else pixelMeasurements.remove(bank.reference());
        return pixels;
    }

    private Map<String, List<Object>> pixelSignature(Path root, Set<String> paths) {
        try {
            if (!Set.of("apfs", "ext4", "xfs", "btrfs", "tmpfs", "zfs")
                    .contains(Files.getFileStore(root).type().toLowerCase(Locale.ROOT)))
                return null;
            var signature = new HashMap<String, List<Object>>();
            for (var path : paths) {
                var attributes =
                        Files.readAttributes(
                                root.resolve(path), "unix:dev,ino,size,ctime,lastModifiedTime");
                signature.put(
                        path,
                        List.of(
                                attributes.get("dev"),
                                attributes.get("ino"),
                                attributes.get("size"),
                                attributes.get("ctime"),
                                attributes.get("lastModifiedTime")));
            }
            return signature;
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException failure) {
            return null;
        }
    }

    @Override
    public List<Entry> entries(AssetReference reference) {
        return entries(reference, bankRoot(reference));
    }

    @Override
    public Map<String, Integer> positions(AssetReference reference, List<Entry> entries) {
        var root = bankRoot(reference);
        try {
            var declaration = json.readTree(root.resolve("asset.json").toFile());
            String size =
                    declaration.path("output").path("metadata").path("tile_size").asText("16x16");
            int capacity =
                    new p.studio.core.assets.DefaultAssetCapacityPolicy()
                            .maxArtifactsForGlyphBank(Map.of("tile_size", size));
            var positions = Map.copyOf(StudioGlyphLayout.read(json, root, entries, capacity));
            if (StudioGlyphLayout.needsMigration(json, root))
                authoring.saveStudioGlyphLayout(root(), reference, positions, positions);
            return positions;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public Map<String, Point> positionsPixels(AssetReference bank, List<Entry> entries) {
        return authoring.studioGlyphPixels(root(), bank);
    }

    @Override
    public void moveSlot(AssetReference bank, String id, int expected, int destination) {
        authoring.moveStudioGlyph(root(), bank, id, expected, destination);
    }

    @Override
    public void savePositions(
            AssetReference bank, Map<String, Integer> expected, Map<String, Integer> positions) {
        authoring.saveStudioGlyphLayout(root(), bank, expected, positions);
    }

    @Override
    public void saveAtlas(
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Integer> expected,
            Map<String, Integer> positions) {
        var edit = new EditGlyphAtlas("atlas", bank, paths, copies, expected, positions);
        if (!saveComposition(edit)) publish(List.of(edit));
    }

    private boolean saveComposition(EditGlyphAtlas edit) {
        boolean saved =
                edit.copies().isEmpty()
                        ? authoring.publishGlyphComposition(root(), edit)
                        : authoring.appendAtlasCopies(root(), edit);
        if (!saved) return false;
        changed(edit.bank());
        return true;
    }

    @Override
    public Details details(AssetReference bank) {
        return authoring.glyphDetails(root(), bank);
    }

    @Override
    public boolean locked(AssetReference bank) {
        return authoring.glyphBankLocked(root(), bank);
    }

    @Override
    public void setLocked(AssetReference bank, boolean locked) {
        authoring.setGlyphBankLocked(root(), bank, locked);
        synchronized (this) {
            memberships.remove(bank);
        }
    }

    @Override
    public void saveDetails(AssetReference bank, Details expected, Details details) {
        String name = details.name().trim();
        if (name.isEmpty()
                || name.length() > 160
                || name.contains("/")
                || name.contains("\\")
                || name.equals(".")
                || name.equals(".."))
            throw new IllegalArgumentException("Choose a valid PBS asset name");
        var next = new Details(name, details.description());
        if (name.equals(expected.name())) {
            authoring.saveGlyphDetails(root(), bank, expected, next);
            return;
        }
        if (!authoring.glyphDetails(root(), bank).equals(expected))
            throw new IllegalStateException("Asset details changed; reopen the editor");
        var bankRoot = bankRoot(bank);
        var parent = root().resolve("assets").relativize(bankRoot.getParent());
        String destination = parent.resolve(name).toString().replace('\\', '/');
        move(bank, destination, expected, next);
    }

    @Override
    public void saveProperties(
            AssetReference bank,
            Details expected,
            Details details,
            Settings expectedSettings,
            Settings settings) {
        String name = details.name().trim();
        if (name.isEmpty()
                || name.length() > 160
                || name.contains("/")
                || name.contains("\\")
                || name.equals(".")
                || name.equals(".."))
            throw new IllegalArgumentException("Choose a valid PBS asset name");
        var next = new Details(name, details.description());
        var intermediate = new Details(expected.name(), next.description());
        var change =
                new EditGlyphProperties(
                        "properties", bank, expected, intermediate, expectedSettings, settings);
        if (name.equals(expected.name())) {
            if (authoring.saveGlyphProperties(root(), change)) {
                synchronized (this) {
                    var existing = catalog == null ? null : catalog.get(bank);
                    if (existing != null
                            && !Settings.from(existing.bank()).equals(expectedSettings))
                        changed(bank);
                    if (existing != null && !changedRows.contains(bank)) {
                        var old = existing.bank();
                        var updated =
                                new Bank(
                                        old.reference(),
                                        old.name(),
                                        old.root(),
                                        old.tileSize(),
                                        old.used(),
                                        old.capacity(),
                                        settings.included(),
                                        settings.preload(),
                                        settings.specialization(),
                                        settings.registered());
                        catalog.put(bank, new CatalogRow(updated, existing.selectedPaths()));
                    }
                }
            } else publish(List.of(change));
            return;
        }
        var bankRoot = bankRoot(bank);
        var parent = root().resolve("assets").relativize(bankRoot.getParent());
        String destination = parent.resolve(name).toString().replace('\\', '/');
        move(bank, destination, expected, next, change);
    }

    @Override
    public Bank createEmpty(String address, int tileSize) {
        return createEmptyWithType(address, tileSize, null);
    }

    @Override
    public Bank createEmpty(
            String address,
            int tileSize,
            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization specialization) {
        if (specialization == null || specialization.packerValue() == null)
            throw new IllegalArgumentException("Choose a bank type");
        return createEmptyWithType(address, tileSize, specialization);
    }

    private Bank createEmptyWithType(
            String address,
            int tileSize,
            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization specialization) {
        if (!ImageCropLayout.TILE_SIZES.contains(tileSize))
            throw new IllegalArgumentException("Choose a valid tile size");
        String folder = AssetNamespace.GLYPH_BANK.authoringFolder(address);
        BankAddressAvailability.check(root(), AssetNamespace.GLYPH_BANK, folder, null);
        var ref = AssetReference.forRelativeAssetRoot(folder);
        String name = Path.of(folder).getFileName().toString();
        String geometry = tileSize + "x" + tileSize;
        var metadata = new HashMap<String, String>();
        metadata.put("tile_size", geometry);
        if (specialization != null) metadata.put("specialization", specialization.packerValue());
        publish(
                List.of(
                        new CreateBank(
                                "create",
                                folder,
                                name,
                                AssetFamily.GLYPH_BANK,
                                "GLYPH_INDEXED_V1",
                                "NONE",
                                false),
                        new UpdateContract("geometry", ref, false, "NONE", Map.of(), metadata),
                        new BuildParticipation("exclude", ref, false)));
        var target = root().resolve("assets").resolve(folder);
        return list().stream().filter(b -> b.root().equals(target)).findFirst().orElseThrow();
    }

    @Override
    public List<String> dependencies(AssetReference reference) {
        return removal.dependencies(reference);
    }

    @Override
    public void deleteBank(AssetReference reference) {
        removal.deleteBank(reference);
        forgetCatalog();
    }

    private List<Entry> entries(AssetReference reference, Path bankRoot) {
        try {
            var links = LibraryGlyphEdits.links(json, bankRoot);
            var linksByPath = new HashMap<String, LibraryGlyphEdits.Link>();
            links.forEach(link -> linksByPath.put(link.path(), link));
            var cropIndexes = new HashMap<String, ImageLibrary.CropIndex>();
            var manifest = json.readTree(bankRoot.resolve("asset.json").toFile());
            var result = new ArrayList<Entry>();
            var projectRoot = root();
            for (var a : manifest.path("artifacts")) {
                String path = a.path("file").asText(), id = a.path("artifact_id").asText();
                if (path.isBlank() || id.isBlank() || !a.path("index").canConvertToInt())
                    throw new IllegalStateException("Invalid bank artifact");
                Path resolved = bankRoot.resolve(path).normalize();
                if (!resolved.startsWith(bankRoot.normalize()))
                    throw new IllegalArgumentException("Artifact path escapes its bank");
                AssetWorkspaceFiles.path(projectRoot, projectRoot.relativize(resolved).toString());
                var link = linksByPath.get(path);
                String label = Path.of(path).getFileName().toString();
                if (link != null) {
                    var index =
                            cropIndexes.computeIfAbsent(
                                    link.sourceId(),
                                    idKey -> session.images().orElseThrow().cropIndex(idKey));
                    var crop = index.cropsById().get(link.cropId());
                    label =
                            (index.source().path() == null
                                            ? index.source().label()
                                            : Path.of(index.source().path()).getFileName())
                                    + " · "
                                    + (crop == null ? "?" : crop.column() + ", " + crop.row());
                }
                result.add(
                        new Entry(
                                id,
                                a.path("index").intValue(),
                                path,
                                link == null ? null : link.sourceId(),
                                link == null ? null : link.cropId(),
                                label));
            }
            return List.copyOf(result);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public List<Usage> consumers(AssetReference reference) {
        return authoring.references(root(), null, reference).stream()
                .map(use -> new Usage(use.target().artifactId(), removal.location(use)))
                .toList();
    }

    @Override
    public List<Palette> palettes(AssetReference reference) {
        return paletteInventory(reference).palettes();
    }

    @Override
    public PaletteInventory paletteInventory(AssetReference reference) {
        try {
            return LibraryPaletteEdits.inventory(json, bankRoot(reference));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public void savePalette(
            AssetReference bank, String id, String name, List<Long> colors, boolean published) {
        savePalette(bank, id, name, colors, published, "");
    }

    @Override
    public void savePalette(
            AssetReference bank,
            String id,
            String name,
            List<Long> colors,
            boolean published,
            String scheme) {
        var edit = new EditGlyphPalette("palette", bank, id, name, colors, published, scheme);
        if (!authoring.publishGlyphComposition(root(), edit)) publish(List.of(edit));
    }

    @Override
    public void deletePalette(AssetReference bank, Palette palette) {
        if (palette.original())
            throw new IllegalArgumentException("The original palette belongs to its group");
        var edit =
                new DeleteGlyphPalette(
                        "palette-delete", bank, palette.id(), palette.scheme(), palette.colors());
        if (!authoring.publishGlyphComposition(root(), edit)) publish(List.of(edit));
    }

    @Override
    public void saveGroup(
            AssetReference bank,
            String group,
            List<String> expected,
            List<String> tiles,
            boolean remove) {
        var edit = new EditGlyphGroup("group", bank, group, expected, tiles, remove);
        if (!authoring.publishGlyphComposition(root(), edit)) publish(List.of(edit));
    }

    @Override
    public synchronized List<CropUse> cropUses(String sourceId) {
        loadCatalog();
        var result = new ArrayList<CropUse>();
        var assets = root().resolve("assets");
        for (var row : catalog.values()) {
            var links =
                    memberships.computeIfAbsent(row.bank().reference(), ignored -> membership(row));
            var used = links.cropsBySource().get(sourceId);
            if (used != null) {
                String address = row.bank().address(assets);
                result.add(new CropUse(address, used));
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized List<Bank> uses(String sourceId) {
        forgetCatalog();
        loadCatalog();
        return catalog.values().stream()
                .filter(row ->
                        memberships
                                .computeIfAbsent(row.bank().reference(), ignored -> membership(row))
                                .cropsBySource()
                                .containsKey(sourceId))
                .map(CatalogRow::bank)
                .toList();
    }

    @Override
    public void append(AssetReference bank, String sourceId, List<String> ids) {
        selection(source(sourceId), ids);
        var edit = new LibraryGlyphs("append", bank, sourceId, ids);
        if (authoring.publishGlyphComposition(root(), edit)) changed(bank);
        else publish(List.of(edit));
    }

    @Override
    public boolean canCreate(String sourceId, List<String> ids) {
        var source = source(sourceId);
        selection(source, ids);
        return selectedPixels(source, ids) <= 262144;
    }

    private long selectedPixels(ImageLibrary.Source source, List<String> ids) {
        return source.crops().stream()
                .filter(c -> ids.contains(c.id()))
                .mapToLong(c -> (long) c.w(source.tileSize()) * c.h(source.tileSize()))
                .sum();
    }

    @Override
    public Bank create(String name, String sourceId, List<String> ids) {
        return createWithType(name, sourceId, ids, null);
    }

    @Override
    public Bank create(
            String name,
            String sourceId,
            List<String> ids,
            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization specialization) {
        if (specialization == null || specialization.packerValue() == null)
            throw new IllegalArgumentException("Choose a bank type");
        return createWithType(name, sourceId, ids, specialization);
    }

    private Bank createWithType(
            String name,
            String sourceId,
            List<String> ids,
            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization specialization) {
        var source = source(sourceId);
        selection(source, ids);
        if (!canCreate(sourceId, ids))
            throw new IllegalArgumentException(
                    "The complete selection exceeds the bank pixel budget");
        if (specialization == p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.TILESET
                && (!ImageCropLayout.TILE_SIZES.contains(source.tileSize())
                        || !geometry(source, ids, source.tileSize())))
            throw new IllegalArgumentException(
                    "Tilemap crops must match the selected square tile size");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Name the bank");
        String address = name.strip();
        String label = address;
        if (!address.contains(".")) {
            // Imported selections may already supply a display name such as "Forest tiles".
            address =
                    java.text.Normalizer.normalize(address, java.text.Normalizer.Form.NFD)
                            .replaceAll("\\p{M}", "")
                            .replaceAll("[^A-Za-z0-9_-]+", "_");
            if (address.isEmpty()) throw new IllegalArgumentException("Name the bank");
            if (Character.isDigit(address.charAt(0))) address = "bank_" + address;
        } else {
            label = address.substring(address.lastIndexOf('.') + 1);
        }
        String destination = AssetNamespace.GLYPH_BANK.authoringFolder(address);
        BankAddressAvailability.check(root(), AssetNamespace.GLYPH_BANK, destination, null);
        var ref = AssetReference.forRelativeAssetRoot(destination);
        var metadata = new HashMap<String, String>();
        metadata.put("tile_size", source.tileSize() + "x" + source.tileSize());
        if (specialization != null) metadata.put("specialization", specialization.packerValue());
        publish(
                List.of(
                        new CreateBank(
                                "create",
                                destination,
                                label,
                                AssetFamily.GLYPH_BANK,
                                "GLYPH_INDEXED_V1",
                                "NONE",
                                false),
                        new UpdateContract("geometry", ref, false, "NONE", Map.of(), metadata),
                        new LibraryGlyphs("append", ref, sourceId, ids),
                        new BuildParticipation("exclude", ref, false)));
        return list().stream()
                .filter(b -> b.root().equals(root().resolve("assets").resolve(destination)))
                .findFirst()
                .orElseThrow();
    }

    @Override
    public void reorder(AssetReference bank, List<String> paths) {
        publish(List.of(new OrganizeGlyphs("organize", bank, paths)));
    }

    @Override
    public void include(AssetReference bank, boolean included) {
        publish(List.of(new BuildParticipation("include", bank, included)));
    }

    @Override
    public void reimport(String sourceId) {
        var library = session.images().orElseThrow();
        var old = source(sourceId);
        var next = library.preview(library.origin(sourceId), sourceId, old.recipe(), old.crops());
        if (next.width() != old.width() || next.height() != old.height())
            throw new IllegalArgumentException("Image dimensions changed; review is required");
        publishImport(next);
    }

    @Override
    public void editImport(ImageLibrary.Source expected, ImageLibrary.Source draft) {
        ImageCropLayout.validateImport(draft);
        var library = session.images().orElseThrow();
        if (authoring.saveImageRecipe(
                root(),
                expected,
                draft,
                () -> {
                    synchronized (library) {
                        if (!expected.equals(library.get(expected.id())))
                            throw new IllegalStateException("Image changed since it was opened");
                        library.confirm(draft);
                    }
                })) return;
        publishImport(draft);
    }

    @Override
    public void confirmImport(ImageLibrary.Source imported) {
        UUID.fromString(imported.id());
        if (Files.isRegularFile(
                root().resolve("assets/.library").resolve(imported.id() + ".json"))) {
            editImport(source(imported.id()), imported);
        } else {
            ImageCropLayout.validateImport(imported);
            publishImport(imported);
        }
    }

    private void publishImport(ImageLibrary.Source imported) {
        publish(List.of(new RefreshLibraryGlyphs("import", imported.id(), imported)));
        // Publish the machine-local origin only after the durable transaction succeeds.
        session.images().orElseThrow().confirm(imported);
    }

    @Override
    public void move(AssetReference reference, String destination) {
        move(reference, destination, null, null);
    }

    private void move(
            AssetReference reference,
            String destination,
            Details expectedDetails,
            Details details) {
        move(reference, destination, expectedDetails, details, null);
    }

    private void move(
            AssetReference reference,
            String destination,
            Details expectedDetails,
            Details details,
            EditGlyphProperties properties) {
        var path = root();
        var assetsRoot = path.resolve("assets");
        var target = assetsRoot.resolve(destination).normalize();
        if (!target.startsWith(assetsRoot)
                || target.equals(assetsRoot)
                || Files.exists(target, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("Choose an unused folder inside assets");
        String relativeDestination = assetsRoot.relativize(target).toString().replace('\\', '/');
        var originalRoot = bankRoot(reference);
        int assetId =
                reference.isAssetIdReference()
                        ? Integer.parseInt(reference.rawValue())
                        : summary(reference).assetId();
        BankAddressAvailability.check(
                path, AssetNamespace.GLYPH_BANK, relativeDestination, originalRoot);
        var preparation =
                session.assetSources()
                        .relocateAsset(
                                assetId,
                                AssetNamespace.GLYPH_BANK.address(relativeDestination),
                                () -> false)
                        .toCompletableFuture()
                        .join();
        if (preparation.status() != p.studio.api.assets.AssetSourceStatus.READY)
            throw new IllegalStateException(preparation.message());
        var sources =
                preparation.savedFiles().stream()
                        .map(file ->
                                new SourcePatch(
                                        file.path(),
                                        file.text(),
                                        applyText(file.text(), file.edits())))
                        .toList();
        var move =
                new MoveGlyphBank(
                        "move", reference, relativeDestination, sources, expectedDetails, details);
        boolean simpleRename =
                reference.isAssetIdReference()
                        && originalRoot.getParent().equals(target.getParent());
        var reviewed = simpleRename ? null : prepareMove(path, properties, move);
        var documents =
                session.documents()
                        .orElseThrow(() ->
                                new IllegalStateException(
                                        "Project document transactions are unavailable"));
        var prepared = documents.prepareWorkspaceEdit(preparation.editors(), () -> false);
        if (!(prepared instanceof p.studio.api.session.ProjectDocuments.WorkspaceEditPreview edit))
            throw new IllegalStateException(prepared.toString());
        var result =
                documents.publishResourceEdit(
                        edit,
                        new p.studio.api.session.ResourceEditContext(
                                "Move glyph bank",
                                List.of(
                                        path.relativize(originalRoot).toString(),
                                        path.relativize(target).toString())),
                        () -> false,
                        () -> {
                            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                                throw new IllegalStateException(
                                        "The destination appeared while preparing the move");
                            if (simpleRename
                                    && authoring.renameGlyphBank(
                                            path, originalRoot, move, properties)) return;
                            (reviewed == null ? prepareMove(path, properties, move) : reviewed)
                                    .run();
                        });
        forgetCatalog();
        if (!result.success()) throw new IllegalStateException(result.message());
    }

    private Runnable prepareMove(Path path, EditGlyphProperties properties, MoveGlyphBank move) {
        var revision = authoring.revision(path, null);
        var changes = new ArrayList<Mutation>();
        if (properties != null) {
            changes.add(properties);
            move =
                    new MoveGlyphBank(
                            move.changeId(),
                            move.bank(),
                            move.destination(),
                            move.sources(),
                            properties.details(),
                            move.details());
        }
        changes.add(move);
        var preview =
                authoring.preview(
                        path,
                        null,
                        UUID.randomUUID().toString(),
                        new Request(revision, changes, List.of(), List.of()));
        if (preview.state() != PreviewState.ready)
            throw new IllegalStateException(describe(preview));
        return () -> commitPreview(path, revision, preview);
    }

    private String describe(Preview preview) {
        var reasons = new ArrayList<String>();
        preview.diagnostics().stream()
                .filter(Diagnostic::blocking)
                .map(Diagnostic::message)
                .forEach(reasons::add);
        for (var use : preview.affectedReferences())
            reasons.add("Used by " + removal.location(use));
        preview.conflicts().forEach(c -> reasons.add(c.path() + ": " + c.reason()));
        return "The bank was kept unchanged. " + String.join("\n", reasons);
    }

    private static String applyText(
            String text, List<p.studio.api.session.ProjectDocuments.WorkspaceTextEdit> edits) {
        var sorted =
                edits.stream()
                        .sorted(
                                java.util.Comparator.comparingInt(
                                                p.studio.api.session.ProjectDocuments
                                                                .WorkspaceTextEdit
                                                        ::start)
                                        .reversed())
                        .toList();
        for (var edit : sorted)
            text = text.substring(0, edit.start()) + edit.newText() + text.substring(edit.end());
        return text;
    }

    @Override
    public boolean saveAtlas(
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Integer> expected,
            Map<String, Integer> positions,
            java.util.function.Function<List<Usage>, Map<String, String>> replacements) {
        var path = root();
        var edit = new EditGlyphAtlas("atlas", bank, paths, copies, expected, positions);
        if (saveComposition(edit)) return true;
        var revision = authoring.revision(path, null);
        var changes = List.<Mutation>of(edit);
        var preview =
                authoring.preview(
                        path,
                        null,
                        UUID.randomUUID().toString(),
                        new Request(revision, changes, List.of(), List.of()));
        if (!preview.affectedReferences().isEmpty()) {
            var uses = preview.affectedReferences();
            var choices =
                    replacements.apply(
                            uses.stream()
                                    .map(u ->
                                            new Usage(u.target().artifactId(), removal.location(u)))
                                    .toList());
            if (choices.isEmpty()) return false;
            var groups =
                    uses.stream()
                            .collect(java.util.stream.Collectors.groupingBy(ReferenceUse::target));
            var rebinds = new ArrayList<Rebind>();
            for (var group : groups.entrySet()) {
                var id = choices.get(group.getKey().artifactId());
                if (id == null || !positions.containsKey(id))
                    throw new IllegalArgumentException(
                            "Select a surviving tile for each reference");
                rebinds.add(
                        new Rebind(
                                group.getKey(),
                                new Artifact(group.getKey().bank(), id),
                                group.getValue()));
            }
            preview =
                    authoring.preview(
                            path,
                            null,
                            UUID.randomUUID().toString(),
                            new Request(revision, changes, rebinds, List.of()));
        }
        commitPreview(path, revision, preview);
        changed(bank);
        return true;
    }

    @Override
    public boolean saveAtlasPixels(
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Point> expected,
            Map<String, Point> positions,
            java.util.function.Function<List<Usage>, Map<String, String>> replacements) {
        var path = root();
        var edit =
                new EditGlyphAtlas(
                        "atlas", bank, paths, copies, Map.of(), Map.of(), expected, positions);
        if (saveComposition(edit)) return true;
        var revision = authoring.revision(path, null);
        var changes = List.<Mutation>of(edit);
        var preview =
                authoring.preview(
                        path,
                        null,
                        UUID.randomUUID().toString(),
                        new Request(revision, changes, List.of(), List.of()));
        if (!preview.affectedReferences().isEmpty()) {
            var uses = preview.affectedReferences();
            var choices =
                    replacements.apply(
                            uses.stream()
                                    .map(u ->
                                            new Usage(u.target().artifactId(), removal.location(u)))
                                    .toList());
            if (choices.isEmpty()) return false;
            var groups =
                    uses.stream()
                            .collect(java.util.stream.Collectors.groupingBy(ReferenceUse::target));
            var rebinds = new ArrayList<Rebind>();
            for (var group : groups.entrySet()) {
                var id = choices.get(group.getKey().artifactId());
                if (id == null || !positions.containsKey(id))
                    throw new IllegalArgumentException(
                            "Select a surviving tile for each reference");
                rebinds.add(
                        new Rebind(
                                group.getKey(),
                                new Artifact(group.getKey().bank(), id),
                                group.getValue()));
            }
            preview =
                    authoring.preview(
                            path,
                            null,
                            UUID.randomUUID().toString(),
                            new Request(revision, changes, rebinds, List.of()));
        }
        commitPreview(path, revision, preview);
        changed(bank);
        return true;
    }

    private void publish(List<Mutation> changes) {
        var path = root();
        var revision = authoring.revision(path, null);
        var id = UUID.randomUUID().toString();
        var preview =
                authoring.preview(
                        path, null, id, new Request(revision, changes, List.of(), List.of()));
        commitPreview(path, revision, preview);
        if (preview.state() == PreviewState.no_op) return;
        for (var mutation : changes) {
            switch (mutation) {
                case LibraryGlyphs edit -> changed(edit.bank());
                case EditGlyphAtlas edit -> changed(edit.bank());
                case OrganizeGlyphs edit -> changed(edit.bank());
                case EditGlyphProperties edit -> changed(edit.bank());
                case BuildParticipation edit -> changed(edit.bank());
                case EditGlyphPalette ignored -> {}
                case DeleteGlyphPalette ignored -> {}
                case EditGlyphGroup ignored -> {}
                default -> forgetCatalog();
            }
        }
    }

    private void commitPreview(Path path, Revision revision, Preview preview) {
        if (preview.state() == PreviewState.no_op) return;
        if (preview.state() != PreviewState.ready)
            throw new IllegalStateException(describe(preview));
        AssetBatches.Result result;
        try {
            result =
                    authoring.commit(
                            path, null, UUID.randomUUID().toString(), preview.batchId(), revision);
        } catch (RuntimeException uncertain) {
            try {
                result = authoring.result(path, null, preview.batchId());
            } catch (RuntimeException unresolved) {
                uncertain.addSuppressed(unresolved);
                throw uncertain;
            }
            if (!result.applied()) throw uncertain;
        }
        if (!result.applied()) throw new IllegalStateException("Bank unchanged: " + result);
    }
}
