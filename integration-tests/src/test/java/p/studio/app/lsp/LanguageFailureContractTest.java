package p.studio.app.lsp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.*;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.api.operation.OperationState;
import p.studio.app.compiler.CompilerProjectKnowledge;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.language.*;
import p.studio.core.project.*;
import p.studio.core.session.DefaultAutomationSession;
import p.studio.lsp.services.protocol.ExternalSourceLanguageServer;

/** Faults are injected at the embedded protocol or task execution boundary. */
@Tag("integration")
class LanguageFailureContractTest {
    @TempDir Path root;

    @Test
    void protocolMechanismsBecomeNeutralFailuresAndLegacyFallbackStaysLimited() throws Exception {
        root = root.toRealPath();
        var json = new ObjectMapper();
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"fault\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var source = Files.createDirectories(root.resolve("src")).resolve("main.pbs");
        Files.writeString(source, "fn x() -> int { return 1; }\n");
        var access = new ProjectAccessRegistry();
        var catalog =
                new ProjectCatalogService(
                        root.getParent(), json, new ProjectLocalStudioSetupStore(json));
        var knowledge = new CompilerProjectKnowledge(access, catalog, json);
        var faults = new LinkedHashMap<Integer, AutomationFailure.Code>();
        faults.put(-32020, AutomationFailure.Code.LANGUAGE_QUERY_REVISION_MISMATCH);
        faults.put(-32603, AutomationFailure.Code.LANGUAGE_QUERY_INTERNAL_FAILURE);
        faults.put(-32099, AutomationFailure.Code.LANGUAGE_QUERY_PROTOCOL_FAILURE);
        faults.put(0, AutomationFailure.Code.LANGUAGE_QUERY_TIMEOUT);
        faults.put(1, null); // controlled standard-only server
        try (var threads = Executors.newCachedThreadPool()) {
            var authority =
                    new DefaultAutomationSession(root, new ExecutorOperationExecutor(threads));
            var registration = access.register(root, authority::enterManual, () -> true, authority);
            authority.grant(false).toCompletableFuture().join();
            var task = authority.acquire().task();
            try {
                final var project = catalog.openProject(root);
                final var params = Map.<String, Object>of("uri", source.toUri().toString());
                for (final var fault : faults.entrySet()) {
                    final var pending = new AtomicReference<CompletableFuture<InitializeResult>>();
                    try (final var language =
                            new InProcessLanguageWorkspace(
                                    null,
                                    null,
                                    catalog,
                                    knowledge,
                                    json,
                                    server -> initializeFault(server, fault.getKey(), pending))) {
                        language.boot(project);
                        final var queries =
                                new TaskLanguageQueries(access, language.savedQueries(), 700, 500);
                        if (fault.getValue() == null) {
                            final var reply =
                                    queries.query(root, task.value(), "diagnostics", params);
                            assertTrue(
                                    reply.get("limitations")
                                            .toString()
                                            .contains("ANALYSIS_DETAILS_UNAVAILABLE"));
                            assertTrue(reply.get("analysis").toString().contains("not-evaluated"));
                        } else {
                            final var failure =
                                    assertThrows(
                                                    AutomationException.class,
                                                    () ->
                                                            queries.query(
                                                                    root,
                                                                    task.value(),
                                                                    "diagnostics",
                                                                    params))
                                            .failure();
                            assertEquals(fault.getValue(), failure.code());
                            assertTrue(failure.runtimeError().isEmpty());
                            assertEquals(true, failure.details().get("workerTerminated"));
                            assertNotNull(failure.details().get("queryId"));
                            if (fault.getKey() == 0) assertTrue(pending.get().isCancelled());
                        }
                    }
                }
                try (final var language =
                        new InProcessLanguageWorkspace(null, null, catalog, knowledge, json)) {
                    final var missing = new TaskLanguageQueries(access, language.savedQueries());
                    assertEquals(
                            AutomationFailure.Code.LANGUAGE_SERVER_UNAVAILABLE,
                            assertThrows(
                                            AutomationException.class,
                                            () ->
                                                    missing.query(
                                                            root,
                                                            task.value(),
                                                            "diagnostics",
                                                            params))
                                    .failure()
                                    .code());
                }
            } finally {
                authority.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
                registration.unsubscribe();
            }
        }
    }

    @Test
    void cancellationAndCleanupFailuresHaveSeparateNeutralCodes() throws Exception {
        try (var workers = Executors.newCachedThreadPool()) {
            var authority =
                    new DefaultAutomationSession(root, new ExecutorOperationExecutor(workers));
            var access = new ProjectAccessRegistry();
            var registration = access.register(root, authority::enterManual, () -> true, authority);
            authority.grant(false).toCompletableFuture().join();
            var task = authority.acquire().task();
            try {
                for (boolean cleanupFailure : List.of(false, true)) {
                    var port =
                            new LanguageQueryPort() {
                                public void endTask(TaskIdentity identity) {}

                                public Map<String, Object> query(
                                        TaskIdentity identity,
                                        String operation,
                                        Map<String, Object> parameters) {
                                    throw new AssertionError();
                                }

                                public Map<String, Object> query(
                                        TaskIdentity identity,
                                        String operation,
                                        Map<String, Object> parameters,
                                        LanguageQueryExecution execution) {
                                    if (!cleanupFailure)
                                        throw new CancellationException("controlled cancellation");
                                    execution.own(() -> {
                                        throw new IllegalStateException(
                                                "controlled cleanup failure");
                                    });
                                    execution.cancel();
                                    return Map.of();
                                }
                            };
                    var queries = new TaskLanguageQueries(access, port);
                    var error =
                            assertThrows(
                                            AutomationException.class,
                                            () ->
                                                    queries.query(
                                                            root,
                                                            task.value(),
                                                            "diagnostics",
                                                            Map.of()))
                                    .failure();
                    assertEquals(
                            cleanupFailure
                                    ? AutomationFailure.Code.LANGUAGE_QUERY_CLEANUP_FAILED
                                    : AutomationFailure.Code.LANGUAGE_QUERY_CANCELLED,
                            error.code());
                    assertEquals(true, error.details().get("workerTerminated"));
                    if (cleanupFailure) assertEquals("failed", error.details().get("cleanup"));
                    assertEquals(ControlState.AGENT_WORKING, authority.snapshot().state());
                }
            } finally {
                authority.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
                registration.unsubscribe();
            }
        }
    }

    private static ExternalSourceLanguageServer initializeFault(
            ExternalSourceLanguageServer server,
            int fault,
            AtomicReference<CompletableFuture<InitializeResult>> pending) {
        return (ExternalSourceLanguageServer)
                Proxy.newProxyInstance(
                        ExternalSourceLanguageServer.class.getClassLoader(),
                        new Class<?>[] {ExternalSourceLanguageServer.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("initialize")) {
                                if (fault == 0) {
                                    final var waiting = new CompletableFuture<InitializeResult>();
                                    pending.set(waiting);
                                    return waiting;
                                }
                                if (fault == 1) {
                                    final var initialize = (InitializeParams) args[0];
                                    initialize.setCapabilities(new ClientCapabilities());
                                    initialize.setInitializationOptions(null);
                                    return server.initialize(initialize)
                                            .thenApply(result -> {
                                                result.getCapabilities().setExperimental(null);
                                                return result;
                                            });
                                }
                                return CompletableFuture.failedFuture(
                                        new ResponseErrorException(
                                                new ResponseError(
                                                        fault,
                                                        "controlled protocol failure",
                                                        null)));
                            }
                            try {
                                return method.invoke(server, args);
                            } catch (InvocationTargetException failure) {
                                throw failure.getCause();
                            }
                        });
    }

    @Test
    void delayedChildCleanupKeepsAdmissionAndPrimaryFailureUntilActualTermination()
            throws Exception {
        try (var threads = Executors.newCachedThreadPool()) {
            var authority =
                    new DefaultAutomationSession(root, new ExecutorOperationExecutor(threads));
            var access = new ProjectAccessRegistry();
            var registration = access.register(root, authority::enterManual, () -> true, authority);
            authority.grant(false).toCompletableFuture().join();
            var task = authority.acquire().task();
            var childEntered = new CountDownLatch(1);
            var releaseChild = new CountDownLatch(1);
            var executionRef = new AtomicReference<LanguageQueryExecution>();
            var port =
                    new LanguageQueryPort() {
                        public Map<String, Object> query(
                                TaskIdentity task,
                                String operation,
                                Map<String, Object> parameters) {
                            throw new AssertionError();
                        }

                        public void endTask(TaskIdentity task) {}

                        public Map<String, Object> query(
                                TaskIdentity task,
                                String operation,
                                Map<String, Object> parameters,
                                LanguageQueryExecution execution) {
                            executionRef.set(execution);
                            var child = Executors.newSingleThreadExecutor();
                            child.submit(() -> {
                                childEntered.countDown();
                                boolean interrupted = false;
                                while (true)
                                    try {
                                        releaseChild.await();
                                        break;
                                    } catch (InterruptedException ignored) {
                                        interrupted = true;
                                    }
                                if (interrupted) Thread.currentThread().interrupt();
                            });
                            try {
                                assertTrue(childEntered.await(2, TimeUnit.SECONDS));
                            } catch (InterruptedException stopped) {
                                Thread.currentThread().interrupt();
                            }
                            execution.own(child::shutdownNow);
                            execution.finishWorkers(child);
                            execution.record(
                                    AutomationFailure.Code.LANGUAGE_QUERY_INTERNAL_FAILURE,
                                    "late failure",
                                    Map.of());
                            return Map.of("late", true);
                        }
                    };
            try {
                var queries = new TaskLanguageQueries(access, port, 150, 150);
                var call =
                        threads.submit(
                                () -> queries.query(root, task.value(), "diagnostics", Map.of()));
                assertTrue(childEntered.await(2, TimeUnit.SECONDS));
                var error =
                        assertInstanceOf(
                                        AutomationException.class,
                                        assertThrows(
                                                        ExecutionException.class,
                                                        () -> call.get(2, TimeUnit.SECONDS))
                                                .getCause())
                                .failure();
                assertEquals(AutomationFailure.Code.LANGUAGE_QUERY_TIMEOUT, error.code());
                assertEquals(false, error.details().get("workerTerminated"));
                assertEquals(
                        ControlResult.Status.BUSY,
                        assertThrows(
                                        ControlDeniedException.class,
                                        () -> authority.submit(task, "successor", () -> null))
                                .status());
                assertEquals(ControlState.AGENT_WORKING, authority.snapshot().state());
                releaseChild.countDown();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (authority.snapshot().operation().state() != OperationState.CANCELLED
                        && System.nanoTime() < deadline) Thread.onSpinWait();
                assertEquals(
                        AutomationFailure.Code.LANGUAGE_QUERY_TIMEOUT,
                        executionRef
                                .get()
                                .exception(
                                        AutomationFailure.Code.LANGUAGE_QUERY_INTERNAL_FAILURE,
                                        "later",
                                        true)
                                .failure()
                                .code());
            } finally {
                releaseChild.countDown();
                authority.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
                registration.unsubscribe();
            }
        }
    }
}
