package p.studio.app.assets;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import p.animation.AnimationCodec;
import p.animation.AnimationDocument;
import p.animation.AnimationValidator;
import p.packer.PackerWorkspaceService;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.assets.metadata.AssetMetadataService;
import p.studio.api.project.ProjectReference;
import p.studio.core.assets.scene.SceneBankWorkflowService;

/**
 * Actual animation/material/scene references are enumerated before any incompatible publication.
 */
final class AssetBatchReferences {
    record Glyph(Artifact identity, int index, String fingerprint, String content) {}

    private final AssetCatalog catalog;
    private final AssetMetadataService metadata;
    private final PackerWorkspaceService packer;
    private final ObjectMapper json;

    AssetBatchReferences(
            AssetCatalog catalog,
            AssetMetadataService metadata,
            PackerWorkspaceService packer,
            ObjectMapper json) {
        this.catalog = catalog;
        this.metadata = metadata;
        this.packer = packer;
        this.json = json;
    }

    Map<Artifact, Glyph> glyphs(ProjectReference project) throws Exception {
        return glyphs(project, catalog.list(project, false));
    }

    Map<Artifact, Glyph> glyphs(ProjectReference project, List<AssetSummary> assets)
            throws Exception {
        var result = new LinkedHashMap<Artifact, Glyph>();
        for (var bank : assets)
            if (bank.family() == AssetFamily.GLYPH_BANK) {
                var manifest = json.readTree(bank.root().resolve("asset.json").toFile());
                String contract = manifest.path("output").toString();
                for (var artifact : manifest.path("artifacts")) {
                    String id = artifact.path("artifact_id").asText();
                    if (id.isEmpty()) continue;
                    Path file =
                            AssetWorkspaceFiles.path(
                                    project.rootPath(),
                                    project.rootPath()
                                            .relativize(bank.root())
                                            .resolve(artifact.path("file").asText())
                                            .toString());
                    String content =
                            AssetWorkspaceFiles.hash(
                                    (contract
                                                    + ":"
                                                    + artifact.path("file").asText()
                                                    + ":"
                                                    + (Files.isRegularFile(file)
                                                            ? AssetWorkspaceFiles.hash(
                                                                    Files.readAllBytes(file))
                                                            : "missing"))
                                            .getBytes(StandardCharsets.UTF_8));
                    var identity = new Artifact(bank.reference(), id);
                    result.put(
                            identity,
                            new Glyph(
                                    identity,
                                    artifact.path("index").asInt(),
                                    artifact.path("fingerprint").asText(),
                                    content));
                }
            }
        return result;
    }

    List<ReferenceUse> uses(ProjectReference project, Map<Artifact, Glyph> glyphs)
            throws Exception {
        return uses(project, glyphs, catalog.list(project, false));
    }

    List<ReferenceUse> uses(
            ProjectReference project, Map<Artifact, Glyph> glyphs, List<AssetSummary> assets)
            throws Exception {
        var result = new ArrayList<ReferenceUse>();
        for (var owner : assets) {
            for (String file :
                    List.of("animations.studio.json", "glyph-material.json", "studio.asset.json")) {
                Path path = owner.root().resolve(file);
                if (!Files.exists(path)) continue;
                scan(
                        json.readTree(path.toFile()),
                        "",
                        project.rootPath().relativize(path).toString(),
                        owner.reference(),
                        file.startsWith("animations")
                                ? ReferenceKind.animation
                                : ReferenceKind.metadata,
                        result);
            }
            Path scene = owner.root().resolve("scene-bank.studio.json");
            if (!Files.exists(scene)) continue;
            var layers = json.readTree(scene.toFile()).path("layers");
            int layer = 0;
            for (var node : layers) {
                String target = node.path("tileset_asset_root").asText();
                var source =
                        assets.stream()
                                .filter(a -> a.family() == AssetFamily.GLYPH_BANK)
                                .filter(a ->
                                        node.has("glyph_bank_uuid")
                                                ? node.path("glyph_bank_uuid")
                                                        .asText()
                                                        .equals(a.assetUuid())
                                                : a.root()
                                                        .equals(
                                                                project.rootPath()
                                                                        .resolve("assets")
                                                                        .resolve(target)
                                                                        .normalize()))
                                .findFirst()
                                .orElse(null);
                if (source != null && node.path("enabled").asBoolean()) {
                    int tile = 0;
                    for (var value : node.path("tiles")) {
                        int index = value.path("glyph_id").asInt();
                        if (value.path("active").asBoolean()) {
                            String artifactId = value.path("artifact_id").textValue();
                            var glyph =
                                    artifactId != null
                                            ? glyphs.get(
                                                    new Artifact(source.reference(), artifactId))
                                            : glyphs.values().stream()
                                                    .filter(g ->
                                                            g.identity()
                                                                            .bank()
                                                                            .equals(
                                                                                    source
                                                                                            .reference())
                                                                    && g.index() == index)
                                                    .findFirst()
                                                    .orElse(null);
                            if (glyph != null)
                                result.add(
                                        new ReferenceUse(
                                                owner.reference(),
                                                ReferenceKind.scene,
                                                project.rootPath().relativize(scene)
                                                        + "#/layers/"
                                                        + layer
                                                        + "/tiles/"
                                                        + tile,
                                                glyph.identity()));
                        }
                        tile++;
                    }
                }
                layer++;
            }
        }
        return result;
    }

    private void scan(
            JsonNode node,
            String pointer,
            String file,
            AssetReference owner,
            ReferenceKind kind,
            List<ReferenceUse> uses) {
        if (node.isObject()) {
            if (node.path("artifact_id").isTextual())
                uses.add(
                        new ReferenceUse(
                                owner,
                                kind,
                                file + "#" + pointer,
                                new Artifact(owner, node.path("artifact_id").asText())));
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                scan(
                        field.getValue(),
                        pointer + "/" + field.getKey().replace("~", "~0").replace("/", "~1"),
                        file,
                        owner,
                        kind,
                        uses);
            }
        } else if (node.isArray())
            for (int i = 0; i < node.size(); i++)
                scan(node.get(i), pointer + "/" + i, file, owner, kind, uses);
    }

    List<ReferenceUse> apply(
            ProjectReference original, ProjectReference stage, List<Rebind> rebinds)
            throws Exception {
        return apply(original, stage, rebinds, Set.of());
    }

    List<ReferenceUse> apply(
            ProjectReference original,
            ProjectReference stage,
            List<Rebind> rebinds,
            Set<AssetReference> preserveBanks)
            throws Exception {
        var originalAssets = catalog.list(original, false);
        var stageAssets = catalog.list(stage, false);
        var before = glyphs(original, originalAssets);
        var after = glyphs(stage, stageAssets);
        var survivingOwners = new HashSet<AssetReference>();
        stageAssets.forEach(asset -> survivingOwners.add(asset.reference()));
        var affected =
                uses(original, before, originalAssets).stream()
                        .filter(use -> survivingOwners.contains(use.owner()))
                        .filter(use ->
                                !preserveBanks.contains(use.target().bank())
                                        || !use.location().contains("/glyph-material.json#"))
                        .filter(use -> {
                            var a = before.get(use.target());
                            var b = after.get(use.target());
                            return b == null
                                    || a.index() != b.index()
                                    || !a.content().equals(b.content());
                        })
                        .toList();
        var explicit = new HashMap<ReferenceUse, Artifact>();
        for (var rebind : rebinds)
            for (var reference : rebind.references()) {
                if (!affected.contains(reference))
                    throw new IllegalArgumentException(
                            "Rebind names a reference not affected by this candidate: "
                                    + reference.location());
                if (explicit.put(reference, rebind.to()) != null)
                    throw new IllegalArgumentException("Duplicate reference rebind");
                if (!after.containsKey(rebind.to()))
                    throw new IllegalArgumentException(
                            "Replacement artifact is unavailable: " + rebind.to());
            }
        for (var use : affected)
            if (preserveBanks.contains(use.target().bank()) && after.containsKey(use.target()))
                explicit.putIfAbsent(use, use.target());
        if (!explicit.keySet().containsAll(affected))
            return affected.stream().filter(use -> !explicit.containsKey(use)).toList();
        var modified = new LinkedHashMap<Path, JsonNode>();
        var scenes = new HashSet<AssetReference>();
        for (var use : affected) {
            var replacement = after.get(explicit.get(use));
            String[] location = use.location().split("#", 2);
            Path path = AssetWorkspaceFiles.path(stage.rootPath(), location[0]);
            JsonNode document =
                    modified.computeIfAbsent(
                            path,
                            p -> {
                                try {
                                    return json.readTree(p.toFile());
                                } catch (Exception error) {
                                    throw new IllegalStateException(error);
                                }
                            });
            var node = (ObjectNode) document.at(location[1]);
            if (use.kind() == ReferenceKind.scene) {
                String layerPointer = location[1].substring(0, location[1].indexOf("/tiles/"));
                var layer = (ObjectNode) document.at(layerPointer);
                if ((layer.has("glyph_bank_uuid") || node.has("artifact_id"))
                        && !use.target().bank().equals(replacement.identity().bank()))
                    throw new IllegalArgumentException(
                            "Replacement glyph must belong to the scene layer's bank");
                if (node.has("artifact_id"))
                    node.put("artifact_id", replacement.identity().artifactId());
                else node.put("glyph_id", replacement.index());
                if (!layer.has("glyph_bank_uuid")) {
                    var bank =
                            stageAssets.stream()
                                    .filter(a ->
                                            a.reference().equals(replacement.identity().bank()))
                                    .findFirst()
                                    .orElseThrow();
                    layer.put(
                            "tileset_asset_root",
                            stage.rootPath().resolve("assets").relativize(bank.root()).toString());
                }
                scenes.add(use.owner());
            } else {
                if (!use.owner().equals(replacement.identity().bank()))
                    throw new IllegalArgumentException(
                            "Animation/material artifacts belong to their containing bank");
                node.put("artifact_id", replacement.identity().artifactId());
                if (node.has("glyph_id")) node.put("glyph_id", replacement.index());
                if (node.has("fingerprint")) node.put("fingerprint", replacement.fingerprint());
            }
        }
        for (var entry : modified.entrySet())
            AssetWorkspaceFiles.write(json, entry.getKey(), entry.getValue());
        for (var reference : scenes) {
            var bank =
                    stageAssets.stream()
                            .filter(a -> a.reference().equals(reference))
                            .findFirst()
                            .orElseThrow();
            new SceneBankWorkflowService(catalog, json)
                    .writeComposition(
                            stage,
                            bank.root(),
                            metadata.read(bank.root(), bank.family()).sceneBankMetadata());
        }
        validateAnimations(stage);
        return List.of();
    }

    private void validateAnimations(ProjectReference project) throws Exception {
        var layouts = new PackerGlyphBankLayouts(packer, json);
        for (var bank : catalog.list(project, false)) {
            Path file = bank.root().resolve(AnimationDocument.FILE_NAME);
            if (!Files.exists(file)) continue;
            var document = new AnimationCodec().decode(Files.readString(file));
            layouts.withLayout(
                    project.rootPath(),
                    UUID.fromString(bank.assetUuid()),
                    layout -> {
                        new AnimationValidator().requireValid(document, layout);
                        return null;
                    });
        }
    }
}
