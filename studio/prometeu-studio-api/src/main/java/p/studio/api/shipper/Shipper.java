package p.studio.api.shipper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;
import p.studio.api.operation.OperationHandle;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;

public interface Shipper {
    record Draft(String developer, String description) {}

    default Draft loadDraft(ProjectReference project) throws IOException {
        return new Draft("", "");
    }

    default void saveDraft(ProjectReference project, Draft draft) throws IOException {
        throw new UnsupportedOperationException("Preparation is unavailable");
    }

    record CollectionDetails(String developer, String description) {}

    record CoverStatus(boolean custom, Path projectPath) {}

    final class InvalidCoverException extends java.io.IOException {
        public InvalidCoverException() {
            super("Cover must be an opaque PNG image of 192 × 256 pixels");
        }
    }

    default CoverStatus coverStatus(ProjectReference project) throws IOException {
        throw new UnsupportedOperationException("Cover is unavailable");
    }

    default Path createCover(ProjectReference project) throws IOException {
        throw new UnsupportedOperationException("Cover is unavailable");
    }

    default void validateCover(ProjectReference project) throws IOException {
        throw new UnsupportedOperationException("Cover is unavailable");
    }

    default OperationHandle<Path> publish(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            int machineRevision,
            CollectionDetails details) {
        throw new UnsupportedOperationException("Publication is unavailable");
    }

    OperationHandle<ShipperPrepareResult> prepare(
            ProjectReference project, Consumer<ShipperLogEntry> logSink);

    default OperationHandle<ShipperPrepareResult> preparePlay(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<ShipperLogEntry> sink) {
        return prepare(project, setup, sink);
    }

    /**
     * Freeze the selected execution configuration for interactive build admission without
     * persisting inherited defaults.
     */
    default OperationHandle<ShipperPrepareResult> prepare(
            ProjectReference project,
            ProjectLocalStudioSetup effectiveSetup,
            Consumer<ShipperLogEntry> logSink) {
        return prepare(project, logSink);
    }
}
