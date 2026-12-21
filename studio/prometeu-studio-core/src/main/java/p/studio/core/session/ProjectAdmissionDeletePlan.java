package p.studio.core.session;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.TextDocument;

/** A delete preview for a source with prepared admissions but no editor binding. */
record ProjectAdmissionDeletePlan(
        ProjectDocumentAdapter owner,
        TextDocument document,
        ProjectSourceFileReader.DeletionSource original,
        AtomicBoolean claimed)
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
