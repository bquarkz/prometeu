package p.studio.api.automation;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import p.studio.api.operation.OperationSnapshot;

/** Shared human/task tests. Null task is a local human entry point, never an MCP default. */
public interface GuestTestTools {
    enum Media {
        memory_fresh,
        disposable_create,
        disposable_reopen
    }

    record Request(
            String targetId,
            long maxFrames,
            int blockFrames,
            long timeoutMs,
            Media media,
            String reopenRunId,
            boolean discardUnsaved) {
        public Request {
            targetId = new GuestTests.Selection(targetId).targetId();
            if (GuestTests.PRODUCTION.equals(targetId))
                throw new IllegalArgumentException("Select a declared test target");
            Objects.requireNonNull(media);
            if (maxFrames < 1
                    || maxFrames > 1_000_000
                    || blockFrames < 1
                    || blockFrames > 60
                    || timeoutMs < 1
                    || timeoutMs > 3_600_000)
                throw new IllegalArgumentException("Invalid bounded test request");
            if ((media == Media.disposable_reopen) != (reopenRunId != null))
                throw new IllegalArgumentException(
                        "Reopen explicitly identifies an earlier run image");
            if (reopenRunId != null) UUID.fromString(reopenRunId);
        }
    }

    record View(
            OperationSnapshot operation,
            String clientRequestId,
            String runId,
            boolean workerTerminated,
            TrackedOperation.Progress progress,
            GuestTests.RunResult result,
            RuntimeObservation currentObservation,
            boolean runtimeRetained) {}

    record TranscriptPage(
            String runId,
            int offset,
            int nextOffset,
            int total,
            List<GuestTests.TranscriptEvent> events) {
        public TranscriptPage {
            events = List.copyOf(events);
        }
    }

    GuestTests.Catalog targets(Path root, String taskId);

    View start(Path root, String taskId, String clientRequestId, Request request);

    View get(Path root, String taskId, OperationLookup lookup);

    List<View> list(Path root, String taskId);

    boolean cancel(Path root, String taskId, String operationId);

    TranscriptPage transcript(
            Path root, String taskId, OperationLookup lookup, int offset, int limit);

    /** Explicit recovery for a retained native dirty/pending-data shutdown refusal. */
    void shutdown(Path root, String taskId, String operationId, boolean discardUnsaved);
}
