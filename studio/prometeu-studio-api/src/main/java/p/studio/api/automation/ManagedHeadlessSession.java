package p.studio.api.automation;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Lifecycle port implemented by the process adapter, never by JavaFX. */
public interface ManagedHeadlessSession {
    String sessionId();

    /** Passive snapshot; never performs native IO or executes the guest. */
    default RuntimeObservation observation() {
        return RuntimeObservation.unknown(sessionId(), null);
    }

    void cancel();

    CompletionStage<Void> shutdown();

    /** Human consent to discard remaining RAM; never inferred from Stop/reclaim. */
    default CompletionStage<Void> shutdown(boolean discardUnsaved) {
        if (discardUnsaved)
            return CompletableFuture.failedFuture(
                    new UnsupportedOperationException("Runtime discard is unavailable"));
        return shutdown();
    }
}
