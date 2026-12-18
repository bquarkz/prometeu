package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.*;
import p.studio.api.assets.metadata.*;
import p.studio.api.project.ProjectReference;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.assets.PackerAssetDetails;

/** Runs only in the transaction candidate; source links and pixels publish together. */
final class LibraryGlyphEdits {
    static final String FILE = "library-glyphs.studio.json";

    record Link(String sourceId, String cropId, String path) {}

    private final ObjectMapper json;
    private final AssetCommands commands;
    private final AssetCatalog catalog;
    private final AssetMetadataService metadata;
    private final PackerWorkspaceService packer;

    LibraryGlyphEdits(
            ObjectMapper json,
            AssetCommands commands,
            AssetCatalog catalog,
            AssetMetadataService metadata,
            PackerWorkspaceService packer) {
        this.json = json;
        this.commands = commands;
        this.catalog = catalog;
        this.metadata = metadata;
        this.packer = packer;
    }

    static List<Link> links(ObjectMapper json, Path bank) throws Exception {
        var path = bank.resolve(FILE);
        if (!Files.exists(path)) return List.of();
        return List.of(json.readValue(path.toFile(), Link[].class));
    }

    AssetSummary bank(ProjectReference p, AssetReference ref) {
        return catalog.list(p, false).stream()
                .filter(a ->
                        a.reference().equals(ref)
                                || ref.isAssetRootReference()
                                        && p.rootPath()
                                                .resolve("assets")
                                                .resolve(ref.rawValue())
                                                .equals(a.root()))
                .findFirst()
                .orElseThrow();
    }

    private ImageLibrary.Source source(ProjectReference p, String id) {
        return new FileImageLibrary(p.rootPath(), path -> () -> {}).get(id);
    }

    private List<String> paths(AssetSummary bank) throws Exception {
        var paths = new ArrayList<String>();
        json.readTree(bank.root().resolve("asset.json").toFile())
                .path("artifacts")
                .forEach(a -> paths.add(a.path("file").asText()));
        return paths;
    }

    void append(
            ProjectReference project,
            AssetReference reference,
            String sourceId,
            List<String> cropIds)
            throws Exception {
        var bank = bank(project, reference);
        var source = source(project, sourceId);
        var paths = paths(bank);
        var links = new ArrayList<>(links(json, bank.root()));
        for (String id : cropIds) {
            var crop =
                    source.crops().stream()
                            .filter(c -> c.id().equals(id))
                            .findFirst()
                            .orElseThrow(() ->
                                    new IllegalArgumentException("Crop is no longer available"));
            String path = "lib-" + source.id() + "-" + crop.id() + ".png";
            if (!paths.contains(path)) {
                paths.add(path);
                links.removeIf(l -> l.path().equals(path));
                links.add(new Link(sourceId, id, path));
            }
            writeCrop(project, bank, source, crop, path);
        }
        long pixels = 0;
        for (String path : paths) {
            var image = ImageIO.read(bank.root().resolve(path).toFile());
            if (image == null) throw new IllegalArgumentException("Invalid glyph image");
            pixels += (long) image.getWidth() * image.getHeight();
        }
        if (pixels > 262144)
            throw new IllegalArgumentException(
                    "The complete selection exceeds the bank pixel budget");
        catalog.list(project, false);
        check(commands.applyBankComposition(project, bank.reference(), paths));
        AssetWorkspaceFiles.write(json, bank.root().resolve(FILE), links);
        reconcileColors(project, bank);
    }

    void refresh(ProjectReference project, String id) throws Exception {
        var source = source(project, id);
        for (var bank : catalog.list(project, false))
            if (bank.family() == AssetFamily.GLYPH_BANK) {
                var selected = paths(bank);
                boolean changed = false;
                for (var link : links(json, bank.root()))
                    if (link.sourceId().equals(id) && selected.contains(link.path())) {
                        GlyphBankLock.requireUnlocked(json, bank.root());
                        var crop =
                                source.crops().stream()
                                        .filter(c -> c.id().equals(link.cropId()))
                                        .findFirst()
                                        .orElseThrow(() ->
                                                new IllegalArgumentException(
                                                        "A used crop is missing"));
                        writeCrop(project, bank, source, crop, link.path());
                        changed = true;
                    }
                if (changed) {
                    catalog.list(project, false);
                    check(commands.applyBankComposition(project, bank.reference(), selected));
                    reconcileColors(project, bank);
                }
            }
    }

    private void writeCrop(
            ProjectReference p,
            AssetSummary bank,
            ImageLibrary.Source source,
            ImageLibrary.Crop crop,
            String path)
            throws Exception {
        var bitmap = source.bitmap();
        if (bitmap == null) throw new IllegalArgumentException("Confirmed bitmap required");
        var cropWidth = crop.w(source.tileSize());
        var cropHeight = crop.h(source.tileSize());
        var declaration = json.readTree(bank.root().resolve("asset.json").toFile());
        String tile = declaration.path("output").path("metadata").path("tile_size").asText("16x16");
        String specialization =
                declaration.path("output").path("metadata").path("specialization").asText("");
        if (cropWidth <= 0 || cropHeight <= 0 || cropWidth % 8 != 0 || cropHeight % 8 != 0)
            throw new IllegalArgumentException("Crop dimensions must be positive multiples of 8");
        if ((specialization.equals("tilemap") || specialization.isEmpty())
                && !tile.equals(cropWidth + "x" + cropHeight))
            throw new IllegalArgumentException("Crop geometry does not match the bank");
        var image = new BufferedImage(cropWidth, cropHeight, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < cropHeight; y++)
            for (int x = 0; x < cropWidth; x++)
                image.setRGB(
                        x,
                        y,
                        bitmap.argb(crop.x(source.tileSize()) + x, crop.y(source.tileSize()) + y));
        var target =
                AssetWorkspaceFiles.path(
                        p.rootPath(),
                        p.rootPath().relativize(bank.root()).resolve(path).toString());
        Files.createDirectories(target.getParent());
        ImageIO.write(image, "png", target.toFile());
    }

    private static final class Group {
        final String id;
        final int version;
        final List<String> previous;
        final Set<String> owned;
        final LinkedHashSet<String> needed = new LinkedHashSet<>();
        final List<AssetStudioGlyphMaterialArtifactBinding> bindings = new ArrayList<>();

        Group(String id, int version, List<String> previous, Set<String> owned) {
            this.id = id;
            this.version = version;
            this.previous = previous;
            this.owned = owned;
        }
    }

    void reconcileColors(ProjectReference p, AssetSummary bank) throws Exception {
        reconcileColors(p, bank, null);
    }

    void editGroup(ProjectReference p, AssetSummary target, AssetBatches.EditGlyphGroup edit)
            throws Exception {
        if (target.family() != AssetFamily.GLYPH_BANK)
            throw new IllegalArgumentException("Select a GlyphBank");
        if (edit.remove() && deleteGroup(p, target, edit)) return;
        reconcileColors(p, target, edit);
    }

    private boolean deleteGroup(
            ProjectReference p, AssetSummary bank, AssetBatches.EditGlyphGroup edit)
            throws Exception {
        var material = metadata.read(bank.root(), AssetFamily.GLYPH_BANK).glyphMaterialMetadata();
        if (material == null) return false;
        var group =
                material.findSchema(edit.group())
                        .orElseThrow(() -> new IllegalArgumentException("Unknown palette group"));
        var owned =
                group.artifactBindings().stream()
                        .map(AssetStudioGlyphMaterialArtifactBinding::artifactId)
                        .collect(Collectors.toSet());
        if (!owned.equals(new HashSet<>(edit.expected())))
            throw new IllegalStateException("Palette group changed; reopen the editor");
        if (material.palettes().stream().anyMatch(v -> v.schemaId().equals(group.schemaId())))
            throw new IllegalArgumentException("Remove this group's variations first");
        var assignmentsPath = bank.root().resolve("library-palettes.studio.json");
        if (!Files.exists(assignmentsPath)) return false;
        var assignments = json.readTree(assignmentsPath.toFile());
        var index = assignments.get("original:" + group.schemaId());
        if (index == null || !index.isIntegralNumber()) return false;
        var unassignedPath = bank.root().resolve("library-unassigned.studio.json");
        var unassigned = new LinkedHashSet<String>();
        if (Files.exists(unassignedPath))
            json.readTree(unassignedPath.toFile())
                    .path("tiles")
                    .forEach(v -> unassigned.add(v.asText()));
        unassigned.addAll(owned);
        var schemas =
                material.schemas().stream()
                        .filter(s -> !s.schemaId().equals(group.schemaId()))
                        .toList();
        var written =
                metadata.writeGlyphMaterialMetadata(
                        bank.root(),
                        new AssetStudioGlyphMaterialMetadata(
                                schemas, material.palettes(), material.supportFile()));
        if (!written.successful()) throw new IllegalArgumentException(written.message());
        AssetWorkspaceFiles.write(json, unassignedPath, Map.of("version", 1, "tiles", unassigned));
        var manifest = json.readTree(bank.root().resolve("asset.json").toFile());
        var selected = new ArrayList<Map<String, Object>>();
        for (var item : manifest.path("output").path("pipeline").path("palettes")) {
            int slot = item.path("index").asInt();
            if (slot == index.asInt()) continue;
            var colors = new ArrayList<Integer>();
            item.path("palette").path("rgba8888").forEach(c -> colors.add(c.intValue()));
            selected.add(Map.of("index", slot, "rgba8888", colors));
        }
        check(commands.applyPaletteOverhauling(p, bank.reference(), selected));
        return true;
    }

    private void reconcileColors(
            ProjectReference p, AssetSummary bank, AssetBatches.EditGlyphGroup edit)
            throws Exception {
        var details = new PackerAssetDetails(packer, false);
        // The group operation has just resolved the bank via a fresh catalog snapshot and
        // has not changed its composition. Reuse that snapshot while holding the stage lane.
        var snapshot =
                edit == null
                        ? details.get(p, bank.reference())
                        : packer.withProject(
                                new PackerProjectContext(p.name(), p.rootPath()),
                                () -> details.getFromCurrentSnapshot(p, bank.reference()));
        var files = snapshot.bankComposition().selectedFiles();
        var materialPath = bank.root().resolve("glyph-material.json");
        var draftPath = bank.root().resolve("glyph-material-draft.studio.json");
        if (files.isEmpty()) {
            if (Files.exists(materialPath))
                Files.move(materialPath, draftPath, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        if (!Files.exists(materialPath) && Files.exists(draftPath))
            Files.copy(draftPath, materialPath);
        var old = metadata.read(bank.root(), AssetFamily.GLYPH_BANK).glyphMaterialMetadata();
        var manifest = json.readTree(bank.root().resolve("asset.json").toFile());
        var bindings = new LinkedHashMap<String, AssetStudioGlyphMaterialArtifactBinding>();
        var colorsById = new LinkedHashMap<String, Set<String>>();
        for (var artifact : manifest.path("artifacts")) {
            var file =
                    files.stream()
                            .filter(f -> f.path().equals(artifact.path("file").asText()))
                            .findFirst()
                            .orElseThrow();
            String id = artifact.path("artifact_id").asText();
            bindings.put(id, new AssetStudioGlyphMaterialArtifactBinding(id, file.fingerprint()));
            var image = ImageIO.read(bank.root().resolve(file.path()).toFile());
            var colors = colors(image);
            if (colors.size() > 24)
                throw new IllegalArgumentException("A tile exceeds 24 exact colors");
            colorsById.put(id, colors);
        }
        var unassignedPath = bank.root().resolve("library-unassigned.studio.json");
        var unassigned = new LinkedHashSet<String>();
        if (Files.exists(unassignedPath))
            json.readTree(unassignedPath.toFile())
                    .path("tiles")
                    .forEach(v -> unassigned.add(v.asText()));
        var material = reconcile(old, edit, bindings, colorsById, unassigned, materialPath);
        var schemas = material.schemas();
        var palettes = material.palettes();
        var written = metadata.writeGlyphMaterialMetadata(bank.root(), material);
        if (!written.successful()) throw new IllegalArgumentException(written.message());
        Files.deleteIfExists(draftPath);
        if (edit != null || Files.exists(unassignedPath))
            AssetWorkspaceFiles.write(
                    json, unassignedPath, Map.of("version", 1, "tiles", unassigned));
        if (manifest.path("schema_version").asInt() == 2) {
            var previous = BankPalettePublication.active(manifest);
            var active = BankPalettePublication.active(material, previous);
            var retired = new HashSet<String>();
            for (String id : previous.keySet())
                if (id.startsWith("original:") && !active.containsKey(id)) retired.add(id);
            if (!previous.equals(active))
                BankPalettePublication.apply(packer, p, bank, active, retired);
            return;
        }
        var assignments = new LinkedHashMap<String, Integer>();
        var sidecar = bank.root().resolve("library-palettes.studio.json");
        if (Files.exists(sidecar))
            json.readTree(sidecar.toFile())
                    .fields()
                    .forEachRemaining(e -> assignments.put(e.getKey(), e.getValue().asInt()));
        var previous = new LinkedHashMap<Integer, List<Integer>>();
        manifest.path("output")
                .path("pipeline")
                .path("palettes")
                .forEach(v -> {
                    var colors = new ArrayList<Integer>();
                    v.path("palette").path("rgba8888").forEach(c -> colors.add(c.intValue()));
                    previous.put(v.path("index").asInt(), colors);
                });
        var used = new HashSet<>(assignments.values());
        used.addAll(previous.keySet());
        var selected = new LinkedHashMap<Integer, Map<String, Object>>();
        for (int i = 0; i < schemas.size(); i++) {
            var schema = schemas.get(i);
            String id = "original:" + schema.schemaId();
            var colors =
                    schema.materialIndices().entrySet().stream()
                            .sorted(Map.Entry.comparingByKey())
                            .map(e -> (int) Long.parseLong(e.getValue().substring(1), 16))
                            .toList();
            Integer index = assignments.get(id);
            if (index == null) {
                index =
                        i == 0
                                ? Integer.valueOf(0)
                                : previous.entrySet().stream()
                                        .filter(e -> e.getKey() != 0 && e.getValue().equals(colors))
                                        .map(Map.Entry::getKey)
                                        .findFirst()
                                        .orElse(null);
                if (index == null) {
                    index = 1;
                    while (used.contains(index)) index++;
                }
                assignments.put(id, index);
                used.add(index);
            }
            selected.put(index, Map.of("index", index, "rgba8888", colors));
        }
        for (var entry : previous.entrySet())
            if (!selected.containsKey(entry.getKey())
                    && !assignments.entrySet().stream()
                            .anyMatch(a ->
                                    a.getKey().startsWith("original:")
                                            && a.getValue().equals(entry.getKey())))
                selected.put(
                        entry.getKey(),
                        Map.of("index", entry.getKey(), "rgba8888", entry.getValue()));
        for (var palette : palettes) {
            var index = assignments.get(palette.paletteId());
            if (index != null && previous.containsKey(index))
                selected.put(
                        index,
                        Map.of("index", index, "rgba8888", palette.convertedRgba8888Colors()));
        }
        check(
                commands.applyPaletteOverhauling(
                        p,
                        bank.reference(),
                        selected.entrySet().stream()
                                .sorted(Map.Entry.comparingByKey())
                                .map(Map.Entry::getValue)
                                .toList()));
        AssetWorkspaceFiles.write(json, sidecar, assignments);
    }

    static Set<String> colors(byte[] content, int tileSize) throws Exception {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(content))) {
            var reader = ImageIO.getImageReadersByFormatName("png").next();
            try {
                reader.setInput(input);
                if (reader.getWidth(0) != tileSize || reader.getHeight(0) != tileSize)
                    throw new IllegalArgumentException("Invalid tile geometry");
                var image = reader.read(0);
                return colors(image);
            } finally {
                reader.dispose();
            }
        }
    }

    private static Set<String> colors(BufferedImage image) {
        var pixels = new LinkedHashSet<Integer>();
        for (int argb :
                image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()))
            pixels.add(Integer.rotateLeft(argb, 8));
        var colors = new LinkedHashSet<String>();
        for (int rgba : pixels) colors.add("#" + HexFormat.of().withUpperCase().toHexDigits(rgba));
        return colors;
    }

    static AssetStudioGlyphMaterialMetadata reconcile(
            AssetStudioGlyphMaterialMetadata old,
            AssetBatches.EditGlyphGroup edit,
            Map<String, AssetStudioGlyphMaterialArtifactBinding> bindings,
            Map<String, Set<String>> colorsById,
            Set<String> unassigned,
            Path materialPath) {
        var groups = new ArrayList<Group>();
        if (old != null)
            for (var schema : old.schemas())
                groups.add(
                        new Group(
                                schema.schemaId(),
                                schema.version(),
                                schema.materialIndices().entrySet().stream()
                                        .sorted(Map.Entry.comparingByKey())
                                        .map(e -> normalize(e.getValue()))
                                        .toList(),
                                schema.artifactBindings().stream()
                                        .map(AssetStudioGlyphMaterialArtifactBinding::artifactId)
                                        .collect(Collectors.toSet())));
        unassigned.retainAll(bindings.keySet());
        if (edit != null) {
            var group =
                    groups.stream().filter(g -> g.id.equals(edit.group())).findFirst().orElse(null);
            var owned = group == null ? Set.<String>of() : group.owned;
            if (!owned.equals(new HashSet<>(edit.expected())))
                throw new IllegalStateException("Palette group changed; reopen the editor");
            if (edit.remove() && group == null)
                throw new IllegalArgumentException("Unknown palette group");
            if (edit.remove()
                    && old != null
                    && old.palettes().stream().anyMatch(v -> v.schemaId().equals(edit.group())))
                throw new IllegalArgumentException("Remove this group's variations first");
            if (!edit.remove() && edit.tiles().isEmpty())
                throw new IllegalArgumentException("A group needs at least one tile");
            if (!bindings.keySet().containsAll(edit.tiles()))
                throw new IllegalArgumentException("Unknown tile");
            // Assigning a tile to this group transfers it from its previous group.
            for (var other : groups)
                if (!other.id.equals(edit.group())) other.owned.removeAll(edit.tiles());
            unassigned.addAll(owned);
            unassigned.removeAll(edit.tiles());
            int position = group == null ? groups.size() : groups.indexOf(group);
            if (group != null) groups.remove(group);
            if (!edit.remove())
                groups.add(
                        position,
                        new Group(
                                edit.group(),
                                group == null ? 1 : group.version,
                                group == null ? List.of() : group.previous,
                                new LinkedHashSet<>(edit.tiles())));
        }
        // Existing assignments keep their groups. New crops join a compatible group or start one.
        for (var group : groups)
            for (String id : bindings.keySet())
                if (group.owned.contains(id)) {
                    group.bindings.add(bindings.get(id));
                    group.needed.addAll(colorsById.get(id));
                }
        for (String id : bindings.keySet())
            if (!unassigned.contains(id) && groups.stream().noneMatch(g -> g.owned.contains(id))) {
                var colors = colorsById.get(id);
                var chosen =
                        groups.stream()
                                .filter(g -> {
                                    var combined = new HashSet<>(g.needed);
                                    combined.addAll(colors);
                                    return combined.size() <= 24;
                                })
                                .findFirst()
                                .orElse(null);
                if (chosen == null) {
                    int groupIndex = groups.size() + 1;
                    String name = "group-" + groupIndex;
                    while (groupNamed(groups, name)) {
                        groupIndex++;
                        name = "group-" + groupIndex;
                    }
                    chosen = new Group(name, 1, List.of(), Set.of());
                    groups.add(chosen);
                }
                chosen.bindings.add(bindings.get(id));
                chosen.needed.addAll(colors);
            }
        var schemas = new ArrayList<AssetStudioGlyphMaterialSchema>();
        var palettes = new ArrayList<AssetStudioGlyphMaterialPalette>();
        for (var group : groups) {
            var variants =
                    old == null
                            ? List.<AssetStudioGlyphMaterialPalette>of()
                            : old.palettes().stream()
                                    .filter(v -> v.schemaId().equals(group.id))
                                    .toList();
            if (group.bindings.isEmpty()) {
                if (!variants.isEmpty())
                    throw new IllegalArgumentException(
                            "Color group "
                                    + group.id
                                    + " is used by "
                                    + variants.stream()
                                            .map(AssetStudioGlyphMaterialPalette::displayName)
                                            .toList());
                continue;
            }
            if (group.needed.size() > 24)
                throw new IllegalArgumentException(
                        "Color group "
                                + group.id
                                + " exceeds 24 shared colors; review the source colors");
            var ordered = new ArrayList<>(group.previous);
            if (edit != null) ordered.removeIf(c -> !group.needed.contains(c));
            var fresh =
                    new ArrayDeque<>(
                            group.needed.stream().filter(c -> !ordered.contains(c)).toList());
            for (int i = 0; i < ordered.size() && !fresh.isEmpty(); i++)
                if (!group.needed.contains(ordered.get(i))) ordered.set(i, fresh.removeFirst());
            ordered.addAll(fresh);
            ordered.removeIf(c -> !group.needed.contains(c));
            var indices = new LinkedHashMap<Integer, String>();
            for (var color : ordered) indices.put(indices.size(), color);
            int version =
                    group.version
                            + (group.previous.isEmpty() || group.previous.equals(ordered) ? 0 : 1);
            group.bindings.sort(
                    Comparator.comparing(AssetStudioGlyphMaterialArtifactBinding::artifactId));
            schemas.add(
                    new AssetStudioGlyphMaterialSchema(
                            group.id,
                            AssetStudioGlyphMaterialSchemaStatus.OK,
                            version,
                            indices,
                            group.bindings));
            for (var variant : variants) {
                var colors = new ArrayList<String>();
                for (int i = 0; i < ordered.size(); i++) {
                    var color = ordered.get(i);
                    int previous = group.previous.indexOf(color);
                    if (previous < 0
                            && edit == null
                            && i < group.previous.size()
                            && !group.needed.contains(group.previous.get(i))) previous = i;
                    colors.add(
                            previous >= 0 && previous < variant.colors().size()
                                    ? variant.colors().get(previous)
                                    : color);
                }
                palettes.add(
                        new AssetStudioGlyphMaterialPalette(
                                variant.paletteId(),
                                variant.displayName(),
                                group.id,
                                Math.max(version, variant.version()),
                                colors));
            }
        }
        return new AssetStudioGlyphMaterialMetadata(schemas, palettes, materialPath);
    }

    private static boolean groupNamed(List<Group> groups, String name) {
        for (var group : groups) if (group.id.equals(name)) return true;
        return false;
    }

    private static String normalize(String color) {
        color = color.toUpperCase(Locale.ROOT);
        return color.length() == 7 ? color + "FF" : color;
    }

    private static void check(AssetUpdateResult result) {
        if (!result.success()) throw new IllegalArgumentException(result.errorMessage());
    }
}
