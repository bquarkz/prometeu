package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import p.packer.PackerWorkspaceService;
import p.packer.messages.ApplyPaletteOverhaulingRequest;
import p.packer.messages.AssetReference;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.packer.messages.PublishWorkspaceFilesRequest.Edit;
import p.studio.api.assets.AssetBatches.DeleteGlyphPalette;
import p.studio.api.assets.AssetBatches.EditGlyphPalette;
import p.studio.api.assets.AssetBatches.Mutation;
import p.studio.api.project.ProjectReference;
import p.studio.core.assets.metadata.AssetStudioMetadataService;

/** A variant changes material colors and optional publication, never tile geometry or pixels. */
record GlyphVariantPublication(
        ObjectMapper json, PackerWorkspaceService packer, ProjectReference project, Path bank) {
    PublishWorkspaceFilesRequest prepare(Mutation mutation) throws Exception {
        var context = new PackerProjectContext(project.name(), project.rootPath());
        var manifestFile = AssetWorkspaceFiles.path(bank, "asset.json");
        var manifestBytes = Files.readAllBytes(manifestFile);
        var manifest = json.readTree(manifestBytes);
        var materialFile = AssetWorkspaceFiles.path(bank, "glyph-material.json");
        byte[] before = Files.readAllBytes(materialFile);
        var metadata = new AssetStudioMetadataService(json);
        var previous = metadata.decodeGlyphMaterial(materialFile, json.readTree(before));
        var change =
                switch (mutation) {
                    case EditGlyphPalette edit ->
                            new LibraryPaletteEdits.Change(
                                    edit.bank(),
                                    LibraryPaletteEdits.updatedMaterial(previous, edit),
                                    LibraryPaletteEdits.selection(json, bank, manifest, edit),
                                    null,
                                    Set.of());
                    case DeleteGlyphPalette delete ->
                            LibraryPaletteEdits.deletion(json, bank, manifest, previous, delete);
                    default ->
                            throw new IllegalArgumentException(
                                    "Expected a palette variant edit or deletion");
                };
        var selection = change.selection();
        if (selection.removedSlot() != null || change.removedIdentity() != null)
            requireUnused(
                    manifest.path("asset_uuid").asText(),
                    selection.removedSlot(),
                    change.removedIdentity());

        var changes = new ArrayList<Edit>();
        if (selection.rows() != null) {
            var request =
                    new ApplyPaletteOverhaulingRequest(
                            context,
                            AssetReference.of(change.bank().value()),
                            selection.rows(),
                            change.retiredIds());
            var patch = packer.prepareGlyphPaletteManifest(request);
            if (!AssetWorkspaceFiles.hash(manifestBytes).equals(patch.beforeSha256()))
                throw new IllegalStateException("Bank changed while saving the variant");
            changes.add(patch);
        }
        if (!change.material().equals(previous))
            changes.add(
                    sidecar(materialFile, before, metadata.encodeGlyphMaterial(change.material())));
        if (selection.assignments() != null)
            changes.add(
                    sidecar(
                            AssetWorkspaceFiles.path(bank, "library-palettes.studio.json"),
                            selection.previousAssignments(),
                            json.writeValueAsBytes(selection.assignments())));
        return new PublishWorkspaceFilesRequest(context, UUID.randomUUID().toString(), changes);
    }

    private void requireUnused(String bankUuid, Integer slot, String identity) throws Exception {
        var assets = project.rootPath().resolve("assets");
        String address = assets.relativize(bank).toString().replace('\\', '/');
        try (var scenes =
                Files.find(
                        assets,
                        Integer.MAX_VALUE,
                        (file, attrs) ->
                                attrs.isRegularFile() && file.endsWith("scene-bank.studio.json"))) {
            for (var file : scenes.toList())
                LibraryPaletteEdits.requireUnusedInScene(
                        json.readTree(file.toFile()),
                        address,
                        bankUuid,
                        slot,
                        identity,
                        assets.relativize(file.getParent()).toString());
        }
    }

    private Edit sidecar(Path file, byte[] before, byte[] content) {
        return new Edit(
                project.rootPath().relativize(file).toString().replace('\\', '/'),
                before == null ? null : AssetWorkspaceFiles.hash(before),
                content);
    }
}
