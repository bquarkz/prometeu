package p.studio.compiler.models;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.studio.AppMode;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.DependencyConfig;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.utilities.structures.ReadOnlyList;

public final class DependencyContext {
    public final DependencyConfig config;
    public final Deque<Path> pending = new ArrayDeque<>();

    public final ProjectInfoTable projectInfoTable = new ProjectInfoTable();
    public final ProjectTable projectTable = new ProjectTable();

    public final Map<String, Set<String>> projectNameAndVersions = new HashMap<>();
    public final List<ProjectId> projectIds = new ArrayList<>();
    public final List<List<ProjectId>> dependenciesByProject = new ArrayList<>();

    public Path mainProjectRootPathCanon;
    public FrontendProvider frontendProvider;
    public final Function<String, Optional<FrontendProvider>> frontendResolver;
    public Integer rootStdlib;
    public AppMode target;
    public ProjectId rootProjectId;
    public BuildStack stack;

    private DependencyContext(
            DependencyConfig config,
            Function<String, Optional<FrontendProvider>> frontendResolver) {
        this.config = config;
        this.frontendResolver = frontendResolver;
    }

    public static DependencyContext basedOn(final DependencyConfig config) {
        return basedOn(config, FrontendRegistryService::getProvider);
    }

    public static DependencyContext basedOn(
            DependencyConfig config,
            Function<String, Optional<FrontendProvider>> frontendResolver) {
        return new DependencyContext(config, frontendResolver);
    }

    private ReadOnlyList<ReadOnlyList<ProjectId>> buildDependenciesByProject() {
        return ReadOnlyList.wrap(
                this.dependenciesByProject.stream().map(ReadOnlyList::wrap).toList());
    }

    public ResolvedWorkspace toResolvedWorkspace() {
        if (rootProjectId == null) {
            throw new BuildException(
                    "dependenciesByProjectId: internal error: rootProjectId ProjectId not set");
        }
        if (rootStdlib == null) {
            throw new BuildException("dependenciesByProjectId: internal error: rootStdlib not set");
        }
        final var dependenciesByProject = buildDependenciesByProject();
        final var workspaceGraph = new WorkspaceGraph(projectTable, dependenciesByProject);
        return new ResolvedWorkspace(
                rootProjectId, frontendProvider, rootStdlib, target, workspaceGraph, stack);
    }
}
