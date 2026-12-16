package p.studio.core.runtime;

import java.util.concurrent.CompletableFuture;

public interface RuntimeConnection extends AutoCloseable {
    enum DebugStopReason { BREAKPOINT, FRAME_COMPLETE, SOURCE_COMPLETE, STEP_FAILED }
    record DebugStop(long epoch, long pc, DebugStopReason reason) {
        public DebugStop(long epoch,long pc){this(epoch,pc,DebugStopReason.BREAKPOINT);}
    }
    default boolean supportsDebugWire() { return false; }
    default boolean supportsDebugWrite() { return false; }
    default void onDebugStop(java.util.function.Consumer<DebugStop> listener) { }
    default CompletableFuture<byte[]> debugMappings(long start, int count) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugBreakpoints(long start, int count) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugBreakpoint(long pc, boolean enabled) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugFrames(long start, int count) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugGlobals(long start, int count) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugLocals(long frame, long start, int count) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugWrite(boolean local, long frame, long slot, String type, String value) { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugStepFrame() { return unavailableDebug(); }
    default CompletableFuture<byte[]> debugStepSource(p.studio.api.execution.DebugInspection.Step step) { return unavailableDebug(); }
    private static CompletableFuture<byte[]> unavailableDebug() {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Debug unavailable"));
    }
    /**
     * Completes after confirmed exit of the owned process and cleanup of its workers.
     * It may remain pending while process exit or worker cleanup is unconfirmed. Stop and failure handling have separate deadlines.
     */
    CompletableFuture<Integer> completion();
    default String verifiedProgramSha256() { return ""; }

    default CompletableFuture<Void> startExecution() { return CompletableFuture.completedFuture(null); }
    default CompletableFuture<Void> pause() { return CompletableFuture.failedFuture(new UnsupportedOperationException("Pause unavailable")); }
    default CompletableFuture<Void> resume() { return CompletableFuture.failedFuture(new UnsupportedOperationException("Resume unavailable")); }
    default CompletableFuture<Void> stopAsync() {
        try {close();return CompletableFuture.completedFuture(null);}
        catch (RuntimeException failure) {return CompletableFuture.failedFuture(failure);}
    }
    default p.studio.api.execution.ExecutionFrame acquireLatestFrame() {return null;}
    default p.studio.api.execution.GameplayTimingSummary gameplayTimingSummary() {return null;}
    default void input(p.studio.api.execution.ExecutionInput input) { }

    @Override
    void close();
}
