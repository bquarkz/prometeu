package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import p.packer.Packer;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.project.ProjectReference;

/**
 * Review a single bank and its scene consumers with the same mutation, rebind and packer checks as
 * a batch.
 */
record GlyphCompositionPublication(
        ObjectMapper json, ProjectReference project, Path bank, Mutation mutation) {
    private static final String REGISTRY = "assets/.prometeu/index.json";

    private record Scope(Set<Path> banks, Map<String, String> hashes) {}

    PublishWorkspaceFilesRequest prepare() throws Exception {
        var temp = Files.createTempDirectory("prometeu-glyph-edit-");
        try (var isolated = Packer.bootstrap(json, ignored -> {})) {
            var root = project.rootPath();
            var scope = capture(temp);
            if (scope == null) return null;
            var registry = temp.resolve(REGISTRY);
            if (Files.exists(registry)) {
                var index = (ObjectNode) json.readTree(registry.toFile());
                var rows = index.withArray("assets");
                for (int i = rows.size() - 1; i >= 0; i--) {
                    Path folder =
                            root.resolve("assets")
                                    .resolve(rows.get(i).path("root").asText())
                                    .normalize();
                    if (!scope.banks().contains(folder)) rows.remove(i);
                }
                json.writeValue(registry.toFile(), index);
            }
            var snapshot =
                    new ProjectReference(
                            project.name(),
                            project.version(),
                            project.languageId(),
                            project.stdlibVersion(),
                            project.target(),
                            temp,
                            project.appId(),
                            project.identitySha256(),
                            project.memcardSlots());
            var workspace =
                    new FileAssetBatchWorkspace(
                            json,
                            isolated.workspaceService(),
                            ignored -> {
                                throw new UnsupportedOperationException(
                                        "Composition review does not request the project budget");
                            });
            var request =
                    new Request(
                            workspace.revision(snapshot), List.of(mutation), List.of(), List.of());
            var preview = workspace.preview(snapshot, null, UUID.randomUUID().toString(), request);
            if (!preview.affectedReferences().isEmpty())
                return null; // The interactive workflow collects replacements.
            if (preview.state() != PreviewState.ready && preview.state() != PreviewState.no_op)
                throw new IllegalStateException(
                        preview.diagnostics().stream()
                                .filter(Diagnostic::blocking)
                                .map(Diagnostic::message)
                                .findFirst()
                                .orElse("Glyph composition changed during review"));

            var candidate =
                    temp.resolve(".studio/asset-batches")
                            .resolve(preview.batchId())
                            .resolve("candidate");
            var edits = new ArrayList<PublishWorkspaceFilesRequest.Edit>();
            for (var file : preview.files()) {
                var target = AssetWorkspaceFiles.path(root, file.path());
                if (scope.banks().stream().noneMatch(target::startsWith)) return null;
                byte[] bytes =
                        file.afterSha256() == null
                                ? null
                                : Files.readAllBytes(
                                        AssetWorkspaceFiles.path(candidate, file.path()));
                edits.add(
                        new PublishWorkspaceFilesRequest.Edit(
                                file.path(), file.beforeSha256(), bytes));
            }
            if (!scope.equals(capture(null)))
                throw new IllegalStateException("Bank or scene inputs changed during review");
            return new PublishWorkspaceFilesRequest(
                    new PackerProjectContext(project.name(), root),
                    UUID.randomUUID().toString(),
                    edits);
        } finally {
            try (var files = Files.walk(temp)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList())
                    Files.delete(file);
            }
        }
    }

    private Scope capture(Path mirror) throws Exception {
        Path root = project.rootPath(), assets = root.resolve("assets");
        var manifest = json.readTree(AssetWorkspaceFiles.path(bank, "asset.json").toFile());
        String uuid = manifest.path("asset_uuid").asText();
        var folders = new HashSet<Path>();
        folders.add(bank);
        if (!(mutation instanceof EditGlyphGroup) && !addSceneConsumers(assets, uuid, folders))
            return null;

        var inputs = new TreeMap<String, String>();
        captureFile(inputs, mirror, root.resolve("prometeu.json"));
        if (Files.exists(root.resolve(REGISTRY)))
            captureFile(inputs, mirror, root.resolve(REGISTRY));
        if (mutation instanceof LibraryGlyphs append) {
            UUID.fromString(append.sourceId());
            captureFile(
                    inputs,
                    mirror,
                    assets.resolve(".library").resolve(append.sourceId() + ".json"));
        }
        for (var folder : folders) {
            try (var files = Files.walk(folder)) {
                for (var path : files.filter(Files::isRegularFile).toList()) {
                    if (path.getFileName().toString().equals("asset.json")
                            && !path.getParent().equals(folder)) return null;
                    captureFile(inputs, mirror, path);
                }
            }
        }
        return new Scope(folders, inputs);
    }

    private boolean addSceneConsumers(Path assets, String uuid, Set<Path> folders)
            throws Exception {
        try (var scenes =
                Files.find(
                        assets,
                        Integer.MAX_VALUE,
                        (path, attrs) ->
                                path.getFileName().toString().equals("scene-bank.studio.json")
                                        || attrs.isSymbolicLink())) {
            for (var scene : scenes.toList()) {
                if (Files.isSymbolicLink(scene)) return false;
                boolean referencesBank = false, referencesOther = false;
                for (var layer : json.readTree(scene.toFile()).path("layers")) {
                    if (!layer.path("enabled").asBoolean()) continue;
                    if (layer.has("glyph_bank_uuid")
                            ? uuid.equals(layer.path("glyph_bank_uuid").asText())
                            : bank.equals(
                                    assets.resolve(layer.path("tileset_asset_root").asText())
                                            .normalize())) referencesBank = true;
                    else referencesOther = true;
                }
                if (referencesBank && referencesOther) return false;
                if (referencesBank) folders.add(scene.getParent());
            }
        }
        return true;
    }

    private void captureFile(Map<String, String> inputs, Path mirror, Path path) throws Exception {
        var relative = project.rootPath().relativize(path).toString();
        var bytes = Files.readAllBytes(AssetWorkspaceFiles.path(project.rootPath(), relative));
        inputs.put(relative, AssetWorkspaceFiles.hash(bytes));
        if (mirror != null) {
            var target = AssetWorkspaceFiles.path(mirror, relative);
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        }
    }
}
