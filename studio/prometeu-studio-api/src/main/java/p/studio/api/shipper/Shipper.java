package p.studio.api.shipper;

import p.studio.api.project.ProjectReference;
import p.studio.api.operation.OperationHandle;

import java.util.function.Consumer;

public interface Shipper {
    record Draft(String developer, String description) {}
    default Draft loadDraft(ProjectReference project) throws java.io.IOException { return new Draft("", ""); }
    default void saveDraft(ProjectReference project, Draft draft) throws java.io.IOException { throw new UnsupportedOperationException("Preparation is unavailable"); }
    record CollectionDetails(String developer, String description) {}
    record CoverStatus(boolean custom, java.nio.file.Path projectPath) {}
    final class InvalidCoverException extends java.io.IOException {
        public InvalidCoverException() { super("Cover must be an opaque PNG image of 192 × 256 pixels"); }
    }
    default CoverStatus coverStatus(ProjectReference project) throws java.io.IOException { throw new UnsupportedOperationException("Cover is unavailable"); }
    default java.nio.file.Path createCover(ProjectReference project) throws java.io.IOException { throw new UnsupportedOperationException("Cover is unavailable"); }
    default void validateCover(ProjectReference project) throws java.io.IOException { throw new UnsupportedOperationException("Cover is unavailable"); }

    default OperationHandle<java.nio.file.Path> publish(ProjectReference project, p.studio.api.project.ProjectLocalStudioSetup setup,
            int machineRevision, CollectionDetails details) {
        throw new UnsupportedOperationException("Publication is unavailable");
    }
    OperationHandle<ShipperPrepareResult> prepare(ProjectReference project, Consumer<ShipperLogEntry> logSink);

    default OperationHandle<ShipperPrepareResult> preparePlay(ProjectReference project,
            p.studio.api.project.ProjectLocalStudioSetup setup, Consumer<ShipperLogEntry> sink) {
        return prepare(project, setup, sink);
    }

    /** Freeze the selected execution configuration for interactive build admission without persisting inherited defaults. */
    default OperationHandle<ShipperPrepareResult> prepare(ProjectReference project,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup, Consumer<ShipperLogEntry> logSink) {
        return prepare(project,logSink);
    }
}
