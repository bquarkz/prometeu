package p.studio.compiler.workspaces;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import p.studio.api.project.ProjectDependencyRoots;
import p.studio.compiler.messages.DependencyConfig;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.utilities.logs.LogAggregator;

/** Uses the build's graph rather than independently interpreting dependency declarations. */
public final class AuthoringDependencyRoots implements ProjectDependencyRoots {
    @Override
    public List<Path> resolve(Path project) {
        return layout(project).dependencies();
    }

    @Override
    public Layout layout(Path project) {
        var manifest = project.resolve("prometeu.json");
        if (!Files.isRegularFile(manifest)) return new Layout(List.of(), java.util.Map.of());
        try {
            var dependencies = new ObjectMapper().readTree(manifest.toFile()).path("dependencies");
            if (dependencies.isMissingNode() || dependencies.isEmpty())
                return new Layout(List.of(), java.util.Map.of());
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading " + manifest, failure);
        }
        var workspace =
                DependencyService.INSTANCE.run(
                        new DependencyConfig(false, project), LogAggregator.empty());
        var graph = workspace.graph();
        var pending = new ArrayDeque<ProjectId>();
        var visited = new HashSet<ProjectId>();
        var result = new ArrayList<Path>();
        var sourceRoots = new java.util.LinkedHashMap<Path, List<Path>>();
        pending.add(workspace.mainProjectId());
        while (!pending.isEmpty()) {
            var id = pending.removeFirst();
            if (!visited.add(id)) continue;
            var descriptor = graph.projectDescriptor(id);
            sourceRoots.put(
                    descriptor.getRootPath(),
                    descriptor.getSourceRoots().asCollection().stream().toList());
            if (!id.equals(workspace.mainProjectId())) result.add(descriptor.getRootPath());
            graph.dependencies(id).forEach(pending::addLast);
        }
        return new Layout(result, sourceRoots);
    }
}
