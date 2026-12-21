package p.studio.core.session;

import java.util.Optional;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;

record ProjectTranslatedMovePreview(
        ProjectDocumentAdapter owner,
        ProjectSourceReader.Request request,
        ProjectSourceReader.Snapshot observed,
        ProjectDocuments.MovePreview delegate)
        implements ProjectDocuments.MovePreview {
    @Override
    public String path() {
        return delegate.path();
    }

    @Override
    public String sourceId() {
        return delegate.sourceId();
    }

    @Override
    public String destinationPath() {
        return delegate.destinationPath();
    }

    @Override
    public Optional<Integer> openRevision() {
        return delegate.openRevision();
    }

    @Override
    public boolean dirty() {
        return delegate.dirty();
    }
}
