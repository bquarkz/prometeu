package p.studio.api.automation;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Supplier;
import p.studio.api.operation.OperationHandle;
import p.studio.api.operation.OperationSubscription;

public interface AutomationSession {
    AutomationSnapshot snapshot();

    default boolean runtimeAttached() {
        return false;
    }

    OperationSubscription subscribe(Consumer<AutomationSnapshot> listener);

    OperationSubscription registerDocuments(DocumentHandoff documents);

    CompletionStage<ControlResult> grant(boolean saveUnsavedDocuments);

    ControlResult acquire();

    CompletionStage<ControlResult> release(TaskIdentity task);

    CompletionStage<ControlResult> reclaim();

    default CompletionStage<ControlResult> reclaimDiscardingUnsavedGameData() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Runtime discard is unavailable"));
    }

    /** Project-owned infrastructure that must stop before close can succeed. */
    default OperationSubscription registerProjectShutdown(
            Supplier<CompletionStage<Void>> shutdown) {
        return () -> {};
    }

    CompletionStage<ControlResult> closeAsync();

    /** Ensures project MCP publication, without acquiring editing authority. May perform IO. */
    default ControlResult prepareIntegratedServices() {
        return ControlResult.of(ControlResult.Status.GRANTED, "");
    }

    /** Studio-owned activity; independent of external human grant actions. */
    default CompletionStage<ControlResult> beginIntegratedActivity() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Integrated activity is unavailable"));
    }

    /** Interrupts managed work while retaining the activity reservation until ACP stops. */
    default void requestIntegratedCancellation() {}

    /** Interrupts the admitted turn only. */
    default void requestIntegratedCancellation(TaskIdentity activity) {
        requestIntegratedCancellation();
    }

    default CompletionStage<ControlResult> finishIntegratedActivity(boolean cancel) {
        return reclaim();
    }

    /** Returns authority for the admitted turn only, including retries of its cleanup. */
    default CompletionStage<ControlResult> finishIntegratedActivity(
            TaskIdentity activity, boolean cancel) {
        return finishIntegratedActivity(cancel);
    }

    /** Internal specialized service work, not a generic MCP shell/tool endpoint. */
    OperationHandle<AutomationOutcome> submit(
            TaskIdentity task, String summary, Callable<AutomationOutcome> work);

    /** Null identity is reserved for a local manual service holding an active manual lease. */
    void attachRuntime(TaskIdentity task, ManagedHeadlessSession runtime);

    /** Called only after shutdown has completed, before artifacts can be rebuilt. */
    void detachRuntime(TaskIdentity task, ManagedHeadlessSession runtime);

    void markCaptureStale();

    /** Publish passive runtime facts; late observations after task revocation are ignored. */
    default void runtimeObserved(TaskIdentity task) {}

    /** Cleanup runs after workers stop and before returning manual control. */
    void onTaskEnd(TaskIdentity task, Runnable cleanup);
}
