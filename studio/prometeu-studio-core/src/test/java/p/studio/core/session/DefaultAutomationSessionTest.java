package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.api.automation.ControlResult.Status.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.support.ControlledOperations;

class DefaultAutomationSessionTest {
    @TempDir Path root;
    final ControlledOperations operations = new ControlledOperations();

    DefaultAutomationSession session() {
        return new DefaultAutomationSession(root, operations);
    }

    ControlResult await(CompletionStage<ControlResult> result) {
        return result.toCompletableFuture().join();
    }

    TaskIdentity start(DefaultAutomationSession s) {
        assertEquals(GRANTED, await(s.grant(false)).status());
        return s.acquire().task();
    }

    @Test
    void interactiveOwnerBlocksOtherWritersButAdmitsItsPreparationAcrossThreads() throws Exception {
        var s = session();
        var access = new ProjectAccessRegistry();
        access.register(root, s::enterManual, () -> true, s);
        try (var execution = access.enterExecution(root)) {
            assertThrows(ControlDeniedException.class, s::enterManual);
            assertThrows(ControlDeniedException.class, () -> access.enterManual(root));
            assertEquals(BUSY, await(s.grant(false)).status());
            var prepared =
                    access.prepareExecution(
                            root,
                            () ->
                                    access.submitManual(
                                            root,
                                            operations,
                                            "prepare",
                                            () -> {
                                                try (var nested = access.enterManual(root)) {
                                                    return "prepared";
                                                }
                                            }));
            assertThrows(ControlDeniedException.class, () -> access.enterManual(root));
            CompletableFuture.runAsync(operations.last::finish).get(2, TimeUnit.SECONDS);
            assertEquals("prepared", prepared.completion().toCompletableFuture().join());
            assertEquals(1, s.snapshot().manualOperations());
        }
        try (var edit = access.enterManual(root)) {
            assertEquals(1, s.snapshot().manualOperations());
        }
        assertEquals(0, s.snapshot().manualOperations());
    }

    @Test
    void manualTestRuntimeUsesExistingLeaseAndPreventsGrantUntilExplicitCleanup() {
        var s = session();
        var runtime =
                new ManagedHeadlessSession() {
                    public String sessionId() {
                        return "manual-test";
                    }

                    public void cancel() {}

                    public CompletionStage<Void> shutdown() {
                        return CompletableFuture.completedFuture(null);
                    }
                };
        assertThrows(ControlDeniedException.class, () -> s.attachRuntime(null, runtime));
        try (var lease = s.enterManual()) {
            s.attachRuntime(null, runtime);
            assertTrue(s.runtimeAttached());
        }
        assertEquals(BUSY, await(s.grant(false)).status());
        try (var lease = s.enterManual()) {
            s.detachRuntime(null, runtime);
        }
        assertFalse(s.runtimeAttached());
        assertEquals(GRANTED, await(s.grant(false)).status());
        await(s.reclaim());
    }

    @Test
    void publicationIsRequiredAndCloseWaitsForAbortedPublicationWithoutHoldingMonitor()
            throws Exception {
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var active = new AtomicBoolean();
        var cleaned = new AtomicBoolean();
        var s =
                new DefaultAutomationSession(
                        root,
                        operations,
                        ignored ->
                                new AutomationConnectionLifecycle.Publication() {
                                    public void publish() throws Exception {
                                        entered.countDown();
                                        assertTrue(proceed.await(5, TimeUnit.SECONDS));
                                    }

                                    public void activate() {
                                        active.set(true);
                                    }

                                    public void invalidate() {
                                        active.set(false);
                                    }

                                    public void close() {
                                        cleaned.set(true);
                                    }
                                });
        var grant = s.grant(false).toCompletableFuture();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertEquals(NOT_GRANTED, s.acquire().status());
        var closing = s.closeAsync().toCompletableFuture();
        assertFalse(closing.isDone());
        assertTrue(s.snapshot().closed());
        proceed.countDown();
        assertEquals(CLOSED, grant.get(5, TimeUnit.SECONDS).status());
        assertEquals(RETURNED, closing.get(5, TimeUnit.SECONDS).status());
        assertTrue(cleaned.get());
        assertFalse(active.get());
    }

    @Test
    void failedPublicationCannotGrantAndCleanupFailureStillCancelsWork() {
        var s =
                new DefaultAutomationSession(
                        root,
                        operations,
                        ignored -> {
                            throw new IOException("private details");
                        });
        assertEquals(CONNECTION_FAILED, await(s.grant(false)).status());
        assertTrue(s.snapshot().manualAllowed());
        assertEquals(NOT_GRANTED, s.acquire().status());
        assertFalse(s.snapshot().diagnostics().toString().contains("private details"));
        var active = new AtomicBoolean();
        var next =
                new DefaultAutomationSession(
                        root,
                        operations,
                        ignored ->
                                new AutomationConnectionLifecycle.Publication() {
                                    public void publish() {}

                                    public void activate() {
                                        active.set(true);
                                    }

                                    public void invalidate() {
                                        active.set(false);
                                    }

                                    public void close() throws Exception {
                                        throw new IOException("file failure");
                                    }
                                });
        var task = start(next);
        next.submit(
                task,
                "running",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null));
        var returned = next.reclaim().toCompletableFuture();
        assertFalse(active.get());
        assertTrue(operations.last.cancelled);
        assertFalse(returned.isDone());
        operations.last.finish();
        assertEquals(CLEANUP_FAILED, returned.join().status());
        assertTrue(await(next.reclaim()).success());
    }

    @Test
    void terminationObserversCanSubmitTheNextOperation() {
        var s = session();
        var task = start(s);
        var first =
                s.submit(
                        task,
                        "first",
                        () ->
                                new AutomationOutcome(
                                        AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null));
        var worker = operations.last;
        var next =
                first.termination()
                        .thenRun(() ->
                                s.submit(
                                        task,
                                        "next",
                                        () ->
                                                new AutomationOutcome(
                                                        AutomationOutcome.Kind.SUCCEEDED,
                                                        0,
                                                        0,
                                                        List.of(),
                                                        null)));
        worker.finish();
        assertDoesNotThrow(() -> next.toCompletableFuture().join());
        operations.last.finish();
        assertEquals(RETURNED, await(s.release(task)).status());
    }

    @Test
    void taskCleanupRunsAfterWorkerTerminationAndBeforeManualControl() {
        var s = session();
        var task = start(s);
        var cleaned = new AtomicInteger();
        s.onTaskEnd(
                task,
                () -> {
                    assertTrue(operations.last.stopped.isDone());
                    assertFalse(s.snapshot().manualAllowed());
                    cleaned.incrementAndGet();
                });
        s.submit(
                task,
                "language query",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null));
        var returning = s.reclaim().toCompletableFuture();
        assertTrue(operations.last.cancelled);
        assertEquals(0, cleaned.get());
        assertFalse(returning.isDone());
        operations.last.finish();
        assertEquals(RETURNED, returning.join().status());
        assertEquals(1, cleaned.get());
        s.closeAsync().toCompletableFuture().join();
        assertEquals(1, cleaned.get());
        assertThrows(ControlDeniedException.class, () -> s.onTaskEnd(task, () -> {}));
    }

    @Test
    void explicitGrantAndProjectScopedIdentityAreRequired() {
        var s = session();
        assertEquals(NOT_GRANTED, s.acquire().status());
        var task = start(s);
        assertEquals(NOT_GRANTED, s.acquire().status());
        assertEquals(
                INVALID_TASK,
                await(s.release(new TaskIdentity(root.resolve("other"), task.value()))).status());
        assertThrows(ControlDeniedException.class, s::enterManual);
        assertEquals(RETURNED, await(s.release(task)).status());
        var next = start(s);
        assertNotEquals(task, next);
        assertEquals(INVALID_TASK, await(s.release(task)).status());
        assertEquals(ControlState.AGENT_WORKING, s.snapshot().state());
    }

    @Test
    void racingClientsCannotBothAcquireAndWaitingGrantCanBeReclaimed() throws Exception {
        var s = session();
        s.grant(false).toCompletableFuture().join();
        assertEquals(RETURNED, await(s.reclaim()).status());
        assertEquals(NOT_GRANTED, s.acquire().status());
        s.grant(false).toCompletableFuture().join();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(s::acquire);
            var b = pool.submit(s::acquire);
            assertEquals(
                    1, Stream.of(a.get(), b.get()).filter(r -> r.status() == ACQUIRED).count());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void captureFromWrongRuntimeIsNotPublished() {
        var s = session();
        var task = start(s);
        s.attachRuntime(task, new Runtime());
        s.submit(
                task,
                "wrong frame",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED,
                                0,
                                0,
                                List.of(),
                                new CanonicalCapture(
                                        "other-session", "build", 0, 0, 1, 1, 1, new byte[] {1})));
        operations.last.finish();
        assertNull(s.snapshot().capture());
    }

    @Test
    void closureDisposesPendingRefreshWithoutWaitingForPresentationThread() {
        var s = session();
        var docs =
                new Documents() {
                    @Override
                    public void close() {
                        refresh.complete(null);
                    }
                };
        docs.refresh = new CompletableFuture<>();
        var registration = s.registerDocuments(docs);
        start(s);
        var returned = s.reclaim().toCompletableFuture();
        assertFalse(returned.isDone());
        assertEquals(RETURNED, await(s.closeAsync()).status());
        registration.unsubscribe();
        assertEquals(RETURNED, returned.join().status());
        assertFalse(s.snapshot().manualAllowed());
    }

    @Test
    void manualAndAgentAcquisitionRaceHasOnlyOneWinner() throws Exception {
        for (int n = 0; n < 100; n++) {
            var s = session();
            var gate = new CountDownLatch(1);
            var workers = Executors.newFixedThreadPool(2);
            try {
                var manual =
                        workers.submit(() -> {
                            gate.await();
                            try {
                                return s.enterManual();
                            } catch (ControlDeniedException denied) {
                                return null;
                            }
                        });
                var grant =
                        workers.submit(() -> {
                            gate.await();
                            return await(s.grant(false));
                        });
                gate.countDown();
                var lease = manual.get(2, TimeUnit.SECONDS);
                var granted = grant.get(2, TimeUnit.SECONDS).status() == GRANTED;
                assertNotEquals(lease != null, granted);
                if (lease != null) lease.close();
            } finally {
                workers.shutdownNow();
            }
        }
    }

    @Test
    void projectCloseDuringReturnRevokesPublicationAndRunsProjectShutdown() {
        var active = new AtomicBoolean();
        var publicationClosed = new AtomicBoolean();
        var shutdown = new CompletableFuture<Void>();
        var s =
                new DefaultAutomationSession(
                        root,
                        operations,
                        ignored ->
                                new AutomationConnectionLifecycle.Publication() {
                                    public void publish() {}

                                    public void activate() {
                                        active.set(true);
                                    }

                                    public void invalidate() {
                                        active.set(false);
                                    }

                                    public void close() {
                                        publicationClosed.set(true);
                                    }
                                });
        assertTrue(s.openProjectConnection().success());
        s.registerProjectShutdown(() -> shutdown);
        var documents = new Documents();
        documents.refresh = new CompletableFuture<>();
        s.registerDocuments(documents);
        var activity = await(s.beginIntegratedActivity());
        var returned = s.finishIntegratedActivity(activity.task(), false).toCompletableFuture();
        var closing = s.closeAsync().toCompletableFuture();
        assertFalse(active.get());
        assertFalse(closing.isDone());
        documents.refresh.complete(null);
        assertEquals(RETURNED, returned.join().status());
        assertTrue(publicationClosed.get());
        assertFalse(closing.isDone());
        shutdown.complete(null);
        assertEquals(RETURNED, closing.join().status());
    }

    @Test
    void delayedCancellationAndReturnCannotAffectNewIntegratedActivity() {
        var s = session();
        assertTrue(s.openProjectConnection().success());
        var previous = await(s.beginIntegratedActivity()).task();
        assertEquals(RETURNED, await(s.finishIntegratedActivity(previous, false)).status());
        var current = await(s.beginIntegratedActivity()).task();
        s.submit(
                current,
                "second turn",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null));
        s.requestIntegratedCancellation(previous);
        assertEquals(RETURNED, await(s.finishIntegratedActivity(previous, true)).status());
        assertFalse(operations.last.cancelled);
        assertEquals(current, s.snapshot().task());
        var finishing = s.finishIntegratedActivity(current, true).toCompletableFuture();
        assertTrue(operations.last.cancelled);
        operations.last.completed.cancel(false);
        assertFalse(finishing.isDone());
        assertFalse(s.snapshot().manualAllowed());
        operations.last.finish();
        assertEquals(RETURNED, finishing.join().status());
        assertTrue(s.snapshot().manualAllowed());
    }

    @Test
    void dirtyDocumentsRequireSuccessfulSaveAndRefreshBeforeManualReturn() {
        var s = session();
        var docs = new Documents();
        docs.dirty = true;
        s.registerDocuments(docs);
        assertEquals(DIRTY_DOCUMENTS, await(s.grant(false)).status());
        assertTrue(s.snapshot().manualAllowed());
        assertEquals(0, docs.saves);
        docs.failSave = true;
        assertEquals(SAVE_FAILED, await(s.grant(true)).status());
        assertTrue(docs.dirty);
        assertTrue(s.snapshot().manualAllowed());
        docs.failSave = false;
        assertEquals(GRANTED, await(s.grant(true)).status());
        assertFalse(docs.dirty);
        docs.refresh = new CompletableFuture<>();
        var returned = s.reclaim().toCompletableFuture();
        assertEquals(ControlState.RETURNING_CONTROL, s.snapshot().state());
        assertEquals(
                ControlObservation.Cleanup.PENDING, s.snapshot().controlObservation().cleanup());
        assertTrue(s.snapshot().controlObservation().taskRevoked());
        assertFalse(returned.isDone());
        assertFalse(s.snapshot().manualAllowed());
        docs.refresh.complete(null);
        assertEquals(RETURNED, returned.join().status());
        assertTrue(s.snapshot().manualAllowed());
        assertEquals(ControlObservation.Cleanup.COMPLETED, returned.join().observation().cleanup());
    }

    @Test
    void revocationInvalidatesFirstAndWaitsForWorkerAndRuntimeBeforeRefresh() {
        var s = session();
        var docs = new Documents();
        s.registerDocuments(docs);
        var task = start(s);
        var runtime = new Runtime();
        s.attachRuntime(task, runtime);
        var capture = new CanonicalCapture("session", "build", 20, 7, 2, 2, 2, new byte[] {1});
        s.submit(
                task,
                "advance",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.SUCCEEDED, 20, 20, List.of(), capture));
        assertThrows(ControlDeniedException.class, () -> s.submit(task, "overlap", () -> null));
        var returned = s.reclaim().toCompletableFuture();
        assertNull(s.snapshot().task());
        assertTrue(operations.last.cancelled);
        assertTrue(runtime.cancelled);
        assertThrows(ControlDeniedException.class, () -> s.submit(task, "late", () -> null));
        assertEquals(0, docs.refreshes);
        operations.last.finish(); // A late successful completion must not publish a frame.
        assertNull(s.snapshot().capture());
        assertFalse(returned.isDone());
        runtime.stopped.complete(null);
        assertEquals(RETURNED, returned.join().status());
        assertEquals(1, docs.refreshes);
    }

    @Test
    void guestFaultAndCancellationDoNotRevokeAuthorityAndCaptureIsImmutable() {
        var s = session();
        var task = start(s);
        var runtime = new Runtime();
        s.attachRuntime(task, runtime);
        byte[] bytes = {1, 2};
        var frame = new CanonicalCapture("session", "build", 9, 4, 2, 2, 2, bytes);
        bytes[0] = 8;
        frame.png()[0] = 9;
        assertEquals(1, frame.png()[0]);
        s.submit(
                task,
                "fault",
                () ->
                        new AutomationOutcome(
                                AutomationOutcome.Kind.GUEST_FAULT,
                                10,
                                9,
                                List.of("fault"),
                                frame));
        operations.last.finish();
        assertEquals(ControlState.AGENT_WORKING, s.snapshot().state());
        assertEquals(frame, s.snapshot().capture());
        assertEquals(List.of("fault"), s.snapshot().diagnostics());
        s.markCaptureStale();
        assertTrue(s.snapshot().stale());
        s.submit(
                        task,
                        "cancel",
                        () ->
                                new AutomationOutcome(
                                        AutomationOutcome.Kind.CANCELLED, 10, 0, List.of(), null))
                .cancel();
        operations.last.finish();
        assertEquals(task, s.snapshot().task());
    }

    @Test
    void failedCleanupKeepsGuardAndHumanCanRetry() {
        var s = session();
        var docs = new Documents();
        s.registerDocuments(docs);
        start(s);
        docs.refresh =
                CompletableFuture.failedFuture(new IllegalStateException("disk unavailable"));
        var failed = await(s.reclaim());
        assertEquals(CLEANUP_FAILED, failed.status());
        assertEquals(ControlObservation.Cleanup.FAILED, failed.observation().cleanup());
        assertTrue(failed.observation().taskRevoked());
        assertEquals(AutomationFailure.Code.CLEANUP_FAILED, failed.observation().failure().code());
        assertThrows(ControlDeniedException.class, s::enterManual);
        docs.refresh = CompletableFuture.completedFuture(null);
        assertEquals(RETURNED, await(s.reclaim()).status());
        assertTrue(s.snapshot().manualAllowed());
    }

    @Test
    void protectedReclaimKeepsRuntimeUntilHumanExplicitlyDiscardsGameRam() {
        var s = session();
        var task = start(s);
        var discarded = new AtomicBoolean();
        s.attachRuntime(
                task,
                new ManagedHeadlessSession() {
                    public String sessionId() {
                        return "dirty";
                    }

                    public void cancel() {}

                    public CompletionStage<Void> shutdown() {
                        return shutdown(false);
                    }

                    public CompletionStage<Void> shutdown(boolean consent) {
                        if (!consent)
                            return CompletableFuture.failedFuture(
                                    new AutomationException(
                                            new AutomationFailure(
                                                    AutomationFailure.Code.MEMCARD_ERROR,
                                                    "Unsaved changes",
                                                    Map.of(
                                                            "details",
                                                            Map.of("reason", "unsaved_changes")))));
                        discarded.set(true);
                        return CompletableFuture.completedFuture(null);
                    }
                });
        assertEquals(BUSY, await(s.reclaimDiscardingUnsavedGameData()).status());
        assertEquals(CLEANUP_FAILED, await(s.reclaim()).status());
        assertFalse(discarded.get());
        assertFalse(s.snapshot().manualAllowed());
        assertTrue(s.snapshot().diagnostics().toString().contains("unsaved_changes"));
        assertEquals(RETURNED, await(s.reclaimDiscardingUnsavedGameData()).status());
        assertTrue(discarded.get());
        assertTrue(s.snapshot().manualAllowed());
    }

    @Test
    void registryIsPerProjectAndClosedAuthorityCannotBeReused() {
        var registry = new ProjectAccessRegistry();
        var s = session();
        var registration = registry.register(root, s::enterManual);
        start(s);
        assertThrows(
                ControlDeniedException.class,
                () -> registry.enterManual(root.resolve("assets/new")));
        try (var unrelated = registry.enterManual(root.resolveSibling("unrelated"))) {
            assertNotNull(unrelated);
        }
        await(s.closeAsync());
        assertEquals(CLOSED, s.acquire().status());
        assertThrows(ControlDeniedException.class, () -> registry.enterManual(root));
        registration.unsubscribe();
        var reopened = session();
        registry.register(root, reopened::enterManual);
        try (var manual = registry.enterManual(root)) {
            assertEquals(1, reopened.snapshot().manualOperations());
        }
    }

    @Test
    void closeCancelsManualWorkWithoutCallingItUnderAuthorityLock() throws Exception {
        var s = session();
        var lease = s.enterManual();
        lease.onProjectClose(() -> {
            var worker =
                    CompletableFuture.runAsync(() -> {
                        s.snapshot();
                        lease.close();
                    });
            assertDoesNotThrow(() -> worker.get(2, TimeUnit.SECONDS));
        });
        assertEquals(RETURNED, await(s.closeAsync()).status());
        assertTrue(s.snapshot().closed());
        assertFalse(s.snapshot().manualAllowed());
    }

    @Test
    void closeDuringSaveCannotGrantAfterProjectHasClosed() {
        var s = session();
        var docs = new Documents();
        docs.dirty = true;
        docs.save = new CompletableFuture<>();
        s.registerDocuments(docs);
        var grant = s.grant(true);
        assertTrue(s.snapshot().handoffPending());
        var closing = s.closeAsync().toCompletableFuture();
        assertTrue(s.snapshot().closed());
        assertFalse(closing.isDone(), "Close must wait for the in-flight document save");
        assertEquals(CLOSED, s.acquire().status());
        docs.save.complete(null);
        assertEquals(RETURNED, await(closing).status());
        assertEquals(CLOSED, await(grant).status());
    }

    @Test
    void failedTaskResourceCleanupIsRetainedForExplicitRetry() {
        var s = session();
        s.grant(false).toCompletableFuture().join();
        var identity = s.acquire().task();
        var attempts = new AtomicInteger();
        s.onTaskEnd(
                identity,
                () -> {
                    if (attempts.incrementAndGet() == 1)
                        throw new IllegalStateException("release failed");
                });
        assertEquals(CLEANUP_FAILED, await(s.reclaim()).status());
        assertEquals(ControlState.RETURNING_CONTROL, s.snapshot().state());
        assertFalse(s.snapshot().manualAllowed());
        assertEquals(RETURNED, await(s.reclaim()).status());
        assertEquals(2, attempts.get());
        assertTrue(s.snapshot().manualAllowed());
    }

    static class Documents implements DocumentHandoff {
        boolean dirty, failSave;
        int saves, refreshes;
        CompletableFuture<Void> save = CompletableFuture.completedFuture(null),
                refresh = CompletableFuture.completedFuture(null);

        public CompletionStage<Boolean> hasUnsavedChanges() {
            return CompletableFuture.completedFuture(dirty);
        }

        public CompletionStage<Void> saveAll() {
            saves++;
            if (failSave)
                return CompletableFuture.failedFuture(new IllegalStateException("save failed"));
            return save.thenRun(() -> dirty = false);
        }

        public CompletionStage<Void> refreshFromDisk() {
            refreshes++;
            return refresh;
        }
    }

    static class Runtime implements ManagedHeadlessSession {
        final CompletableFuture<Void> stopped = new CompletableFuture<>();
        boolean cancelled;

        public String sessionId() {
            return "session";
        }

        public void cancel() {
            cancelled = true;
        }

        public CompletionStage<Void> shutdown() {
            return stopped;
        }
    }
}
