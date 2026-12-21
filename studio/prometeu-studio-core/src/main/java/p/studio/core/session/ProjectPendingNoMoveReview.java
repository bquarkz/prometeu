package p.studio.core.session;

import java.util.Optional;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;

record ProjectPendingNoMoveReview(ProjectPendingNoMove pending)
        implements ProjectDocuments.FileIntentReview {
    @Override
    public String operation() {
        return "resolve-no-move";
    }

    @Override
    public String path() {
        return pending.review().path();
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> current() {
        return pending.review().current();
    }

    @Override
    public Optional<String> destinationPath() {
        return pending.review().destinationPath();
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> destinationCurrent() {
        return pending.review().destinationCurrent();
    }
}
