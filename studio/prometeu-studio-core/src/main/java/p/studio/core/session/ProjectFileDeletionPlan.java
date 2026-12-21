package p.studio.core.session;

import java.util.Optional;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

record ProjectFileDeletionPlan(
        ProjectFileDeletion owner, ProjectSourceFileReader.DeletionSource original)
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
        return Optional.empty();
    }

    @Override
    public boolean dirty() {
        return false;
    }
}
