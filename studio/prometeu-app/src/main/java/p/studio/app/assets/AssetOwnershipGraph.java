package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.Ownership;
import p.studio.api.project.ProjectReference;

/** Descriptive generation graph. No edge executes a producer or a dependent operation. */
final class AssetOwnershipGraph {
    record Record(Ownership ownership, Map<String, String> dependencyInputs, String outputHash) {}

    private final ObjectMapper json;
    private final AssetCatalog catalog;

    AssetOwnershipGraph(ObjectMapper json, AssetCatalog catalog) {
        this.json = json;
        this.catalog = catalog;
    }

    private List<Record> records(ProjectReference project) throws Exception {
        Path file = AssetWorkspaceFiles.path(project.rootPath(), AssetWorkspaceFiles.OWNERSHIP);
        return Files.exists(file)
                ? List.of(json.readValue(file.toFile(), Record[].class))
                : List.of();
    }

    AssetReference resolve(ProjectReference project, AssetReference reference) {
        return resolve(project, reference, catalog.list(project, false));
    }

    private AssetReference resolve(
            ProjectReference project, AssetReference reference, List<AssetSummary> banks) {
        return banks.stream()
                .filter(a ->
                        a.reference().equals(reference)
                                || reference.isAssetRootReference()
                                        && project.rootPath()
                                                .resolve("assets")
                                                .resolve(reference.rawValue())
                                                .normalize()
                                                .equals(a.root()))
                .findFirst()
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Unknown ownership bank: " + reference.value()))
                .reference();
    }

    private Map<String, String> inputs(
            ProjectReference project,
            List<AssetReference> references,
            List<AssetSummary> banks,
            Map<String, String> revisions) {
        var result = new TreeMap<String, String>();
        for (var reference : references) {
            var bank =
                    banks.stream()
                            .filter(a -> a.reference().equals(reference))
                            .findFirst()
                            .orElseThrow(() ->
                                    new IllegalArgumentException(
                                            "Unknown ownership dependency: " + reference.value()));
            String prefix = project.rootPath().relativize(bank.root()) + "/";
            revisions.forEach((path, hash) -> {
                if (path.startsWith(prefix)) result.put(path, hash);
            });
        }
        return result;
    }

    List<Ownership> list(ProjectReference project) throws Exception {
        var records = records(project);
        if (records.isEmpty()) return List.of();
        List<AssetSummary> banks = List.of();
        Map<String, String> revisions = Map.of();
        boolean invalidInputs = false;
        try {
            banks = catalog.list(project, false);
            revisions = AssetWorkspaceFiles.inputs(project.rootPath());
        } catch (IllegalArgumentException invalid) {
            invalidInputs = true;
        }
        var result = new ArrayList<Ownership>();
        for (var record : records) {
            var value = record.ownership();
            Path output = AssetWorkspaceFiles.path(project.rootPath(), value.outputPath());
            boolean missingDependency = false;
            Map<String, String> current;
            try {
                if (invalidInputs)
                    throw new IllegalArgumentException("Ownership inputs unavailable");
                current = inputs(project, value.dependencies(), banks, revisions);
            } catch (IllegalArgumentException missing) {
                missingDependency = true;
                current = Map.of();
            }
            boolean stale =
                    value.stale()
                            || missingDependency
                            || !record.dependencyInputs().equals(current)
                            || !Files.isRegularFile(output)
                            || !Objects.equals(
                                    record.outputHash(),
                                    AssetWorkspaceFiles.hash(Files.readAllBytes(output)));
            result.add(
                    new Ownership(
                            value.owner(),
                            value.outputPath(),
                            value.producer(),
                            value.dependencies(),
                            stale));
        }
        return result;
    }

    void update(ProjectReference project, List<Ownership> declarations) throws Exception {
        if (declarations.isEmpty()) return;
        var records = new LinkedHashMap<String, Record>();
        records(project).forEach(r -> records.put(r.ownership().outputPath(), r));
        var banks = catalog.list(project, false);
        var revisions = AssetWorkspaceFiles.inputs(project.rootPath());
        for (var requested : declarations) {
            var declaration =
                    new Ownership(
                            resolve(project, requested.owner(), banks),
                            requested.outputPath(),
                            requested.producer(),
                            requested.dependencies().stream()
                                    .map(r -> resolve(project, r, banks))
                                    .toList(),
                            requested.stale());
            Path output = AssetWorkspaceFiles.path(project.rootPath(), declaration.outputPath());
            if (!Files.isRegularFile(output))
                throw new IllegalArgumentException(
                        "Declared generated output does not exist: " + declaration.outputPath());
            var dependencies = inputs(project, declaration.dependencies(), banks, revisions);
            String hash = AssetWorkspaceFiles.hash(Files.readAllBytes(output));
            var prior = records.get(declaration.outputPath());
            if (prior != null
                    && Objects.equals(prior.outputHash(), hash)
                    && !prior.dependencyInputs().equals(dependencies))
                dependencies = prior.dependencyInputs();
            records.put(declaration.outputPath(), new Record(declaration, dependencies, hash));
        }
        AssetWorkspaceFiles.write(
                json,
                AssetWorkspaceFiles.path(project.rootPath(), AssetWorkspaceFiles.OWNERSHIP),
                records.values());
    }
}
