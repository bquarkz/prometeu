package p.studio.core.session;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ResourceEditDescription;

/** An unresolved resource transaction; paths are descriptions, not observed snapshots. */
record ProjectResourceIntentReview(
        UUID id,
        String operation,
        ResourceEditDescription description,
        ProjectResourceObservation observation,
        long journalRevision,
        byte[] layout)
        implements ProjectDocuments.FileIntentReview {
    ProjectResourceIntentReview {
        layout = layout.clone();
    }

    @Override
    public byte[] layout() {
        return layout.clone();
    }

    @Override
    public String path() {
        return description.context().resourcePaths().getFirst();
    }

    @Override
    public Optional<ProjectSourceReader.Snapshot> current() {
        return Optional.empty();
    }

    @Override
    public Optional<UUID> transactionId() {
        return Optional.of(id);
    }

    @Override
    public List<String> resourcePaths() {
        return description.context().resourcePaths();
    }

    @Override
    public List<String> sourcePaths() {
        return description.sourcePaths();
    }

    @Override
    public List<String> resourceObservedEntries() {
        return observation.entries().entrySet().stream()
                .sorted(java.util.Map.Entry.comparingByKey())
                .map(item ->
                        item.getKey()
                                + " — "
                                + item.getValue().kind()
                                + " ("
                                + item.getValue().size()
                                + ")")
                .toList();
    }

    @Override
    public Optional<String> resourceLabel() {
        return Optional.of(description.context().label());
    }
}
