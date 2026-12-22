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
        java.util.Optional<ProjectAnalysisInputs> projectInputs,
        ProjectHighlightAvailability availability,
        List<ProjectDocuments.Document> documents,
        Map<String, VfsSnapshot> versions,
        long lifecycle,
        Map<p.studio.document.api.TextDocument, Long> documentStamps)
        implements ProjectHighlightView {
    ProjectHighlightCapturedView {
        sources = List.copyOf(sources);
        documents = List.copyOf(documents);
        versions = Map.copyOf(versions);
        documentStamps = Map.copyOf(documentStamps);
    }
}
