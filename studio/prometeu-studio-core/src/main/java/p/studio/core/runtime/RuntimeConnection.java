package p.studio.core.runtime;

import java.util.concurrent.CompletableFuture;

public interface RuntimeConnection extends AutoCloseable {
    default CompletableFuture<p.studio.api.execution.CameraObservation> cameraObservation() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Camera observation unavailable"));
    }

    enum DebugStopReason {
        BREAKPOINT,
        FRAME_COMPLETE,
        SOURCE_COMPLETE,
        STEP_FAILED
    }

    record DebugStop(long epoch, long pc, DebugStopReason reason) {
        public DebugStop(long epoch, long pc) {
            this(epoch, pc, DebugStopReason.BREAKPOINT);
        }
    }

    sealed interface DebugReply
            permits Mappings, Breakpoints, Breakpoint, Frames, Values, Written, Accepted {}

    record Span(long file, long start, long end) {}

    record Mapping(long pc, Span span) {}

    record Mappings(long start, long limit, java.util.List<Mapping> values) implements DebugReply {
        public Mappings {
            values = java.util.List.copyOf(values);
        }
    }

    record Breakpoints(long start, long limit, long total, java.util.List<Long> values)
            implements DebugReply {
        public Breakpoints {
            values = java.util.List.copyOf(values);
        }
    }

    record Breakpoint(long pc, boolean enabled) implements DebugReply {}

    record Frame(
            long index,
            long function,
            String name,
            boolean nameTruncated,
            long pc,
            long slots,
            Span span) {}

    record Frames(long start, long total, long limit, java.util.List<Frame> values)
            implements DebugReply {
        public Frames {
            values = java.util.List.copyOf(values);
        }
    }

    record Value(String type, String value, boolean truncated) {}

    record Values(long start, long requested, long limit, Long frame, java.util.List<Value> values)
            implements DebugReply {
        public Values {
            values = java.util.List.copyOf(values);
        }
    }

    record Written(boolean local, long frame, long slot) implements DebugReply {}

    record Accepted() implements DebugReply {}

    default boolean supportsDebugWire() {
        return false;
    }

    default boolean supportsDebugWrite() {
        return false;
    }

    default void onDebugStop(java.util.function.Consumer<DebugStop> listener) {}

    default CompletableFuture<DebugReply> debugMappings(long start, int count) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugBreakpoints(long start, int count) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugBreakpoint(long pc, boolean enabled) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugFrames(long start, int count) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugGlobals(long start, int count) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugLocals(long frame, long start, int count) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugWrite(
            boolean local, long frame, long slot, String type, String value) {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugStepFrame() {
        return unavailableDebug();
    }

    default CompletableFuture<DebugReply> debugStepSource(
            p.studio.api.execution.DebugInspection.Step step) {
        return unavailableDebug();
    }

    private static CompletableFuture<DebugReply> unavailableDebug() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Debug unavailable"));
    }

    /**
     * Completes after confirmed exit of the owned process and cleanup of its workers. It may remain
     * pending while process exit or worker cleanup is unconfirmed. Stop and failure handling have
     * separate deadlines.
     */
    CompletableFuture<Integer> completion();

    default String verifiedProgramSha256() {
        return "";
    }

    default CompletableFuture<Void> startExecution() {
        return CompletableFuture.completedFuture(null);
    }

    default CompletableFuture<Void> pause() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Pause unavailable"));
    }

    default CompletableFuture<Void> resume() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Resume unavailable"));
    }

    default CompletableFuture<Void> stopAsync() {
        try {
            close();
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    default p.studio.api.execution.ExecutionFrame acquireLatestFrame() {
        return null;
    }

    default p.studio.api.execution.GameplayTimingSummary gameplayTimingSummary() {
        return null;
    }

    default void input(p.studio.api.execution.ExecutionInput input) {}

    @Override
    void close();
}
