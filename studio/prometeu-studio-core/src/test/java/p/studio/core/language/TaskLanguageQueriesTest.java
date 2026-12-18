package p.studio.core.language;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.session.DefaultAutomationSession;
import p.studio.core.support.ControlledOperations;

class TaskLanguageQueriesTest {
    @TempDir Path root;

    @Test
    void failedQueryWaitsForTerminationBeforeReturningAndAcceptingTheNextQuery() throws Exception {
        var operations = new ControlledOperations();
        var submitted = new LinkedBlockingQueue<ControlledOperations.Handle<?>>();
        var executor =
                new OperationExecutor() {
                    @Override
                    public <R> OperationHandle<R> submit(String summary, Callable<R> work) {
                        var handle = operations.submit(summary, work);
                        submitted.add(operations.last);
                        return handle;
                    }
                };
        var session = new DefaultAutomationSession(root, executor);
        var projects = new ProjectAccessRegistry();
        var registration = projects.register(root, session::enterManual, () -> true, session);
        var queries =
                new TaskLanguageQueries(
                        projects,
                        new LanguageQueryPort() {
                            @Override
                            public Map<String, Object> query(
                                    TaskIdentity task,
                                    String operation,
                                    Map<String, Object> parameters) {
                                return Map.of("operation", operation);
                            }

                            @Override
                            public void endTask(TaskIdentity task) {}
                        });
        assertTrue(session.grant(false).toCompletableFuture().join().success());
        var task = session.acquire().task();
        try (var caller = Executors.newSingleThreadExecutor()) {
            var failed =
                    caller.submit(() -> queries.query(root, task.value(), "formatting", Map.of()));
            var worker = submitted.poll(5, TimeUnit.SECONDS);
            assertNotNull(worker);
            var failure =
                    new AutomationException(
                            AutomationFailure.Code.READ_ONLY_SCOPE, "Read-only dependency");
            worker.completed.completeExceptionally(failure);
            try {
                assertThrows(TimeoutException.class, () -> failed.get(100, TimeUnit.MILLISECONDS));
                assertEquals(
                        ControlResult.Status.BUSY,
                        assertThrows(
                                        ControlDeniedException.class,
                                        () -> session.submit(task, "overlap", () -> null))
                                .status());
            } finally {
                worker.stopped.complete(null);
            }
            var returned =
                    assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS))
                            .getCause();
            assertInstanceOf(AutomationException.class, returned);
            assertEquals(
                    failure.failure().code(), ((AutomationException) returned).failure().code());
            assertEquals(
                    true,
                    ((AutomationException) returned).failure().details().get("workerTerminated"));
            var next =
                    caller.submit(() -> queries.query(root, task.value(), "definition", Map.of()));
            var nextWorker = submitted.poll(5, TimeUnit.SECONDS);
            assertNotNull(nextWorker);
            nextWorker.finish();
            assertEquals("definition", next.get(5, TimeUnit.SECONDS).get("operation"));
        } finally {
            if (operations.last != null) operations.last.stopped.complete(null);
            session.closeAsync().toCompletableFuture().join();
            registration.unsubscribe();
        }
    }
}
