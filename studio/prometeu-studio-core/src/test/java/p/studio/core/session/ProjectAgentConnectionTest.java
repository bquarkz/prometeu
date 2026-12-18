package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.core.support.ControlledOperations;

class ProjectAgentConnectionTest {
    @TempDir Path root;
    final ControlledOperations operations = new ControlledOperations();

    static class Peer implements AgentConnection {
        final CompletableFuture<String> done = new CompletableFuture<>();
        int prompts;
        boolean holdCancel;
        State state = State.READY;
        CompletableFuture<Void> quiescence = CompletableFuture.completedFuture(null),
                closing = CompletableFuture.completedFuture(null);

        public boolean available() {
            return true;
        }

        public Status status() {
            return new Status(state, "");
        }

        public AutoCloseable observe(Consumer<Status> l) {
            l.accept(status());
            return () -> {};
        }

        public void events(Consumer<Event> l) {}

        public void permissions(Function<Permission, CompletionStage<String>> h) {}

        public CompletionStage<Void> connect(AcpSettings s) {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> login() {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<String> newSession() {
            return CompletableFuture.completedFuture("session");
        }

        public Turn prompt(String id, String text) {
            prompts++;
            return new Turn(CompletableFuture.completedFuture(null), done);
        }

        public CompletionStage<Void> cancel(String id) {
            if (!holdCancel) done.complete("cancelled");
            return done.handle((v, f) -> (Void) null);
        }

        public CompletionStage<Void> awaitQuiescence() {
            return quiescence;
        }

        public CompletionStage<Void> closeAsync() {
            done.complete("cancelled");
            return closing;
        }
    }

    DefaultAutomationSession authority() {
        var s = new DefaultAutomationSession(root, operations);
        assertTrue(s.openProjectConnection().success());
        return s;
    }

    ProjectAgentConnection connection(Peer p, DefaultAutomationSession s) {
        return new ProjectAgentConnection(
                p, s, () -> new AgentIntegrationPreparation.Result(true, "ready"), Runnable::run);
    }

    @Test
    void reservePrecedesPromptAndModelReleaseCannotUnlockIt() {
        var s = authority();
        var p = new Peer();
        var c = connection(p, s);
        var turn = c.prompt("session", "edit");
        assertTrue(turn.accepted().toCompletableFuture().isDone());
        assertThrows(ControlDeniedException.class, s::enterManual);
        assertThrows(ControlDeniedException.class, s::enterExecution);
        var task = s.acquire().task();
        assertNotNull(task);
        assertTrue(s.release(task).toCompletableFuture().join().success());
        assertFalse(s.snapshot().manualAllowed());
        p.done.complete("end_turn");
        assertEquals("end_turn", turn.completion().toCompletableFuture().join());
        assertFalse(c.busy());
        assertTrue(s.snapshot().manualAllowed());
        c.closeAsync().toCompletableFuture().join();
    }

    @Test
    void normalReplyWaitsForToolWorkerAndCancelDoesNotConfuseAcknowledgementWithTermination() {
        var s = authority();
        var p = new Peer();
        var c = connection(p, s);
        var turn = c.prompt("session", "build");
        var task = s.acquire().task();
        s.submit(
                task,
                "work",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null));
        p.done.complete("end_turn");
        assertTrue(c.busy());
        assertFalse(turn.completion().toCompletableFuture().isDone());
        assertThrows(ControlDeniedException.class, s::enterManual);
        var cancelled = c.cancel("session");
        assertTrue(operations.last.cancelled);
        assertFalse(cancelled.toCompletableFuture().isDone());
        operations.last.finish();
        cancelled.toCompletableFuture().join();
        assertFalse(c.busy());
        assertTrue(s.snapshot().manualAllowed());
    }

    @Test
    void dirtyDocumentsAndActiveManualWorkRejectBeforeSendingWithoutSaving() {
        var s = authority();
        var p = new Peer();
        var c = connection(p, s);
        try (var manual = s.enterManual()) {
            assertTrue(
                    c.prompt("session", "edit")
                            .completion()
                            .toCompletableFuture()
                            .isCompletedExceptionally());
        }
        var registration =
                s.registerDocuments(
                        new DocumentHandoff() {
                            public CompletionStage<Boolean> hasUnsavedChanges() {
                                return CompletableFuture.completedFuture(true);
                            }

                            public CompletionStage<Void> saveAll() {
                                throw new AssertionError("Must not save implicitly");
                            }

                            public CompletionStage<Void> refreshFromDisk() {
                                throw new AssertionError("Must not refresh a rejected draft");
                            }
                        });
        assertTrue(
                c.prompt("session", "edit")
                        .completion()
                        .toCompletableFuture()
                        .isCompletedExceptionally());
        assertEquals(0, p.prompts);
        assertFalse(c.busy());
        assertTrue(s.snapshot().manualAllowed());
        registration.unsubscribe();
    }

    @Test
    void closeDuringDocumentCheckWaitsAndCannotLeaveLateAuthority() {
        var s = authority();
        var dirty = new CompletableFuture<Boolean>();
        s.registerDocuments(
                new DocumentHandoff() {
                    public CompletionStage<Boolean> hasUnsavedChanges() {
                        return dirty;
                    }

                    public CompletionStage<Void> saveAll() {
                        throw new AssertionError();
                    }

                    public CompletionStage<Void> refreshFromDisk() {
                        return CompletableFuture.completedFuture(null);
                    }
                });
        var p = new Peer();
        var c = connection(p, s);
        var turn = c.prompt("session", "edit");
        var close = c.closeAsync();
        assertFalse(close.toCompletableFuture().isDone());
        dirty.complete(false);
        close.toCompletableFuture().join();
        assertEquals(0, p.prompts);
        assertTrue(s.snapshot().manualAllowed());
        assertFalse(c.busy());
        assertTrue(turn.completion().toCompletableFuture().isDone());
    }

    @Test
    void cancellationDuringPromptDispatchReachesTheRegisteredTransportTurn() throws Exception {
        var entered = new CountDownLatch(1);
        var deliver = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var registered = new AtomicBoolean();
        var p =
                new Peer() {
                    @Override
                    public Turn prompt(String id, String text) {
                        entered.countDown();
                        try {
                            if (!deliver.await(5, TimeUnit.SECONDS))
                                throw new IllegalStateException("Prompt gate timed out");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                        registered.set(true);
                        return super.prompt(id, text);
                    }

                    @Override
                    public CompletionStage<Void> cancel(String id) {
                        if (!registered.get()) return CompletableFuture.completedFuture(null);
                        cancelled.countDown();
                        return super.cancel(id);
                    }
                };
        var s = authority();
        try (var workers = Executors.newFixedThreadPool(3)) {
            var c =
                    new ProjectAgentConnection(
                            p, s, () -> new AgentIntegrationPreparation.Result(true, ""), workers);
            var prompt = c.prompt("session", "edit");
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var cancellation = c.cancel("session");
                assertFalse(cancellation.toCompletableFuture().isDone());
                assertFalse(s.snapshot().manualAllowed());
                deliver.countDown();
                assertTrue(cancelled.await(5, TimeUnit.SECONDS));
                cancellation.toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(
                        "cancelled",
                        prompt.completion().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertTrue(s.snapshot().manualAllowed());
            } finally {
                deliver.countDown();
            }
        }
    }

    @Test
    void cancellationFromPromptCallbackWaitsForTransportRegistration() {
        var connection = new AtomicReference<ProjectAgentConnection>();
        var cancelled = new AtomicReference<CompletionStage<Void>>();
        var p =
                new Peer() {
                    @Override
                    public Turn prompt(String id, String text) {
                        cancelled.set(connection.get().cancel(id));
                        return super.prompt(id, text);
                    }

                    @Override
                    public CompletionStage<Void> cancel(String id) {
                        assertEquals(1, prompts);
                        return super.cancel(id);
                    }
                };
        var s = authority();
        var c = connection(p, s);
        connection.set(c);
        var turn = c.prompt("session", "edit");
        assertEquals("cancelled", turn.completion().toCompletableFuture().join());
        cancelled.get().toCompletableFuture().join();
        assertTrue(s.snapshot().manualAllowed());
    }

    @Test
    void cleanupFailureKeepsReservationUntilExplicitSuccessfulRetry() {
        var s = authority();
        var refresh = new AtomicInteger();
        s.registerDocuments(
                new DocumentHandoff() {
                    public CompletionStage<Boolean> hasUnsavedChanges() {
                        return CompletableFuture.completedFuture(false);
                    }

                    public CompletionStage<Void> saveAll() {
                        throw new AssertionError();
                    }

                    public CompletionStage<Void> refreshFromDisk() {
                        return refresh.getAndIncrement() == 0
                                ? CompletableFuture.failedFuture(
                                        new IllegalStateException("disk unavailable"))
                                : CompletableFuture.completedFuture(null);
                    }
                });
        var p = new Peer();
        var c = connection(p, s);
        var turn = c.prompt("session", "edit");
        p.done.complete("end_turn");
        assertTrue(turn.completion().toCompletableFuture().isCompletedExceptionally());
        assertTrue(c.busy());
        assertFalse(s.snapshot().manualAllowed());
        c.recoverActivity().toCompletableFuture().join();
        assertFalse(c.busy());
        assertTrue(s.snapshot().manualAllowed());
        assertEquals(2, refresh.get());
    }

    @Test
    void toolPreparationIsIndependentOfAcpAndExplicitRetryRepairsIt() {
        var s = authority();
        var p = new Peer();
        var prepared = new AtomicBoolean();
        var c =
                new ProjectAgentConnection(
                        p,
                        s,
                        () ->
                                new AgentIntegrationPreparation.Result(
                                        prepared.get(), "not prepared"),
                        () -> {
                            prepared.set(true);
                            return new AgentIntegrationPreparation.Result(true, "ready");
                        },
                        Runnable::run);
        c.connect(new AcpSettings("fixture", List.of())).toCompletableFuture().join();
        assertFalse(c.servicesReady());
        assertEquals(AgentConnection.State.READY, c.status().state());
        assertTrue(
                c.prompt("session", "edit")
                        .completion()
                        .toCompletableFuture()
                        .isCompletedExceptionally());
        assertEquals(0, p.prompts);
        c.recoverActivity().toCompletableFuture().join();
        assertTrue(c.servicesReady());
        assertTrue(s.snapshot().manualAllowed());
        var turn = c.prompt("session", "edit");
        p.done.complete("end_turn");
        assertEquals("end_turn", turn.completion().toCompletableFuture().join());
    }

    @Test
    void runningPlayRefusesAiWithoutStoppingTheExecutionOwner() {
        var s = authority();
        var p = new Peer();
        var c = connection(p, s);
        try (var play = s.enterExecution()) {
            assertTrue(
                    c.prompt("session", "edit")
                            .completion()
                            .toCompletableFuture()
                            .isCompletedExceptionally());
            assertEquals(0, p.prompts);
            assertThrows(ControlDeniedException.class, s::enterManual);
        }
        var turn = c.prompt("session", "edit");
        assertEquals(1, p.prompts);
        p.done.complete("end_turn");
        turn.completion().toCompletableFuture().join();
    }

    @Test
    void cancelledToolTerminationDoesNotUnlockWhileAcpPromptIsStillRunning() {
        var s = authority();
        var p = new Peer();
        p.holdCancel = true;
        var c = connection(p, s);
        var turn = c.prompt("session", "edit");
        s.submit(
                s.acquire().task(),
                "work",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null));
        var cancel = c.cancel("session");
        assertTrue(operations.last.cancelled);
        operations.last.finish();
        assertFalse(cancel.toCompletableFuture().isDone());
        assertTrue(c.busy());
        assertFalse(s.snapshot().manualAllowed());
        assertThrows(ControlDeniedException.class, s::enterManual);
        p.done.complete("cancelled");
        cancel.toCompletableFuture().join();
        turn.completion().toCompletableFuture().join();
        assertTrue(s.snapshot().manualAllowed());
        assertFalse(c.busy());
    }

    @Test
    void transportFailureWaitsForNativeQuiescenceBeforeReturningEditing() {
        var s = authority();
        var p = new Peer();
        p.quiescence = new CompletableFuture<>();
        var c = connection(p, s);
        var turn = c.prompt("session", "edit");
        p.state = AgentConnection.State.FAILED;
        p.done.completeExceptionally(new IllegalStateException("transport died"));
        assertFalse(turn.completion().toCompletableFuture().isDone());
        assertFalse(s.snapshot().manualAllowed());
        p.quiescence.completeExceptionally(new IllegalStateException("native child still running"));
        assertTrue(turn.completion().toCompletableFuture().isCompletedExceptionally());
        assertTrue(c.busy());
        assertFalse(s.snapshot().manualAllowed());
        p.quiescence = CompletableFuture.completedFuture(null);
        c.recoverActivity().toCompletableFuture().join();
        assertFalse(c.busy());
        assertTrue(s.snapshot().manualAllowed());
    }

    @Test
    void projectCloseOwnsNativeAgentShutdownEvenWithoutUiCoordination() {
        var s = authority();
        var p = new Peer();
        p.closing = new CompletableFuture<>();
        var c = connection(p, s);
        var turn = c.prompt("session", "edit");
        var closed = s.closeAsync().toCompletableFuture();
        assertFalse(closed.isDone());
        assertFalse(s.snapshot().manualAllowed());
        assertTrue(s.snapshot().closed());
        assertThrows(ControlDeniedException.class, s::enterManual);
        p.closing.completeExceptionally(new IllegalStateException("native cleanup incomplete"));
        assertFalse(closed.join().success());
        assertTrue(turn.completion().toCompletableFuture().isCompletedExceptionally());
        p.closing = CompletableFuture.completedFuture(null);
        assertTrue(s.closeAsync().toCompletableFuture().join().success());
    }
}
