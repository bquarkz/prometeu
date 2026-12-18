package p.studio.app.assets;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import p.packer.PackerWorkspaceService;
import p.packer.messages.ApplyPaletteOverhaulingRequest;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.*;
import p.studio.api.assets.metadata.*;
import p.studio.api.project.ProjectReference;
import p.studio.core.assets.metadata.AssetStudioMetadataService;

/** Variants use the existing material scheme; preview selection is not persisted here. */
final class LibraryPaletteEdits {
    private static final String FILE = "library-palettes.studio.json";
    private final ObjectMapper json;
    private final AssetCommands commands;
    private final AssetCatalog catalog;
    private final AssetMetadataService metadata;
    private final PackerWorkspaceService packer;

    LibraryPaletteEdits(
            ObjectMapper json,
            AssetCommands commands,
            AssetCatalog catalog,
            AssetMetadataService metadata,
            PackerWorkspaceService packer) {
        this.packer = packer;
        this.json = json;
        this.commands = commands;
        this.catalog = catalog;
        this.metadata = metadata;
    }

    static List<GlyphBanks.Palette> read(ObjectMapper json, Path bank) throws Exception {
        return inventory(json, bank).palettes();
    }

    static GlyphBanks.PaletteInventory inventory(ObjectMapper json, Path bank) throws Exception {
        var material =
                new AssetStudioMetadataService(json)
                        .read(bank, AssetFamily.GLYPH_BANK)
                        .glyphMaterialMetadata();
        var manifest = json.readTree(bank.resolve("asset.json").toFile());
        var active =
                manifest.path("schema_version").asInt() == 2
                        ? BankPalettePublication.active(manifest)
                        : null;
        var selected = manifest.path("output").path("pipeline").path("palettes");
        var assignments =
                active == null && Files.exists(bank.resolve(FILE))
                        ? json.readTree(bank.resolve(FILE).toFile())
                        : json.createObjectNode();
        var legacySlots = new LinkedHashMap<Integer, List<Long>>();
        var assignedIndices = new HashSet<Integer>();
        assignments.elements().forEachRemaining(slot -> assignedIndices.add(slot.intValue()));
        if (active == null)
            for (var row : selected) {
                var values = new ArrayList<Long>();
                row.path("palette")
                        .path("rgba8888")
                        .forEach(c -> values.add(Integer.toUnsignedLong(c.intValue())));
                legacySlots.put(row.path("index").asInt(), values);
            }
        var inferredSlots = new LinkedHashMap<>(legacySlots);
        inferredSlots.keySet().removeAll(assignedIndices);
        var result = new ArrayList<GlyphBanks.Palette>();
        var tilesByGroup = new HashMap<String, List<String>>();
        if (material != null) {
            for (var schema : material.schemas()) {
                var colors =
                        schema.materialIndices().entrySet().stream()
                                .sorted(Map.Entry.comparingByKey())
                                .map(e -> {
                                    var color = e.getValue();
                                    long rgba = Long.parseUnsignedLong(color.substring(1), 16);
                                    return color.length() == 7 ? (rgba << 8) | 255 : rgba;
                                })
                                .toList();
                var tiles =
                        schema.artifactBindings().stream()
                                .map(AssetStudioGlyphMaterialArtifactBinding::artifactId)
                                .toList();
                tilesByGroup.put(schema.schemaId(), tiles);
                String id = "original:" + schema.schemaId();
                result.add(
                        new GlyphBanks.Palette(
                                id,
                                "Original · " + schema.schemaId(),
                                colors,
                                true,
                                active == null
                                        ? legacyPublished(
                                                id, colors, assignments, legacySlots, inferredSlots)
                                        : active.containsKey(id),
                                schema.schemaId(),
                                tiles));
            }
            for (var palette : material.palettes()) {
                var colors =
                        palette.convertedRgba8888Colors().stream()
                                .map(Integer::toUnsignedLong)
                                .toList();
                boolean published =
                        active == null
                                ? legacyPublished(
                                        palette.paletteId(),
                                        colors,
                                        assignments,
                                        legacySlots,
                                        inferredSlots)
                                : active.containsKey(palette.paletteId());
                result.add(
                        new GlyphBanks.Palette(
                                palette.paletteId(),
                                Objects.requireNonNullElse(
                                        palette.displayName(), palette.paletteId()),
                                colors,
                                false,
                                published,
                                palette.schemaId(),
                                tilesByGroup.getOrDefault(palette.schemaId(), List.of())));
            }
        }
        int published = (int) result.stream().filter(GlyphBanks.Palette::published).count();
        return new GlyphBanks.PaletteInventory(result, Math.max(0, selected.size() - published));
    }

    private static boolean legacyPublished(
            String id,
            List<Long> colors,
            JsonNode assignments,
            Map<Integer, List<Long>> slots,
            Map<Integer, List<Long>> inferred) {
        if (assignments.has(id)) return colors.equals(slots.get(assignments.get(id).asInt()));
        for (var rows = inferred.entrySet().iterator(); rows.hasNext(); ) {
            var row = rows.next();
            if (colors.equals(row.getValue())) {
                rows.remove();
                return true;
            }
        }
        return false;
    }

    void apply(ProjectReference p, AssetBatches.EditGlyphPalette edit) throws Exception {
        var bank =
                catalog.list(p, false).stream()
                        .filter(b -> b.reference().equals(edit.bank()))
                        .findFirst()
                        .orElseThrow();
        var material = metadata.read(bank.root(), AssetFamily.GLYPH_BANK).glyphMaterialMetadata();
        var updated = updatedMaterial(material, edit);
        var result = metadata.writeGlyphMaterialMetadata(bank.root(), updated);
        if (!result.successful()) throw new IllegalArgumentException(result.message());
        var manifest = json.readTree(bank.root().resolve("asset.json").toFile());
        var selection = selection(json, bank.root(), manifest, edit);
        if (selection.rows() == null) return;
        if (selection.removedSlot() != null) requireUnused(p, bank, selection.removedSlot(), null);
        var applied = commands.applyPaletteOverhauling(p, bank.reference(), selection.rows());
        if (!applied.success()) throw new IllegalArgumentException(applied.errorMessage());
        if (selection.assignments() != null)
            AssetWorkspaceFiles.write(json, bank.root().resolve(FILE), selection.assignments());
    }

    static AssetStudioGlyphMaterialMetadata updatedMaterial(
            AssetStudioGlyphMaterialMetadata material, AssetBatches.EditGlyphPalette edit) {
        if (material == null || material.schemas().isEmpty())
            throw new IllegalArgumentException(
                    "Choose a shared color scheme before creating a variation");
        var palettes = new ArrayList<>(material.palettes());
        String scheme =
                edit.schemeId().isBlank()
                        ? material.schemas().getFirst().schemaId()
                        : edit.schemeId();
        int position = 0;
        while (position < palettes.size()
                && !palettes.get(position).paletteId().equals(edit.paletteId())) position++;
        if (position < palettes.size()) scheme = palettes.get(position).schemaId();
        var schema =
                material.findSchema(scheme)
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "The selected color group no longer exists"));
        if (schema.materialIndices().size() != edit.colors().size())
            throw new IllegalArgumentException("Variant must preserve shared color positions");
        var variant =
                new AssetStudioGlyphMaterialPalette(
                        edit.paletteId(),
                        edit.name(),
                        schema.schemaId(),
                        schema.version(),
                        edit.colors().stream().map(c -> String.format("#%08X", c)).toList());
        if (position == palettes.size()) palettes.add(variant);
        else palettes.set(position, variant);
        return new AssetStudioGlyphMaterialMetadata(
                material.schemas(), palettes, material.supportFile());
    }

    record Selection(
            List<Map<String, Object>> rows,
            Integer removedSlot,
            JsonNode assignments,
            byte[] previousAssignments) {}

    static Selection selection(
            ObjectMapper json, Path bank, JsonNode manifest, AssetBatches.EditGlyphPalette edit)
            throws Exception {
        var colors = edit.colors().stream().map(Long::intValue).toList();
        if (manifest.path("schema_version").asInt() == 2) {
            var active = BankPalettePublication.active(manifest);
            var previous =
                    edit.published()
                            ? active.put(edit.paletteId(), colors)
                            : active.remove(edit.paletteId());
            if (Objects.equals(previous, edit.published() ? colors : null))
                return new Selection(null, null, null, null);
            var rows = BankPalettePublication.rows(active);
            return new Selection(
                    rows,
                    edit.published()
                            ? null
                            : BankPalettePublication.slot(manifest, edit.paletteId()),
                    null,
                    null);
        }
        var sidecar = AssetWorkspaceFiles.path(bank, FILE);
        byte[] before = Files.exists(sidecar) ? Files.readAllBytes(sidecar) : null;
        var assignments =
                before == null ? json.createObjectNode() : (ObjectNode) json.readTree(before);
        var selected = new LinkedHashMap<Integer, List<Integer>>();
        for (var row : manifest.at("/output/pipeline/palettes")) {
            var values = new ArrayList<Integer>();
            row.at("/palette/rgba8888").forEach(value -> values.add(value.intValue()));
            selected.put(row.path("index").asInt(), values);
        }
        boolean assigned = assignments.has(edit.paletteId());
        if (!assigned && !edit.published()) return new Selection(null, null, null, null);
        int index = assignments.path(edit.paletteId()).asInt();
        if (!assigned) {
            var used = new HashSet<>(selected.keySet());
            assignments.elements().forEachRemaining(slot -> used.add(slot.intValue()));
            index = 1;
            while (used.contains(index)) index++;
            assignments.put(edit.paletteId(), index);
        }
        var previous = edit.published() ? selected.put(index, colors) : selected.remove(index);
        if (Objects.equals(previous, edit.published() ? colors : null))
            return new Selection(null, null, null, null);
        var rows =
                selected.entrySet().stream()
                        .map(e ->
                                Map.<String, Object>of(
                                        "index", e.getKey(), "rgba8888", e.getValue()))
                        .toList();
        return new Selection(
                rows, edit.published() ? null : index, assigned ? null : assignments, before);
    }

    record Change(
            AssetReference bank,
            AssetStudioGlyphMaterialMetadata material,
            Selection selection,
            String removedIdentity,
            Set<String> retiredIds) {}

    static Change deletion(
            ObjectMapper json,
            Path bank,
            JsonNode manifest,
            AssetStudioGlyphMaterialMetadata material,
            AssetBatches.DeleteGlyphPalette edit)
            throws Exception {
        if (material == null) throw new IllegalArgumentException("Palette no longer exists");
        var palette =
                material.palettes().stream()
                        .filter(v -> v.paletteId().equals(edit.paletteId()))
                        .findFirst()
                        .orElseThrow(
                                () -> new IllegalArgumentException("Palette no longer exists"));
        var colors =
                palette.convertedRgba8888Colors().stream().map(Integer::toUnsignedLong).toList();
        if (!palette.schemaId().equals(edit.schemeId()) || !colors.equals(edit.expectedColors()))
            throw new IllegalStateException("Palette changed; reload before deleting");
        var remaining =
                material.palettes().stream()
                        .filter(v -> !v.paletteId().equals(edit.paletteId()))
                        .toList();
        var updated =
                new AssetStudioGlyphMaterialMetadata(
                        material.schemas(), remaining, material.supportFile());
        if (manifest.path("schema_version").asInt() == 2) {
            var slot = BankPalettePublication.slot(manifest, edit.paletteId());
            var active = BankPalettePublication.active(manifest);
            active.remove(edit.paletteId());
            var selection =
                    new Selection(
                            slot == null ? null : BankPalettePublication.rows(active),
                            slot,
                            null,
                            null);
            return new Change(
                    edit.bank(),
                    updated,
                    selection,
                    edit.paletteId(),
                    slot == null ? Set.of() : Set.of(edit.paletteId()));
        }

        Path file = AssetWorkspaceFiles.path(bank, FILE);
        byte[] before = Files.exists(file) ? Files.readAllBytes(file) : null;
        var assignments =
                before == null ? json.createObjectNode() : (ObjectNode) json.readTree(before);
        Integer index =
                assignments.has(edit.paletteId())
                        ? assignments.get(edit.paletteId()).intValue()
                        : null;
        if (Integer.valueOf(0).equals(index))
            throw new IllegalStateException("The original palette cannot be removed");
        var assigned = new HashSet<Integer>();
        assignments.elements().forEachRemaining(slot -> assigned.add(slot.intValue()));
        var rows = new ArrayList<Map<String, Object>>();
        boolean published = false;
        for (var row : manifest.at("/output/pipeline/palettes")) {
            int slot = row.path("index").asInt();
            var values = new ArrayList<Integer>();
            row.at("/palette/rgba8888").forEach(value -> values.add(value.intValue()));
            if (index == null
                    && slot != 0
                    && !assigned.contains(slot)
                    && values.equals(palette.convertedRgba8888Colors()))
                throw new IllegalStateException(
                        "Palette slot is ambiguous; reload and publish before deleting");
            if (index != null && slot == index) {
                if (!values.equals(palette.convertedRgba8888Colors()))
                    throw new IllegalStateException("Palette slot changed; reload before deleting");
                published = true;
            } else rows.add(Map.of("index", slot, "rgba8888", values));
        }
        assignments.remove(edit.paletteId());
        var selection =
                new Selection(
                        published ? rows : null, index, index == null ? null : assignments, before);
        return new Change(edit.bank(), updated, selection, null, Set.of());
    }

    void delete(ProjectReference project, AssetSummary bank, AssetBatches.DeleteGlyphPalette edit)
            throws Exception {
        if (bank.family() != AssetFamily.GLYPH_BANK)
            throw new IllegalArgumentException("Select a GlyphBank");
        var material = metadata.read(bank.root(), AssetFamily.GLYPH_BANK).glyphMaterialMetadata();
        var manifest = json.readTree(bank.root().resolve("asset.json").toFile());
        var change = deletion(json, bank.root(), manifest, material, edit);
        var selection = change.selection();
        if (change.removedIdentity() != null || selection.removedSlot() != null)
            requireUnused(project, bank, selection.removedSlot(), change.removedIdentity());
        if (selection.rows() != null) {
            var result =
                    packer.applyPaletteOverhauling(
                            new ApplyPaletteOverhaulingRequest(
                                    new PackerProjectContext(project.name(), project.rootPath()),
                                    p.packer.messages.AssetReference.of(bank.reference().value()),
                                    selection.rows(),
                                    change.retiredIds()));
            if (!result.success()) throw new IllegalArgumentException(result.errorMessage());
        }
        if (selection.assignments() != null)
            AssetWorkspaceFiles.write(json, bank.root().resolve(FILE), selection.assignments());
        var result = metadata.writeGlyphMaterialMetadata(bank.root(), change.material());
        if (!result.successful()) throw new IllegalArgumentException(result.message());
    }

    private void requireUnused(ProjectReference p, AssetSummary bank, Integer index, String ref)
            throws Exception {
        String bankPath =
                p.rootPath()
                        .resolve("assets")
                        .relativize(bank.root())
                        .toString()
                        .replace('\\', '/');
        for (var owner : catalog.list(p, false))
            if (owner.family() == AssetFamily.SCENE_BANK) {
                Path file = owner.root().resolve("scene-bank.studio.json");
                if (Files.exists(file))
                    requireUnusedInScene(
                            json.readTree(file.toFile()),
                            bankPath,
                            bank.assetUuid(),
                            index,
                            ref,
                            owner.name());
            }
    }

    static void requireUnusedInScene(
            JsonNode scene,
            String bankPath,
            String bankUuid,
            Integer index,
            String ref,
            String sceneName) {
        for (var layer : scene.path("layers")) {
            if (!layer.path("enabled").asBoolean()) continue;
            boolean usesBank =
                    layer.has("glyph_bank_uuid")
                            ? bankUuid.equals(layer.path("glyph_bank_uuid").textValue())
                            : bankPath.equals(layer.path("tileset_asset_root").textValue());
            if (!usesBank) continue;
            for (var tile : layer.path("tiles")) {
                if (!tile.path("active").asBoolean()) continue;
                if (ref != null && ref.equals(tile.path("palette_ref").textValue())
                        || index != null
                                && !tile.has("palette_ref")
                                && tile.path("palette_id")
                                                .asInt(layer.path("default_palette_id").asInt())
                                        == index)
                    throw new IllegalStateException("Palette is used by scene " + sceneName);
            }
        }
    }
}
