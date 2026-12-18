package p.studio.core.support;

import java.time.Instant;
import java.util.concurrent.*;
import java.util.function.Consumer;
import p.studio.api.operation.*;

/** Cancellation acknowledgement and worker termination are deliberately independent. */
public final class ControlledOperations implements OperationExecutor {
    public Handle<?> last;

    @Override
    public <R> OperationHandle<R> submit(String summary, Callable<R> work) {
        Handle<R> handle = new Handle<>(summary, work);
        last = handle;
        return handle;
    }

    public static final class Handle<R> implements OperationHandle<R> {
        public final CompletableFuture<R> completed = new CompletableFuture<>();
        public final CompletableFuture<Void> stopped = new CompletableFuture<>();
        public boolean cancelled;
        private final Callable<R> work;
        private final String summary;
        private final OperationId id = new OperationId(java.util.UUID.randomUUID().toString());

        Handle(String summary, Callable<R> work) {
            this.summary = summary;
            this.work = work;
        }

        public void finish() {
            try {
                completed.complete(work.call());
            } catch (Exception failure) {
                completed.completeExceptionally(failure);
            }
            stopped.complete(null);
        }

        @Override
        public OperationId id() {
            return id;
        }

        @Override
        public OperationSnapshot snapshot() {
            return new OperationSnapshot(
                    id,
                    cancelled
                            ? OperationState.CANCELLED
                            : completed.isDone()
                                    ? OperationState.SUCCEEDED
                                    : OperationState.RUNNING,
                    Instant.now(),
                    summary);
        }

        @Override
        public CompletionStage<R> completion() {
            return completed;
        }

        @Override
        public CompletionStage<Void> termination() {
            return stopped;
        }

        @Override
        public boolean cancel() {
            cancelled = true;
            return true;
        }

        @Override
        public OperationSubscription subscribe(Consumer<OperationSnapshot> observer) {
            observer.accept(snapshot());
            return () -> {};
        }
    }
}
