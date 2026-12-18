package p.studio.api.operation;

import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

public interface OperationHandle<R> {
    OperationId id();

    OperationSnapshot snapshot();

    CompletionStage<R> completion();

    /**
     * Completes only when the worker has stopped, even if cancellation was acknowledged earlier.
     */
    default CompletionStage<Void> termination() {
        return completion().handle((result, failure) -> null);
    }

    boolean cancel();

    OperationSubscription subscribe(Consumer<OperationSnapshot> subscriber);
}
