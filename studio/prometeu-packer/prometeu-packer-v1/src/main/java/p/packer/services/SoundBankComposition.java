package p.packer.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import p.packer.PackerWorkspacePaths;
import p.packer.PackerWorkspaceService.SoundBankChoices;
import p.packer.PackerWorkspaceService.SoundContents;
import p.packer.PackerWorkspaceService.SoundDestination;
import p.packer.PackerWorkspaceService.SoundLayer;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest.Edit;
import p.packer.messages.assets.AssetFamilyCatalog;
import p.packer.messages.assets.BankMemberName;
import p.packer.messages.assets.SoundSampleLayout;
import p.packer.messages.assets.WavSource;
import p.packer.messages.assets.WavePcm;
import p.packer.models.PackerRegistryEntry;

/** Small guarded publications in the same project lane used by the build. */
record SoundBankComposition(
        PackerProjectContext project, ObjectMapper json, PackerWorkspaceFoundation foundation) {
    private record Composition(
            Path manifest,
            byte[] original,
            ObjectNode declaration,
            Path file,
            byte[] previous,
            ObjectNode bank) {
        boolean contains(String id) {
            for (var sample : bank.path("samples"))
                if (id.equals(sample.path("source_id").textValue())) return true;
            return false;
        }
    }

    SoundBankChoices choices(String sourceId) throws Exception {
        WavSource.canonicalId(sourceId);
        var destinations = new ArrayList<SoundDestination>();
        var uses = new ArrayList<SoundDestination>();
        var parser = new PackerAssetDeclarationParser(json);
        for (var entry : foundation.loadRegistry(project).assets()) {
            Path manifest = path("assets/" + entry.root() + "/asset.json");
            var family = parser.readFamily(manifest);
            if (family != AssetFamilyCatalog.SOUND_BANK && family != AssetFamilyCatalog.MUSIC_BANK)
                continue;
            try {
                var bank = read(entry, manifest, family);
                var row =
                        new SoundDestination(
                                entry.assetUuid(),
                                entry.root(),
                                entry.includedInBuild(),
                                bank.declaration.at("/preload/enabled").asBoolean(),
                                family == AssetFamilyCatalog.MUSIC_BANK);
                if (bank.contains(sourceId)) uses.add(row);
                else if (family == AssetFamilyCatalog.SOUND_BANK
                        && bank.bank.path("samples").size() < 65536
                        && !PackerAssetActionReadService.studioLocked(manifest.getParent()))
                    destinations.add(row);
            } catch (IllegalArgumentException | IOException malformed) {
                // Incomplete compositions are not valid destinations.
            }
        }
        var byPath = Comparator.comparing(SoundDestination::relativeRoot);
        destinations.sort(byPath);
        uses.sort(byPath);
        return new SoundBankChoices(List.copyOf(destinations), List.copyOf(uses));
    }

    SoundContents contents(String uuid) throws Exception {
        var entry =
                foundation
                        .lookup()
                        .findByAssetUuid(foundation.loadRegistry(project), uuid)
                        .orElseThrow();
        var bank =
                read(
                        entry,
                        path("assets/" + entry.root() + "/asset.json"),
                        AssetFamilyCatalog.SOUND_BANK);
        var result = new ArrayList<SoundLayer>();
        long pcmBytes = 0;
        int published = 0;
        boolean measured = true;
        for (var layer : SoundSampleLayout.read(bank.bank)) {
            var sample = layer.sample();
            String source = sample.path("source_id").textValue();
            Path local =
                    source == null
                            ? WavSource.contained(
                                    bank.manifest.getParent(), sample.path("file").asText())
                            : null;
            String file =
                    local == null
                            ? source
                            : project.rootPath()
                                    .toRealPath()
                                    .relativize(local)
                                    .toString()
                                    .replace('\\', '/');
            try {
                var imported =
                        source == null ? null : WavSource.read(project.rootPath(), source, json);
                if (imported != null) file = imported.path();
                if (layer.included()) {
                    Path origin = imported == null ? local : imported.origin(project.rootPath());
                    pcmBytes += WavePcm.decodedBytes(origin);
                    published++;
                }
            } catch (IOException | IllegalArgumentException unavailable) {
                // Keep the draft editable so the user can exclude or repair an unavailable WAV.
                if (layer.included()) measured = false;
            }
            result.add(
                    new SoundLayer(
                            layer.id(),
                            layer.publicName(),
                            layer.index(),
                            source,
                            file,
                            sample.path("codec").asText("PCM16_LE"),
                            sample.path("loop_start").asLong(-1),
                            sample.path("loop_end").asLong(-1)));
        }
        int nameBytes = bank.bank.path("name").asText("").getBytes(StandardCharsets.UTF_8).length;
        return new SoundContents(
                List.copyOf(result),
                measured ? SoundSampleLayout.metadataBytes(nameBytes, published) + pcmBytes : null);
    }

    List<Edit> reorder(String uuid, List<String> expectedOrder, List<String> order)
            throws Exception {
        var entry =
                foundation
                        .lookup()
                        .findByAssetUuid(foundation.loadRegistry(project), uuid)
                        .orElseThrow();
        var manifest = path("assets/" + entry.root() + "/asset.json");
        if (PackerAssetActionReadService.studioLocked(manifest.getParent()))
            throw new IllegalStateException("Bank is locked");
        var bank = read(entry, manifest, AssetFamilyCatalog.SOUND_BANK);
        var samples = new LinkedHashMap<String, ObjectNode>();
        for (var layer : SoundSampleLayout.read(bank.bank))
            samples.put(layer.id(), (ObjectNode) layer.sample());
        if (!expectedOrder.equals(List.copyOf(samples.keySet())))
            throw new IllegalStateException("Sound bank order changed on disk");
        if (order.size() != samples.size() || !samples.keySet().equals(new HashSet<>(order)))
            throw new IllegalArgumentException("Expected every sample exactly once");
        if (order.equals(expectedOrder)) return List.of();
        var sorted = bank.bank.putArray("samples");
        for (String id : order) {
            var sample = samples.get(id);
            // Legacy keys are derived from occurrence order. Pin them before moving duplicate
            // sources.
            if (!sample.has("sample_id")) sample.put("sample_id", id);
            sorted.add(sample);
        }
        return edits(bank);
    }

    List<Edit> setIncluded(String uuid, String sampleId, boolean included) throws Exception {
        var entry =
                foundation
                        .lookup()
                        .findByAssetUuid(foundation.loadRegistry(project), uuid)
                        .orElseThrow();
        var manifest = path("assets/" + entry.root() + "/asset.json");
        if (PackerAssetActionReadService.studioLocked(manifest.getParent()))
            throw new IllegalStateException("Bank is locked");
        var bank = read(entry, manifest, AssetFamilyCatalog.SOUND_BANK);
        var layer =
                SoundSampleLayout.read(bank.bank).stream()
                        .filter(row -> row.id().equals(sampleId))
                        .findFirst()
                        .orElseThrow();
        if (layer.included() == included) return List.of();
        ((ObjectNode) layer.sample()).put("included", included);
        return edits(bank);
    }

    List<Edit> append(String uuid, String sourceId) throws Exception {
        checkSource(sourceId);
        var registry = foundation.loadRegistry(project);
        var entry = foundation.lookup().findByAssetUuid(registry, uuid).orElseThrow();
        var manifest = path("assets/" + entry.root() + "/asset.json");
        if (PackerAssetActionReadService.studioLocked(manifest.getParent()))
            throw new IllegalStateException("Bank is locked");
        var bank = read(entry, manifest, AssetFamilyCatalog.SOUND_BANK);
        return bank.contains(sourceId) ? List.of() : withSample(bank, sourceId);
    }

    List<Edit> create(String folder, String sourceId) throws Exception {
        checkSource(sourceId);
        if (!Arrays.stream(folder.split("/", -1)).allMatch(BankMemberName::valid))
            throw new IllegalArgumentException("Invalid bank address");
        Path root = path("assets/" + folder);
        if (Files.exists(root))
            try (var files = Files.list(root)) {
                if (files.findAny().isPresent())
                    throw new IllegalArgumentException("Bank address already in use");
            }
        var registry = foundation.loadRegistry(project);
        var entry = foundation.allocateIdentity(project, registry, root);
        String name = root.getFileName().toString();
        var manifest =
                json.createObjectNode()
                        .put("schema_version", 1)
                        .put("asset_uuid", entry.assetUuid())
                        .put("name", name)
                        .put("type", "sound_bank");
        manifest.putObject("output").put("format", "SOUND/bank_v1").put("codec", "NONE");
        manifest.putObject("preload").put("enabled", false);
        var bank =
                new Composition(
                        root.resolve("asset.json"),
                        null,
                        manifest,
                        root.resolve("bank.json"),
                        null,
                        emptyBank(name));
        var edits = new ArrayList<>(withSample(bank, sourceId));
        Path index = PackerWorkspacePaths.registryPath(project);
        edits.add(
                edit(
                        index,
                        Files.exists(index) ? Files.readAllBytes(index) : null,
                        foundation.registryBytes(
                                foundation.appendAllocatedEntry(registry, entry))));
        return edits;
    }

    private Composition read(PackerRegistryEntry entry, Path manifest, AssetFamilyCatalog family)
            throws Exception {
        String format = family == AssetFamilyCatalog.MUSIC_BANK ? "MUSIC/bank_v1" : "SOUND/bank_v1";
        byte[] bytes = Files.readAllBytes(manifest);
        if (!(json.readTree(bytes) instanceof ObjectNode declaration)
                || !family.manifestType().equals(declaration.path("type").asText())
                || !entry.assetUuid().equals(declaration.path("asset_uuid").asText())
                || !format.equals(declaration.at("/output/format").asText()))
            throw new IllegalArgumentException("Invalid sound bank declaration");
        var artifacts = declaration.path("artifacts");
        if (!artifacts.isMissingNode() && !artifacts.isArray() || artifacts.size() > 1)
            throw new IllegalArgumentException("Invalid sound bank composition");
        if (artifacts.size() == 1 && !(artifacts.get(0) instanceof ObjectNode))
            throw new IllegalArgumentException("Invalid sound bank artifact");
        Path relative =
                Path.of(artifacts.isEmpty() ? "bank.json" : artifacts.get(0).path("file").asText());
        if (relative.isAbsolute()
                || relative.normalize().startsWith("..")
                || !relative.toString().endsWith(".json")
                || relative.normalize().equals(Path.of("asset.json")))
            throw new IllegalArgumentException("Invalid composition path");
        Path file = path("assets/" + entry.root() + "/" + relative);
        if (artifacts.isEmpty() && !Files.exists(file))
            return new Composition(
                    manifest,
                    bytes,
                    declaration,
                    file,
                    null,
                    emptyBank(declaration.path("name").asText()));
        byte[] previous = Files.readAllBytes(file);
        if (!(json.readTree(previous) instanceof ObjectNode bank)
                || !bank.path("samples").isArray())
            throw new IllegalArgumentException("Invalid sample list");
        return new Composition(manifest, bytes, declaration, file, previous, bank);
    }

    private ObjectNode emptyBank(String name) {
        var bank = json.createObjectNode().put("name", name);
        bank.putArray("samples");
        return bank;
    }

    private List<Edit> withSample(Composition c, String sourceId) throws Exception {
        var samples = c.bank.withArray("samples");
        if (samples.size() >= 65536) throw new IllegalArgumentException("Sound bank is full");
        var used = new HashSet<String>();
        for (var layer : SoundSampleLayout.read(c.bank)) used.add(layer.publicName());
        String file =
                Path.of(WavSource.read(project.rootPath(), sourceId, json).path())
                        .getFileName()
                        .toString();
        String stem =
                file.substring(0, file.length() - 4)
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9_]+", "_");
        if (!stem.matches("[a-z_].*")) stem = "s_" + stem;
        String id = stem;
        for (int suffix = 2; used.contains(id); suffix++) id = stem + "_" + suffix;
        samples.addObject()
                .put("sample_id", UUID.randomUUID().toString())
                .put("public_name", id)
                .put("source_id", sourceId)
                .put("codec", "PCM16_LE");
        return edits(c);
    }

    private List<Edit> edits(Composition c) throws Exception {
        byte[] bytes = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(c.bank);
        var artifacts = c.declaration.withArray("artifacts");
        var artifact =
                artifacts.isEmpty()
                        ? artifacts
                                .addObject()
                                .put("file", "bank.json")
                                .put("index", 0)
                                .put("artifact_id", UUID.randomUUID().toString())
                        : (ObjectNode) artifacts.get(0);
        artifact.put("fingerprint", PackerFilePublication.hash(bytes));
        return List.of(
                edit(c.file, c.previous, bytes),
                edit(
                        c.manifest,
                        c.original,
                        json.writerWithDefaultPrettyPrinter().writeValueAsBytes(c.declaration)));
    }

    private void checkSource(String id) throws Exception {
        WavSource.read(project.rootPath(), id, json).origin(project.rootPath());
    }

    private Path path(String relative) throws Exception {
        return PackerFilePublication.contained(project.rootPath(), relative);
    }

    private Edit edit(Path file, byte[] before, byte[] bytes) throws Exception {
        return new Edit(
                project.rootPath().relativize(file).toString().replace('\\', '/'),
                before == null ? null : PackerFilePublication.hash(before),
                bytes);
    }
}
