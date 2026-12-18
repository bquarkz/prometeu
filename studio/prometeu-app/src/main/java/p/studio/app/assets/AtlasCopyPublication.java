package p.studio.app.assets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import p.packer.PackerWorkspaceService;
import p.packer.messages.ApplyBankCompositionRequest;
import p.packer.messages.AssetReference;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.packer.messages.PublishWorkspaceFilesRequest.Edit;
import p.studio.api.assets.AssetBatches.EditGlyphAtlas;
import p.studio.api.assets.GlyphBanks;
import p.studio.core.assets.DefaultAssetCapacityPolicy;

/** A pure append preserves the meaning of every existing tile, palette and reference. */
record AtlasCopyPublication(
        ObjectMapper json, PackerWorkspaceService packer, PackerProjectContext project, Path bank) {
    private Path file(String name) throws Exception {
        return AssetWorkspaceFiles.path(project.rootPath(), relative(bank.resolve(name)));
    }

    private String relative(Path file) {
        return project.rootPath().relativize(file).toString().replace('\\', '/');
    }

    PublishWorkspaceFilesRequest prepare(EditGlyphAtlas edit) throws Exception {
        Path existingLayout = file(StudioGlyphLayout.FILE);
        if (edit.expectedPixels() == null
                && Files.exists(existingLayout)
                && json.readTree(existingLayout.toFile()).path("version").asInt() == 3) return null;
        var manifest = json.readTree(file("asset.json").toFile());
        if (!manifest.path("output")
                .path("metadata")
                .path("specialization")
                .asText()
                .equals("tilemap")) return null;
        String size = manifest.path("output").path("metadata").path("tile_size").asText("16x16");
        int capacity =
                new DefaultAssetCapacityPolicy()
                        .maxArtifactsForGlyphBank(Map.of("tile_size", size));
        var entries = new ArrayList<GlyphBanks.Entry>();
        var byPath = new HashMap<String, JsonNode>();
        for (var artifact : manifest.path("artifacts")) {
            String path = artifact.path("file").asText();
            byPath.put(path, artifact);
            entries.add(
                    new GlyphBanks.Entry(
                            artifact.path("artifact_id").asText(),
                            artifact.path("index").asInt(),
                            path,
                            null,
                            null,
                            ""));
        }

        int count = entries.size();
        var paths = edit.paths();
        if (edit.copies().isEmpty() || paths.size() != count + edit.copies().size()) return null;
        for (int i = 0; i < count; i++)
            if (!entries.get(i).path().equals(paths.get(i))) return null;
        var added = paths.subList(count, paths.size());
        int tileSize = Integer.parseInt(size.split("x")[0]);
        var bankView =
                new GlyphBanks.Bank(
                        edit.bank(),
                        bank.getFileName().toString(),
                        bank,
                        tileSize,
                        count,
                        capacity,
                        false);
        var cache = GlyphAtlasCache.forProject(project.rootPath());
        var measured = cache.measureDimensions(bankView, entries);
        var dimensions =
                measured.isPresent()
                        ? new LinkedHashMap<>(measured.get().sizes())
                        : StudioGlyphLayout.dimensions(bank, entries);
        if (edit.expectedPixels() != null) {
            if (!edit.expectedPixels()
                    .equals(
                            StudioGlyphLayout.readPixels(
                                    json, bank, entries, capacity, dimensions)))
                throw new IllegalStateException("Atlas changed since it was opened");
        } else if (!edit.expected().equals(StudioGlyphLayout.read(json, bank, entries, capacity)))
            throw new IllegalStateException("Atlas changed since it was opened");
        if (!edit.copies().keySet().equals(new HashSet<>(added))) return null;
        long pixels = dimensions.values().stream().mapToLong(d -> (long) d[0] * d[1]).sum();
        var sourceSizes = new HashMap<String, int[]>();
        for (var entry : entries) sourceSizes.put(entry.path(), dimensions.get(entry.id()));
        for (String path : added) {
            var dim = sourceSizes.get(edit.copies().get(path));
            if (dim == null) return null;
            pixels += (long) dim[0] * dim[1];
        }
        if (pixels > 262144)
            throw new IllegalArgumentException(
                    "The complete selection exceeds the bank pixel budget");
        var slots = edit.positions();
        if (edit.expectedPixels() == null
                && (slots.size() != paths.size()
                        || !slots.keySet().containsAll(edit.expected().keySet())
                        || new HashSet<>(slots.values()).size() != slots.size()
                        || slots.values().stream()
                                .anyMatch(n -> n == null || n < 0 || n >= GlyphBanks.ATLAS_SLOTS)))
            throw new IllegalArgumentException("Invalid atlas positions");

        Path materialFile = file("glyph-material.json");
        if (!Files.isRegularFile(materialFile)
                || Files.exists(file("glyph-material-draft.studio.json"))) return null;
        byte[] before = Files.readAllBytes(materialFile);
        var material = json.readTree(before);
        var groups = material.path("schemas");
        if (!groups.isArray() || groups.isEmpty()) return null;

        var edits = new ArrayList<Edit>();
        var fingerprints = new LinkedHashMap<String, String>();
        var bindings = new HashMap<String, JsonNode>();
        for (String destination : added) {
            String source = edit.copies().get(destination);
            var original = byPath.get(source);
            if (original == null
                    || Path.of(destination).getNameCount() != 1
                    || !destination.endsWith(".png")) return null;
            Path target = file(destination);
            if (Files.exists(target))
                throw new IllegalStateException("Atlas copy destination already exists");
            byte[] content = Files.readAllBytes(file(source));
            String hash = AssetWorkspaceFiles.hash(content);
            if (!hash.equals(original.path("fingerprint").asText())) return null;
            var colors = LibraryGlyphEdits.colors(content, tileSize);
            var group = compatibleGroup(groups, colors);
            if (group == null) return null;
            bindings.put(destination, group);
            fingerprints.put(destination, hash);
            edits.add(new Edit(relative(target), null, content));
        }

        var composition =
                new ApplyBankCompositionRequest(
                        project, AssetReference.of(edit.bank().value()), paths);
        var updated = packer.prepareGlyphCopyManifest(composition, fingerprints);
        var artifacts = json.readTree(updated.content()).path("artifacts");
        for (int i = count; i < paths.size(); i++) {
            var artifact = artifacts.get(i);
            String id = artifact.path("artifact_id").asText();
            if (!(edit.positionsPixels() != null
                    ? edit.positionsPixels().containsKey(id)
                    : slots.containsKey(id)))
                throw new IllegalStateException(
                        "Draft tile identity does not match the bank allocation");
            String path = paths.get(i);
            dimensions.put(id, sourceSizes.get(edit.copies().get(path)));
            ((ObjectNode) bindings.get(path))
                    .withArray("artifact_bindings")
                    .addObject()
                    .put("artifact_id", id)
                    .put("fingerprint", fingerprints.get(path));
        }
        edits.add(updated);
        if (measured.isPresent()
                && !cache.dimensionsStillCurrent(bankView, entries, measured.get()))
            throw new IllegalStateException("Bank images changed while saving the atlas");
        edits.add(
                new Edit(
                        relative(materialFile),
                        AssetWorkspaceFiles.hash(before),
                        json.writeValueAsBytes(material)));
        Path layout = file(StudioGlyphLayout.FILE);
        String previousLayout =
                Files.exists(layout) ? AssetWorkspaceFiles.hash(Files.readAllBytes(layout)) : null;
        if (edit.positionsPixels() != null)
            StudioGlyphLayout.validate(edit.positionsPixels(), dimensions);
        edits.add(
                new Edit(
                        relative(layout),
                        previousLayout,
                        json.writeValueAsBytes(
                                edit.positionsPixels() != null
                                        ? StudioGlyphLayout.pixelDocument(edit.positionsPixels())
                                        : StudioGlyphLayout.document(slots))));
        return new PublishWorkspaceFilesRequest(project, UUID.randomUUID().toString(), edits);
    }

    // Reconciliation assigns new tiles to the first group that fits. Delegate changes to a
    // group's color table to the normal palette workflow, which also updates its variants.
    private static JsonNode compatibleGroup(JsonNode groups, Set<String> colors) {
        for (var group : groups) {
            if (!"ok".equalsIgnoreCase(group.path("status").asText())
                    || !group.path("artifact_bindings").isArray()) return null;
            var palette = new HashSet<String>();
            for (var color : group.path("material_indices")) {
                String value = color.asText().toUpperCase(Locale.ROOT);
                palette.add(value.length() == 7 ? value + "FF" : value);
            }
            if (palette.containsAll(colors)) return group;
            palette.addAll(colors);
            if (palette.size() <= 24) return null;
        }
        return null;
    }
}
