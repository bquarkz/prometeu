package p.studio.api.execution;

import p.studio.api.operation.OperationHandle;

public interface ExecutionController extends AutoCloseable {
    OperationHandle<ExecutionSnapshot> play();

    void stop();

    default OperationHandle<ExecutionSnapshot> pause() {
        throw new UnsupportedOperationException("Pause unavailable");
    }

    default OperationHandle<ExecutionSnapshot> resume() {
        throw new UnsupportedOperationException("Resume unavailable");
    }

    default OperationHandle<ExecutionSnapshot> stepFrame() {
        throw new UnsupportedOperationException("Frame step unavailable");
    }

    default OperationHandle<ExecutionSnapshot> stepSource(DebugInspection.Step step) {
        throw new UnsupportedOperationException("Source step unavailable");
    }

    default java.util.concurrent.CompletionStage<Void> stopAsync() {
        stop();
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    default ExecutionFrame acquireLatestFrame() {
        return null;
    }

    default GameplayTimingSummary gameplayTimingSummary() {
        return null;
    }

    default java.util.concurrent.CompletionStage<CameraObservation> cameraObservation() {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Camera observation unavailable"));
    }

    default void input(ExecutionInput input) {}

    default void selectDebugFrame(long frame) {
        throw new UnsupportedOperationException("Debug unavailable");
    }

    /** Opaque identity changes on pause, resume and every frame selection. */
    default Object debugObservationIdentity() {
        return null;
    }

    default java.util.concurrent.CompletionStage<Void> updateDebugBreakpoints(
            java.util.List<p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint> points) {
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    default java.util.concurrent.CompletionStage<DebugInspection.Frames> debugFrames(
            int start, int count) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Debug unavailable"));
    }

    default java.util.concurrent.CompletionStage<DebugInspection.Memory> debugMemory(
            boolean globals, int start, int count) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Debug unavailable"));
    }

    default boolean supportsDebugWrite() {
        return false;
    }

    default java.util.concurrent.CompletionStage<Void> writeDebugMemory(
            boolean globals, int slot, String type, String value) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Debug write unavailable"));
    }

    /** True until preparation, process and cleanup have actually relinquished ownership. */
    default boolean ownsExecution() {
        return false;
    }

    default void shutdown() {
        close();
    }

    @Override
    void close();
}
