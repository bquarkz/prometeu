package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.packer.messages.PublishWorkspaceFilesRequest.Edit;
import p.studio.api.assets.AssetBatches.EditGlyphGroup;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialArtifactBinding;
import p.studio.core.assets.metadata.AssetStudioMetadataService;

record GlyphGroupPublication(
        ObjectMapper json, PackerWorkspaceService packer, PackerProjectContext project, Path bank) {
    PublishWorkspaceFilesRequest prepare(EditGlyphGroup edit) throws Exception {
        Path manifestFile = AssetWorkspaceFiles.path(bank, "asset.json");
        Path materialFile = AssetWorkspaceFiles.path(bank, "glyph-material.json");
        if (!Files.isRegularFile(materialFile)
                || Files.exists(AssetWorkspaceFiles.path(bank, "glyph-material-draft.studio.json")))
            return null;
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        var manifest = json.readTree(manifestBytes);
        if (manifest.path("schema_version").asInt() != 2 || manifest.path("artifacts").isEmpty())
            return null;
        if (!manifest.path("output")
                .path("metadata")
                .path("specialization")
                .asText()
                .equals("tilemap")) return null;

        var metadata = new AssetStudioMetadataService(json);
        byte[] materialBytes = Files.readAllBytes(materialFile);
        var old = metadata.read(bank, AssetFamily.GLYPH_BANK).glyphMaterialMetadata();
        if (old == null) return null;
        var tileSize = manifest.path("output").path("metadata").path("tile_size").asText();
        int size =
                switch (tileSize) {
                    case "8x8" -> 8;
                    case "16x16" -> 16;
                    case "32x32" -> 32;
                    default -> 0;
                };
        if (size == 0) return null;

        var bindings = new LinkedHashMap<String, AssetStudioGlyphMaterialArtifactBinding>();
        var colorsById = new LinkedHashMap<String, Set<String>>();
        var colorsByHash = new HashMap<String, Set<String>>();
        var tileHashes = new LinkedHashMap<Path, String>();
        for (var artifact : manifest.path("artifacts")) {
            Path file = AssetWorkspaceFiles.path(bank, artifact.path("file").asText());
            byte[] png = Files.readAllBytes(file);
            String hash = AssetWorkspaceFiles.hash(png);
            if (!hash.equals(artifact.path("fingerprint").asText())) return null;
            String id = artifact.path("artifact_id").asText();
            tileHashes.put(file, hash);
            if (bindings.put(id, new AssetStudioGlyphMaterialArtifactBinding(id, hash)) != null)
                return null;
            var colors = colorsByHash.get(hash);
            if (colors == null) {
                colors = LibraryGlyphEdits.colors(png, size);
                if (colors.size() > 24)
                    throw new IllegalStateException("A tile exceeds 24 exact colors");
                colorsByHash.put(hash, colors);
            }
            colorsById.put(id, colors);
        }

        Path unassignedFile = AssetWorkspaceFiles.path(bank, "library-unassigned.studio.json");
        byte[] unassignedBytes =
                Files.exists(unassignedFile) ? Files.readAllBytes(unassignedFile) : null;
        var unassigned = new LinkedHashSet<String>();
        if (unassignedBytes != null) {
            var document = json.readTree(unassignedBytes);
            if (document.path("version").asInt() != 1 || !document.path("tiles").isArray())
                return null;
            document.path("tiles").forEach(tile -> unassigned.add(tile.asText()));
        }
        var material =
                LibraryGlyphEdits.reconcile(
                        old, edit, bindings, colorsById, unassigned, materialFile);
        var previous = BankPalettePublication.active(manifest);
        var active = BankPalettePublication.active(material, previous);
        if (previous.isEmpty() || !active.keySet().containsAll(previous.keySet())) return null;
        var manifestEdit =
                packer.prepareGlyphGroupManifest(
                        BankPalettePublication.request(
                                project, edit.bank().value(), active, Set.of()));
        if (!AssetWorkspaceFiles.hash(manifestBytes).equals(manifestEdit.beforeSha256()))
            throw new IllegalStateException("Bank changed while saving the group");
        for (var entry : tileHashes.entrySet())
            if (!entry.getValue()
                    .equals(AssetWorkspaceFiles.hash(Files.readAllBytes(entry.getKey()))))
                throw new IllegalStateException("Tile changed while saving the group");

        var edits = new ArrayList<Edit>();
        edits.add(manifestEdit);
        edits.add(sidecar(materialFile, materialBytes, metadata.encodeGlyphMaterial(material)));
        edits.add(
                sidecar(
                        unassignedFile,
                        unassignedBytes,
                        json.writeValueAsBytes(Map.of("version", 1, "tiles", unassigned))));
        return new PublishWorkspaceFilesRequest(project, UUID.randomUUID().toString(), edits);
    }

    private Edit sidecar(Path file, byte[] before, byte[] content) {
        return new Edit(
                project.rootPath().relativize(file).toString().replace('\\', '/'),
                before == null ? null : AssetWorkspaceFiles.hash(before),
                content);
    }
}
