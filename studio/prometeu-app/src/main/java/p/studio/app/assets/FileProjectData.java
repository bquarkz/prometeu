package p.studio.app.assets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;
import p.assets.AssetNamespace;
import p.assets.DataModel;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.studio.api.assets.ProjectData;
import p.studio.api.automation.ProjectAccess;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectSession;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.utilities.PrometeuManifestUtils;

public final class FileProjectData implements ProjectData {
    private final ObjectMapper json = new ObjectMapper();
    private final ProjectSession session;
    private final ProjectAccess access;
    private final PackerWorkspaceService packer;
    private final PackerProjectContext project;

    public FileProjectData(
            ProjectSession session, PackerWorkspaceService packer, ProjectAccess access) {
        this.session = session;
        this.access = access;
        this.packer = packer;
        var ref = session.projectReference();
        project = new PackerProjectContext(ref.name(), ref.rootPath());
    }

    private List<DataModel> models() {
        var ref = session.projectReference();
        var provider = FrontendRegistryService.getProvider(ref.languageId()).orElseThrow();
        var projects = new LinkedHashSet<Path>();
        var pending = new ArrayDeque<Path>();
        pending.add(project.rootPath());
        while (!pending.isEmpty()) {
            var root = pending.remove();
            if (!projects.add(root)) continue;
            var issues = BuildingIssueSink.empty();
            var manifest =
                    PrometeuManifestUtils.buildManifest(
                                    project.rootPath(), root.resolve("prometeu.json"), issues)
                            .orElseThrow(() ->
                                    new IllegalStateException(
                                            "Cannot resolve Data model sources in "
                                                    + root
                                                    + ": "
                                                    + issues));
            if (!manifest.language().equalsIgnoreCase(ref.languageId()))
                throw new IllegalArgumentException("Incompatible Data model language in " + root);
            for (var dep : manifest.dependencies()) pending.add(dep.canonPath());
        }
        return provider.dataModels(
                List.copyOf(projects),
                ref.stdlibVersion(),
                p.studio.AppMode.valueOf(ref.target().name()));
    }

    private Path file(String root) {
        try {
            Path relative = Path.of(root);
            if (root.isBlank()
                    || relative.isAbsolute()
                    || !relative.normalize().equals(relative)
                    || relative.startsWith(".."))
                throw new IllegalArgumentException("Invalid Data root: " + root);
            return AssetWorkspaceFiles.path(
                    project.rootPath(),
                    Path.of("assets").resolve(relative).resolve("asset.json").toString());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode read(String root) {
        try {
            return json.readTree(file(root).toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public Catalog catalog() {
        try (var lease = access.enterManual(project.rootPath())) {
            var models = models();
            var allowed =
                    models.stream()
                            .map(DataModel::name)
                            .collect(java.util.stream.Collectors.toSet());
            var entries = new ArrayList<Entry>();
            for (var row : packer.romEntries(project)) {
                if (row.model() != null && allowed.contains(row.model()))
                    entries.add(
                            new Entry(
                                    AssetNamespace.ROM.address(row.root()),
                                    row.uuid(),
                                    row.id(),
                                    row.root(),
                                    row.model()));
            }
            entries.sort(Comparator.comparing(Entry::address));
            return new Catalog(models, entries);
        }
    }

    private byte[] bytes(Entry entry) throws IOException {
        return Files.readAllBytes(file(entry.root()));
    }

    private ObjectNode manifest(Entry entry, byte[] bytes) throws IOException {
        var doc = json.readTree(bytes);
        if (!(doc instanceof ObjectNode object)
                || !"rom".equals(doc.path("type").asText())
                || !entry.uuid().equals(doc.path("asset_uuid").asText())
                || !entry.model().equals(doc.path("model").asText())
                || !doc.path("values").isObject()
                || doc.has("authoring"))
            throw new IllegalStateException("Data definition changed: " + entry.address());
        return object;
    }

    @Override
    public Document open(Entry entry) {
        try (var lease = access.enterManual(project.rootPath())) {
            return document(entry);
        }
    }

    private Document document(Entry entry) {
        try {
            byte[] raw = bytes(entry);
            var fields = manifest(entry, raw).path("values");
            var values = new LinkedHashMap<String, Object>();
            fields.properties()
                    .forEach(field ->
                            values.put(
                                    field.getKey(),
                                    json.convertValue(field.getValue(), Object.class)));
            return new Document(entry, AssetWorkspaceFiles.hash(raw), values);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void validate(DataModel model, Map<String, Object> values) {
        if (!models().contains(model))
            throw new IllegalStateException("Data model changed: " + model.name());
        model.validate(values);
    }

    @Override
    public Document create(String name, DataModel model, Map<String, Object> values) {
        try (var lease = access.enterManual(project.rootPath())) {
            validate(model, values);
            var folder = AssetNamespace.ROM.authoringFolder(name);
            BankAddressAvailability.check(project.rootPath(), AssetNamespace.ROM, folder, null);
            var row = packer.createRom(project, folder, model.name(), values);
            return document(
                    new Entry(
                            AssetNamespace.ROM.address(folder),
                            row.uuid(),
                            row.id(),
                            folder,
                            model.name()));
        }
    }

    @Override
    public Document save(Document expected, DataModel model, Map<String, Object> values) {
        try (var lease = access.enterManual(project.rootPath())) {
            validate(model, values);
            var entry = expected.entry();
            byte[] previous = bytes(entry);
            if (!model.name().equals(entry.model())
                    || !AssetWorkspaceFiles.hash(previous).equals(expected.revision()))
                throw new IllegalStateException("Data changed since opening: " + entry.address());
            var doc = manifest(entry, previous);
            for (var field : doc.path("values").properties()) {
                if (!values.containsKey(field.getKey()))
                    throw new IllegalStateException(
                            "Data contains a field outside the current model: " + field.getKey());
            }
            doc.set("values", json.valueToTree(values));
            byte[] updated = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(doc);
            var edit =
                    new PublishWorkspaceFilesRequest.Edit(
                            "assets/" + entry.root() + "/asset.json", expected.revision(), updated);
            packer.publishWorkspaceFiles(
                    new PublishWorkspaceFilesRequest(
                            project, UUID.randomUUID().toString(), List.of(edit)));
            return new Document(entry, AssetWorkspaceFiles.hash(updated), values);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public List<String> uses(Entry entry) {
        var result = new TreeSet<String>();
        try (var lease = access.enterManual(project.rootPath())) {
            for (var row : packer.romEntries(project)) {
                if (row.model() == null) continue;
                var values = read(row.root()).path("values");
                if (values.findValues("asset_uuid").stream()
                        .anyMatch(id -> entry.uuid().equalsIgnoreCase(id.asText())))
                    result.add(AssetNamespace.ROM.address(row.root()));
            }
        }
        result.addAll(
                p.studio.core.project.ArenaBankReferences.find(
                        project.rootPath(), entry.uuid(), Set.of(entry.address())));
        var references =
                session.language()
                        .relocateAsset(entry.id(), entry.address(), () -> false)
                        .toCompletableFuture()
                        .join();
        if (references.status() == ProjectLanguageService.RenameStatus.READY) {
            references.savedFiles().stream()
                    .filter(f -> !f.edits().isEmpty())
                    .forEach(f -> result.add(f.path()));
            if (references.editors() != null)
                references.editors().files().stream()
                        .filter(f -> !f.edits().isEmpty())
                        .forEach(f -> result.add(f.path()));
        } else {
            // PLAN-17: reference analysis must fail closed until its replacement exists.
            throw new IllegalStateException(
                    "Asset reference analysis unavailable: " + references.message());
        }
        return List.copyOf(result);
    }
}
