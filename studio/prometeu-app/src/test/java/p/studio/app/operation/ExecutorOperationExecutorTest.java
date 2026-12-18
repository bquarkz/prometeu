package p.studio.app.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import p.studio.api.operation.OperationState;

final class ExecutorOperationExecutorTest {
    @Test
    void cancellationDoesNotPretendAnUncooperativeWorkerHasStopped() throws Exception {
        final var executor = Executors.newSingleThreadExecutor();
        final var started = new CountDownLatch(1);
        final var finish = new CountDownLatch(1);
        try {
            var handle =
                    new ExecutorOperationExecutor(executor)
                            .submit(
                                    "stubborn worker",
                                    () -> {
                                        started.countDown();
                                        boolean done = false;
                                        while (!done)
                                            try {
                                                finish.await();
                                                done = true;
                                            } catch (InterruptedException ignored) {
                                            }
                                        return 42;
                                    });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            handle.cancel();
            assertTrue(handle.completion().toCompletableFuture().isCancelled());
            Assertions.assertFalse(handle.termination().toCompletableFuture().isDone());
            finish.countDown();
            handle.termination().toCompletableFuture().get(2, TimeUnit.SECONDS);
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void cancellingQueuedWorkCompletesTerminationWithoutRunningItsBody() throws Exception {
        final var executor = Executors.newSingleThreadExecutor();
        final var finish = new CountDownLatch(1);
        try {
            executor.submit(() -> {
                try {
                    finish.await();
                } catch (InterruptedException ignored) {
                }
            });
            var handle =
                    new ExecutorOperationExecutor(executor)
                            .submit(
                                    "queued",
                                    () -> {
                                        throw new AssertionError("must not execute");
                                    });
            handle.cancel();
            handle.termination().toCompletableFuture().get(2, TimeUnit.SECONDS);
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void completesWithTypedResultAndTerminalSnapshot() throws Exception {
        final var executor = Executors.newSingleThreadExecutor();
        try {
            final var handle =
                    new ExecutorOperationExecutor(executor).submit("test operation", () -> 42);

            assertEquals(42, handle.completion().toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertEquals(OperationState.SUCCEEDED, handle.snapshot().state());
            assertEquals("test operation", handle.snapshot().summary());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void cancellationInterruptsWorkAndCancelsCompletion() throws Exception {
        final var executor = Executors.newSingleThreadExecutor();
        final var started = new CountDownLatch(1);
        try {
            final var handle =
                    new ExecutorOperationExecutor(executor)
                            .submit(
                                    "cancel operation",
                                    () -> {
                                        started.countDown();
                                        new CountDownLatch(1).await();
                                        return 42;
                                    });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            assertTrue(handle.cancel());
            assertEquals(OperationState.CANCELLED, handle.snapshot().state());
            assertThrows(
                    CancellationException.class,
                    () -> handle.completion().toCompletableFuture().join());
        } finally {
            executor.shutdownNow();
        }
    }
}
