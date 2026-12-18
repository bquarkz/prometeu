package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.studio.api.assets.AssetBatches.MoveGlyphBank;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.project.ProjectReference;

/**
 * Prepared and published under the same project lane. A directory move preserves all tile and
 * palette files.
 */
record GlyphBankRename(ObjectMapper json, ProjectReference project, Path source, Path target) {
    private String relative(Path file) {
        return project.rootPath().relativize(file).toString().replace('\\', '/');
    }

    PublishWorkspaceFilesRequest prepare(
            MoveGlyphBank move, List<PublishWorkspaceFilesRequest.Edit> settings) throws Exception {
        Path assets = project.rootPath().resolve("assets");
        var oldAddress = assets.relativize(source).toString().replace('\\', '/');
        var registry = AssetWorkspaceFiles.path(project.rootPath(), "assets/.prometeu/index.json");
        var originalRegistry = Files.readAllBytes(registry);
        var registryHash = AssetWorkspaceFiles.hash(originalRegistry);
        var edits = new ArrayList<PublishWorkspaceFilesRequest.Edit>();
        byte[] registryContent = originalRegistry;
        boolean detailsPrepared = false;
        for (var edit : settings) {
            if (edit.path().equals(relative(registry))) {
                if (!registryHash.equals(edit.beforeSha256()))
                    throw new IllegalStateException("Bank registration changed");
                registryContent = edit.content();
            } else {
                var oldFile = AssetWorkspaceFiles.path(project.rootPath(), edit.path());
                if (!oldFile.getParent().equals(source))
                    throw new IllegalStateException("Unexpected bank settings path");
                var newFile = target.resolve(oldFile.getFileName());
                edits.add(
                        new PublishWorkspaceFilesRequest.Edit(
                                relative(newFile), edit.beforeSha256(), edit.content()));
                if (oldFile.endsWith("asset-details.studio.json")) detailsPrepared = true;
            }
        }
        var index = json.readTree(registryContent);
        ObjectNode entry = null;
        for (var row : index.path("assets")) {
            String address = row.path("root").asText();
            if (address.equals(move.destination()) || address.startsWith(move.destination() + "/"))
                throw new IllegalStateException("The destination is already registered");
            if (address.startsWith(oldAddress + "/")) return null;
            if (row.path("asset_id").asText().equals(move.bank().rawValue()))
                entry = (ObjectNode) row;
        }
        byte[] manifest = Files.readAllBytes(source.resolve("asset.json"));
        if (entry == null
                || !entry.path("root").asText().equals(oldAddress)
                || !entry.path("asset_uuid")
                        .asText()
                        .equals(json.readTree(manifest).path("asset_uuid").asText()))
            throw new IllegalStateException("Bank registration changed; reopen the editor");
        // Path-based scenes require the existing scene composition emitter. UUID consumers follow
        // the registry.
        try (var files =
                Files.find(
                        assets,
                        Integer.MAX_VALUE,
                        (file, attrs) ->
                                attrs.isRegularFile()
                                        && file.getFileName()
                                                .toString()
                                                .equals("scene-bank.studio.json"))) {
            for (var file : files.toList())
                for (var layer : json.readTree(file.toFile()).path("layers"))
                    if (!layer.has("glyph_bank_uuid")
                            && layer.path("tileset_asset_root").asText().equals(oldAddress))
                        return null;
        }
        try (var files = Files.walk(source)) {
            for (var file : (Iterable<Path>) files::iterator) {
                if (Files.isSymbolicLink(file))
                    throw new IllegalArgumentException("Bank contains a symbolic link");
                if (file.endsWith("asset.json") && !file.equals(source.resolve("asset.json")))
                    return null;
            }
        }
        entry.put("root", move.destination());
        edits.add(
                new PublishWorkspaceFilesRequest.Edit(
                        relative(registry),
                        registryHash,
                        json.writerWithDefaultPrettyPrinter().writeValueAsBytes(index)));
        if (move.details() != null && !detailsPrepared) {
            var path = source.resolve("asset-details.studio.json");
            var before = Files.exists(path) ? Files.readAllBytes(path) : null;
            var saved = before == null ? null : json.readTree(before);
            if (saved != null
                    && (saved.path("version").asInt() != 1
                            || !saved.path("description").isTextual()
                            || !saved.path("name").isTextual()))
                throw new IllegalStateException("Invalid asset details");
            var details =
                    new GlyphBanks.Details(
                            source.getFileName().toString(),
                            saved == null ? "" : saved.get("description").textValue());
            if (!details.equals(move.expectedDetails())
                    || !move.details().name().equals(target.getFileName().toString())
                    || move.details().description().length() > 4096)
                throw new IllegalStateException("Bank details changed; reopen the editor");
            edits.add(
                    new PublishWorkspaceFilesRequest.Edit(
                            relative(target.resolve(path.getFileName())),
                            before == null ? null : AssetWorkspaceFiles.hash(before),
                            json.writeValueAsBytes(
                                    Map.of(
                                            "version",
                                            1,
                                            "name",
                                            move.details().name(),
                                            "description",
                                            move.details().description()))));
        }
        for (var patch : move.sources())
            edits.add(AssetWorkspaceFiles.sourceEdit(project.rootPath(), patch));
        var rename =
                new PublishWorkspaceFilesRequest.BankRename(
                        relative(source), relative(target), AssetWorkspaceFiles.hash(manifest));
        return new PublishWorkspaceFilesRequest(
                new PackerProjectContext(project.name(), project.rootPath()),
                UUID.randomUUID().toString(),
                edits,
                rename);
    }
}
