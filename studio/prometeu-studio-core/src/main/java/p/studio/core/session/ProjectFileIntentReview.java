package p.studio.core.session;

import java.util.Optional;
import java.util.UUID;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

record ProjectFileIntentReview(
        ProjectFileCreation owner,
        UUID id,
        String operation,
        String path,
        byte[] intent,
        ProjectSourceFileReader.LocalSource observed,
        ProjectSourceFileReader.VacantDestination vacant,
        String destination,
        ProjectSourceFileReader.LocalSource destinationObserved,
        ProjectSourceFileReader.VacantDestination destinationVacant)
        implements ProjectDocuments.FileIntentReview {
    ProjectFileIntentReview {
        intent = intent.clone();
    }

    @Override
    public byte[] intent() {
        return intent.clone();
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> current() {
        return Optional.ofNullable(observed).map(ProjectSourceFileReader.LocalSource::snapshot);
    }

    @Override
    public Optional<String> destinationPath() {
        return Optional.ofNullable(destination);
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> destinationCurrent() {
        return Optional.ofNullable(destinationObserved)
                .map(ProjectSourceFileReader.LocalSource::snapshot);
    }
}
