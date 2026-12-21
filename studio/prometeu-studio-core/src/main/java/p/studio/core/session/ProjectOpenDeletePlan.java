package p.studio.core.session;

import java.util.Optional;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

record ProjectOpenDeletePlan(
        ProjectFileDeletion owner,
        ProjectSourceFileReader.DeletionSource original,
        ProjectDocumentBinding binding,
        int revision,
        boolean dirty)
        implements ProjectDocuments.DeletePreview {
    @Override
    public String path() {
        return original.source().snapshot().path();
    }

    @Override
    public String sourceId() {
        return original.source().snapshot().id();
    }

    @Override
    public Optional<Integer> openRevision() {
        return Optional.of(revision);
    }
}
