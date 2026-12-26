package p.studio.core.session;

import java.util.List;
import java.util.Map;
import p.studio.api.session.ProjectAnalysisInputs;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightAvailability;
import p.studio.api.session.ProjectHighlightSource;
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
        java.util.Optional<ProjectAnalysisInputs> projectInputs,
        ProjectHighlightAvailability availability,
        ProjectHighlightModuleInventory moduleInventory,
        List<ProjectDocuments.Document> documents,
        Map<String, VfsSnapshot> versions,
        long lifecycle,
        Map<p.studio.document.api.TextDocument, Long> documentStamps)
        implements ProjectHighlightView {
    @Override
    public boolean moduleSurfaceConfirmed(ProjectHighlightSource source) {
        return moduleInventory.confirms(source);
    }

    @Override
    public boolean dependencyIndicesAvailable() {
        return dependencySnapshot.available();
    }

    ProjectHighlightCapturedView {
        sources = List.copyOf(sources);
        installedResources = List.copyOf(installedResources);
        dependencyIndices = List.copyOf(dependencyIndices);
        documents = List.copyOf(documents);
        versions = Map.copyOf(versions);
        documentStamps = Map.copyOf(documentStamps);
    }
}
