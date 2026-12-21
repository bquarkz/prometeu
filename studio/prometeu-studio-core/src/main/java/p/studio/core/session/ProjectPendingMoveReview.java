package p.studio.core.session;

import java.util.Optional;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;

record ProjectPendingMoveReview(ProjectPendingMove move)
        implements ProjectDocuments.FileIntentReview {
    @Override
    public String operation() {
        return "adopt-move";
    }

    @Override
    public String path() {
        return move.before().path();
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> current() {
        return Optional.empty();
    }

    @Override
    public Optional<String> destinationPath() {
        return Optional.of(move.destination().path().toString());
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> destinationCurrent() {
        return Optional.of(move.moved().snapshot());
    }
}
