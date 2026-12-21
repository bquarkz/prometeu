package p.studio.core.session;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

record ProjectOpenMovePlan(
        ProjectFileMove owner,
        ProjectSourceFileReader.DeletionSource original,
        ProjectSourceFileReader.VacantDestination destination,
        ProjectDocumentBinding binding,
        int revision,
        boolean dirty,
        AtomicBoolean claimed)
        implements ProjectDocuments.MovePreview {
    @Override
    public String path() {
        return original.source().snapshot().path();
    }

    @Override
    public String sourceId() {
        return original.source().snapshot().id();
    }

    @Override
    public String destinationPath() {
        return destination.path();
    }

    @Override
    public Optional<Integer> openRevision() {
        return Optional.of(revision);
    }
}
