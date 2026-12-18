package p.studio.api.automation;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** Specialized automation services shared by adapters; never grants human permission. */
public interface TaskTools {
    ControlResult acquire(Path root);

    CompletionStage<ControlResult> release(Path root, String taskId);

    TrackedOperation build(Path root, String taskId, String clientRequestId);

    default TrackedOperation build(
            Path root, String taskId, String clientRequestId, String targetId) {
        if (targetId != null && !GuestTests.PRODUCTION.equals(targetId))
            throw new UnsupportedOperationException("Test target builds are unavailable");
        return build(root, taskId, clientRequestId);
    }

    TrackedOperation advance(Path root, String taskId, String clientRequestId, long frames);

    TrackedOperation operation(Path root, String taskId, OperationLookup lookup);

    boolean cancel(Path root, String taskId, String operationId);

    HeadlessReply headless(
            Path root,
            String taskId,
            HeadlessAction action,
            String buildId,
            Map<String, Object> input);

    enum HeadlessAction {
        BOOT,
        RESET,
        SET_INPUT,
        CLEAR_INPUT,
        CAPTURE,
        STATE,
        FAULT,
        SHUTDOWN,
        MEMCARD_STATE,
        MEMCARD_MOUNT,
        MEMCARD_UNMOUNT,
        MEMCARD_RECONCILE,
        MEMCARD_CONTINUE_IN_MEMORY
    }

    record HeadlessReply(Map<String, Object> values, CanonicalCapture capture) {
        public HeadlessReply {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
    }
}
