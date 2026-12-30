package p.studio.core.project;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import p.assets.AssetNamespace;
import p.packer.messages.assets.PublishedBankMembers;
import p.studio.api.project.GameObjectDocument.BankOption;
import p.studio.api.project.GameObjectDocument.MemberOption;

final class ArenaBankOptions {
    private ArenaBankOptions() {}

    static List<BankOption> read(Path project, Set<UUID> filter) {
        var result = new ArrayList<BankOption>();
        var assets = project.resolve("assets");
        var registry = assets.resolve(".prometeu/index.json");
        if (!Files.isRegularFile(registry)) return List.of();
        var json = ProjectSceneFiles.JSON;
        try {
            var root = assets.toRealPath();
            for (var entry : json.readTree(registry.toFile()).path("assets")) {
                if (!entry.path("included_in_build").asBoolean(true)) continue;
                var relative = entry.path("root").asText().replace('\\', '/');
                String uuid = entry.path("asset_uuid").textValue();
                if (!filter.isEmpty() && uuid != null && !filter.contains(UUID.fromString(uuid)))
                    continue;
                Path manifest;
                try {
                    manifest = root.resolve(relative).resolve("asset.json").toRealPath();
                } catch (NoSuchFileException missing) {
                    // A removed bank remains a repairable authoring problem at its references.
                    continue;
                }
                if (!manifest.startsWith(root))
                    throw new IOException("Asset manifest escapes project: " + relative);
                var doc = json.readTree(manifest.toFile());
                var family = doc.path("type").asText();
                if (!family.equals("sound_bank")
                        && !family.equals("glyph_bank")
                        && !family.equals("rom")) continue;
                if (uuid == null) uuid = doc.path("asset_uuid").textValue();
                if (uuid == null) continue;
                var bankId = UUID.fromString(uuid);
                if (!filter.isEmpty() && !filter.contains(bankId)) continue;
                var members =
                        family.equals("rom")
                                ? doc.path("values").isObject() && doc.path("model").isTextual()
                                        ? List.of(
                                                new MemberOption(
                                                        "data",
                                                        doc.path("model").asText(),
                                                        doc.path("model").asText()))
                                        : List.<MemberOption>of()
                                : PublishedBankMembers.read(json, manifest.getParent(), doc)
                                        .rows()
                                        .stream()
                                        .map(row ->
                                                new MemberOption(
                                                        row.route(), row.id(), row.label()))
                                        .toList();
                result.add(
                        new BankOption(
                                bankId,
                                AssetNamespace.fromManifestType(family).address(relative),
                                family,
                                members));
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading arena bank choices for " + project, failure);
        }
        return List.copyOf(result);
    }
}
