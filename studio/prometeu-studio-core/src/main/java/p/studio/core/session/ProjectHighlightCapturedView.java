package p.studio.core.session;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectAnalysisInputs;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightAvailability;
import p.studio.api.session.ProjectHighlightScope;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;
import p.studio.api.session.ProjectHighlightView;
import p.vfs.api.VfsSnapshot;

record ProjectHighlightCapturedView(
        DefaultProjectHighlightContext owner,
        long generation,
        long dependencyGeneration,
        ProjectDocuments.Document target,
        ProjectHighlightSource targetSource,
        List<ProjectHighlightSource> sources,
        List<p.studio.api.session.ProjectHighlightResource> installedResources,
        List<p.studio.api.session.ProjectHighlightDependencyIndex> dependencyIndices,
        DependencyIndexInventory.Snapshot dependencySnapshot,
        boolean requireDependencyIndices,
        java.util.Optional<ProjectAnalysisInputs> projectInputs,
        ProjectHighlightAvailability availability,
        ProjectHighlightModuleInventory moduleInventory,
        boolean sdkSourcesComplete,
        Set<ProjectHighlightScope> scopes,
        Optional<ProjectSourceReader.DependencySources> dependencySources,
        Set<ProjectHighlightSource> dependencyMembers,
        Set<ProjectSourceReader.SolutionSource> ownershipCandidates,
        Optional<Set<ProjectSourceReader.SolutionSource>> ownedByDependencies,
        List<ProjectDocuments.Document> documents,
        Map<String, VfsSnapshot> versions,
        long lifecycle,
        Map<p.studio.document.api.TextDocument, Long> documentStamps)
        implements ProjectHighlightView {
    @Override
    public boolean moduleSurfaceConfirmed(ProjectHighlightSource source) {
        if (!dependencyMembers.contains(source)) return moduleInventory.confirms(source);
        if (source.role() != ProjectHighlightSourceRole.MODULE_SURFACE
                || source.moduleProject() == null
                || source.revision().isEmpty()
                || dependencySources
                        .filter(ProjectSourceReader.DependencySources::complete)
                        .isEmpty()
                || !moduleInventory.solutionEnumerated()) return false;
        var local =
                new ProjectHighlightModuleInventory.Module(
                        ProjectHighlightModuleInventory.SOLUTION,
                        source.moduleProject(),
                        source.modulePath());
        var excluded = ownedByDependencies.orElse(Set.of());
        for (var request : moduleInventory.sources().getOrDefault(local, Set.of())) {
            if (!(request instanceof ProjectSourceReader.SolutionSource solutionSource)
                    || !excluded.contains(solutionSource)) return false;
        }
        return dependencyMembers.stream()
                        .filter(member ->
                                member.role() == ProjectHighlightSourceRole.MODULE_SURFACE
                                        && source.moduleProject().equals(member.moduleProject())
                                        && source.modulePath().equals(member.modulePath()))
                        .limit(2)
                        .count()
                == 1;
    }

    @Override
    public ProjectHighlightScope sourceScope(ProjectHighlightSource source) {
        return dependencyMembers.contains(source)
                ? ProjectHighlightScope.DEPENDENCIES
                : ProjectHighlightView.scopeOf(source);
    }

    @Override
    public Optional<java.nio.file.Path> dependencyRoot(ProjectHighlightSource source) {
        if (!dependencyMembers.contains(source)
                || !(source.request().orElse(null)
                        instanceof ProjectSourceReader.SolutionSource request))
            return Optional.empty();
        return dependencySources
                .map(inventory -> inventory.sources().get(request))
                .flatMap(ProjectSourceReader.DependencySource::root);
    }

    @Override
    public boolean scopeComplete(ProjectHighlightScope scope) {
        if (target == null && !scopes.contains(scope)) return false;
        return switch (scope) {
            case PROJECT ->
                    availability.projectComplete()
                            && moduleInventory.solutionEnumerated()
                            && dependencySnapshot.admittedRoots().isPresent()
                            && ownedByDependencies.isPresent();
            case DEPENDENCIES ->
                    dependencySources
                            .filter(ProjectSourceReader.DependencySources::complete)
                            .isPresent();
            case SDK -> sdkSourcesComplete;
        };
    }

    @Override
    public boolean dependencyIndicesAvailable() {
        return dependencySnapshot.available();
    }

    ProjectHighlightCapturedView {
        sources = List.copyOf(sources);
        scopes = Set.copyOf(scopes);
        dependencyMembers = Set.copyOf(dependencyMembers);
        ownershipCandidates = Set.copyOf(ownershipCandidates);
        ownedByDependencies = ownedByDependencies.map(Set::copyOf);
        installedResources = List.copyOf(installedResources);
        dependencyIndices = List.copyOf(dependencyIndices);
        documents = List.copyOf(documents);
        versions = Map.copyOf(versions);
        documentStamps = Map.copyOf(documentStamps);
    }
}
