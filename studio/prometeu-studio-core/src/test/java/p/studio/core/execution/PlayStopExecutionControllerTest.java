package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.ControlDeniedException;
import p.studio.api.automation.ControlResult;
import p.studio.api.execution.ExecutionState;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.operation.OperationHandle;
import p.studio.api.operation.OperationId;
import p.studio.api.operation.OperationSnapshot;
import p.studio.api.operation.OperationState;
import p.studio.api.operation.OperationSubscription;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.api.shipper.Shipper;
import p.studio.api.shipper.ShipperPreparationStatus;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeGateway;
import p.studio.core.session.DefaultAutomationSession;

final class PlayStopExecutionControllerTest {
    private static final OperationExecutor OPERATIONS = new ImmediateOperationExecutor();

    @Test
    void debugAndAutomationAreMutuallyExclusiveAndLateExitCannotUnlockNewDebug() {
        var authority = new DefaultAutomationSession(project().rootPath(), OPERATIONS);
        var access = new ProjectAccessRegistry();
        access.register(project().rootPath(), authority::enterManual);
        var session = new DefaultExecutionSession();
        var exits = new ArrayList<CompletableFuture<Integer>>();
        RuntimeGateway runtime =
                (project, setup, logs) -> {
                    var exit = new CompletableFuture<Integer>();
                    exits.add(exit);
                    return new RuntimeConnection() {
                        public CompletableFuture<Integer> completion() {
                            return exit;
                        }

                        public void close() {} // Exit notification can arrive after close returned.
                    };
                };
        var controller =
                new PlayStopExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        session,
                        successfulShipper(),
                        runtime,
                        OPERATIONS,
                        access);
        controller.play();
        assertEquals(
                ControlResult.Status.BUSY,
                authority.grant(false).toCompletableFuture().join().status());
        controller.stop();
        controller.play();
        exits.getFirst().complete(0);
        assertEquals(ExecutionState.RUNNING, session.snapshot().state());
        assertEquals(1, authority.snapshot().manualOperations());
        controller.stop();
        assertEquals(
                ControlResult.Status.GRANTED,
                authority.grant(false).toCompletableFuture().join().status());
        Assertions.assertThrows(ControlDeniedException.class, controller::play);
        authority.acquire();
        Assertions.assertThrows(ControlDeniedException.class, controller::play);
        authority.reclaim().toCompletableFuture().join();
        controller.play();
        authority.closeAsync().toCompletableFuture().join();
        assertEquals(ExecutionState.STOPPED, session.snapshot().state());
    }

    @Test
    void successfulPreparationStartsRuntimeAndProjectsExit() {
        final var session = new DefaultExecutionSession();
        final var completion = new CompletableFuture<Integer>();
        final RuntimeGateway runtime =
                (project, setup, logs) -> {
                    logs.accept(RuntimeLogEntry.info("connected"));
                    return connection(completion);
                };
        final var controller =
                new PlayStopExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        session,
                        successfulShipper(),
                        runtime,
                        OPERATIONS);

        controller.play();
        assertEquals(ExecutionState.RUNNING, session.snapshot().state());
        completion.complete(0);
        assertEquals(ExecutionState.STOPPED, session.snapshot().state());
    }

    @Test
    void preparationFailureDoesNotStartRuntime() {
        final var session = new DefaultExecutionSession();
        final RuntimeGateway runtime =
                (project, setup, logs) -> {
                    throw new AssertionError("must not start");
                };
        final Shipper shipper =
                (project, logs) ->
                        OPERATIONS.submit(
                                "prepare",
                                () ->
                                        new ShipperPrepareResult(
                                                ShipperPreparationStatus.FAILED,
                                                List.of(),
                                                null,
                                                List.of(),
                                                List.of()));
        final var controller =
                new PlayStopExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        session,
                        shipper,
                        runtime,
                        OPERATIONS);

        controller.play();
        assertEquals(ExecutionState.PREPARE_FAILED, session.snapshot().state());
    }

    @Test
    void stopCancelsPreparationAndExecutionOperations() throws Exception {
        final var session = new DefaultExecutionSession();
        final var preparationStarted = new CountDownLatch(1);
        final var releasePreparation = new CountDownLatch(1);
        final RuntimeGateway runtime =
                (project, setup, logs) -> {
                    throw new AssertionError("runtime must not start after cancellation");
                };
        try (var operations = new AsyncOperationExecutor()) {
            final Shipper shipper =
                    (project, logs) ->
                            operations.submit(
                                    "prepare",
                                    () -> {
                                        preparationStarted.countDown();
                                        releasePreparation.await();
                                        return new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                Path.of("manifest.json"),
                                                List.of(),
                                                List.of());
                                    });
            final var controller =
                    new PlayStopExecutionController(
                            project(),
                            ProjectLocalStudioSetup.defaults(),
                            session,
                            shipper,
                            runtime,
                            operations);

            final OperationHandle<?> execution = controller.play();
            assertTrue(preparationStarted.await(2, TimeUnit.SECONDS));
            controller.stop();

            assertEquals(ExecutionState.STOPPED, session.snapshot().state());
            assertEquals(OperationState.CANCELLED, execution.snapshot().state());
            releasePreparation.countDown();
        }
    }

    private static Shipper successfulShipper() {
        return (project, logs) ->
                OPERATIONS.submit(
                        "prepare",
                        () ->
                                new ShipperPrepareResult(
                                        ShipperPreparationStatus.SUCCESS,
                                        List.of(),
                                        Path.of("manifest.json"),
                                        List.of(),
                                        List.of()));
    }

    private static RuntimeConnection connection(CompletableFuture<Integer> completion) {
        return new RuntimeConnection() {
            @Override
            public CompletableFuture<Integer> completion() {
                return completion;
            }

            @Override
            public void close() {
                completion.complete(-1);
            }
        };
    }

    private static ProjectReference project() {
        return new ProjectReference("Example", "1", "pbs", 1, ProjectTarget.Game, Path.of("."));
    }

    private static final class ImmediateOperationExecutor implements OperationExecutor {
        @Override
        public <R> OperationHandle<R> submit(String summary, Callable<R> operation) {
            try {
                return new CompletedOperationHandle<>(summary, operation.call());
            } catch (Exception failure) {
                throw new RuntimeException(failure);
            }
        }
    }

    private static final class CompletedOperationHandle<R> implements OperationHandle<R> {
        private final OperationSnapshot snapshot;
        private final CompletableFuture<R> completion;

        private CompletedOperationHandle(String summary, R result) {
            final OperationId id = new OperationId(UUID.randomUUID().toString());
            snapshot = new OperationSnapshot(id, OperationState.SUCCEEDED, Instant.now(), summary);
            completion = CompletableFuture.completedFuture(result);
        }

        @Override
        public OperationId id() {
            return snapshot.id();
        }

        @Override
        public OperationSnapshot snapshot() {
            return snapshot;
        }

        @Override
        public CompletionStage<R> completion() {
            return completion;
        }

        @Override
        public boolean cancel() {
            return false;
        }

        @Override
        public OperationSubscription subscribe(Consumer<OperationSnapshot> subscriber) {
            subscriber.accept(snapshot);
            return () -> {};
        }
    }

    private static final class AsyncOperationExecutor implements OperationExecutor, AutoCloseable {
        private final ExecutorService executor = Executors.newFixedThreadPool(4);

        @Override
        public <R> OperationHandle<R> submit(String summary, Callable<R> operation) {
            final AsyncOperationHandle<R> handle = new AsyncOperationHandle<>(summary);
            handle.start(executor, operation);
            return handle;
        }

        @Override
        public void close() {
            executor.shutdownNow();
        }
    }

    private static final class AsyncOperationHandle<R> implements OperationHandle<R> {
        private final OperationId id = new OperationId(UUID.randomUUID().toString());
        private final CompletableFuture<R> completion = new CompletableFuture<>();
        private final AtomicReference<OperationSnapshot> snapshot;
        private volatile Future<?> task;

        private AsyncOperationHandle(String summary) {
            snapshot =
                    new AtomicReference<>(
                            new OperationSnapshot(
                                    id, OperationState.PENDING, Instant.now(), summary));
        }

        private void start(ExecutorService executor, Callable<R> operation) {
            snapshot.set(
                    new OperationSnapshot(
                            id, OperationState.RUNNING, Instant.now(), snapshot.get().summary()));
            task =
                    executor.submit(() -> {
                        try {
                            final R result = operation.call();
                            if (!completion.isCancelled()) {
                                snapshot.set(
                                        new OperationSnapshot(
                                                id,
                                                OperationState.SUCCEEDED,
                                                Instant.now(),
                                                snapshot.get().summary()));
                                completion.complete(result);
                            }
                        } catch (Throwable failure) {
                            if (!completion.isCancelled()) {
                                snapshot.set(
                                        new OperationSnapshot(
                                                id,
                                                OperationState.FAILED,
                                                Instant.now(),
                                                snapshot.get().summary()));
                                completion.completeExceptionally(failure);
                            }
                        }
                    });
        }

        @Override
        public OperationId id() {
            return id;
        }

        @Override
        public OperationSnapshot snapshot() {
            return snapshot.get();
        }

        @Override
        public CompletionStage<R> completion() {
            return completion;
        }

        @Override
        public boolean cancel() {
            if (!completion.cancel(false)) {
                return false;
            }
            snapshot.set(
                    new OperationSnapshot(
                            id, OperationState.CANCELLED, Instant.now(), snapshot.get().summary()));
            final Future<?> submitted = task;
            if (submitted != null) {
                submitted.cancel(true);
            }
            return true;
        }

        @Override
        public OperationSubscription subscribe(Consumer<OperationSnapshot> subscriber) {
            subscriber.accept(snapshot.get());
            return () -> {};
        }
    }
}
