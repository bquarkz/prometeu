package p.studio.core.language;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import p.studio.api.automation.*;
import p.studio.core.project.ProjectAccessRegistry;

/** Shares project admission, cancellation and DEV observation with other agent work. */
public final class TaskLanguageQueries implements LanguageQueries {
    private final ProjectAccessRegistry projects;
    private final LanguageQueryPort language;
    private final Set<TaskIdentity> registered = ConcurrentHashMap.newKeySet();
    private final long executionMillis, cleanupMillis;

    public TaskLanguageQueries(ProjectAccessRegistry projects, LanguageQueryPort language) {
        this(projects, language, 10_000, 2_000);
    }

    public TaskLanguageQueries(
            ProjectAccessRegistry projects,
            LanguageQueryPort language,
            long executionMillis,
            long cleanupMillis) {
        this.projects = Objects.requireNonNull(projects);
        this.language = Objects.requireNonNull(language);
        this.executionMillis = executionMillis;
        this.cleanupMillis = cleanupMillis;
    }

    @Override
    public Map<String, Object> query(
            Path root, String taskId, String operation, Map<String, Object> parameters) {
        var session = projects.requireAutomation(root);
        var task = requireTask(session, taskId);
        if (registered.add(task)) {
            try {
                session.onTaskEnd(
                        task,
                        () -> {
                            try {
                                language.endTask(task);
                            } finally {
                                registered.remove(task);
                            }
                        });
            } catch (RuntimeException failure) {
                registered.remove(task);
                throw failure;
            }
        }
        var result = new AtomicReference<Map<String, Object>>();
        var execution = new LanguageQueryExecution(operation, executionMillis, cleanupMillis);
        execution.correlate(
                p.studio.api.values.ValueMaps.fields(
                        "projectRoot", task.projectRoot().toString(), "taskId", task.value()));
        var handle =
                session.submit(
                        task,
                        "LSP " + operation,
                        () -> {
                            var reply = language.query(task, operation, parameters, execution);
                            if (execution.hasFailure())
                                throw execution.exception(
                                        AutomationFailure.Code.LANGUAGE_QUERY_INTERNAL_FAILURE,
                                        "Language query failed",
                                        false);
                            result.set(reply);
                            Map<String, Object> view = Map.of();
                            if (reply.get("analysis") instanceof Map<?, ?> analysis
                                    && analysis.get("summary") != null) {
                                view =
                                        p.studio.api.values.ValueMaps.fields(
                                                "issues",
                                                analysis.getOrDefault("issues", null),
                                                "summary",
                                                analysis.get("summary"),
                                                "context",
                                                reply.getOrDefault("context", Map.of()));
                            }
                            return new AutomationOutcome(
                                    AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null, view);
                        });
        execution.correlate(Map.of("operationId", handle.id().value()));
        try {
            // A failed result must also wait for worker termination and admission
            // cleanup before the caller can issue its next query.
            handle.completion()
                    .toCompletableFuture()
                    .get(
                            Math.max(1, execution.deadlineNanos() - System.nanoTime()),
                            TimeUnit.NANOSECONDS);
            handle.termination()
                    .toCompletableFuture()
                    .get(
                            Math.max(1, execution.responseDeadlineNanos() - System.nanoTime()),
                            TimeUnit.NANOSECONDS);
            requireTask(session, taskId);
            var reply = new LinkedHashMap<>(Objects.requireNonNull(result.get()));
            if (reply.get("context") instanceof Map<?, ?> context) {
                var correlated = new LinkedHashMap<String, Object>();
                context.forEach((key, value) -> correlated.put((String) key, value));
                correlated.put("operationId", handle.id().value());
                reply.put("context", correlated);
            }
            return p.studio.api.values.ValueMaps.object(reply);
        } catch (ExecutionException failure) {
            awaitCleanup(handle, execution);
            if (failure.getCause() instanceof AutomationException domain) {
                execution.record(domain.failure());
                throw execution.exception(
                        domain.failure().code(),
                        domain.getMessage(),
                        handle.termination().toCompletableFuture().isDone());
            }
            if (failure.getCause() instanceof ControlDeniedException denied) throw denied;
            if (failure.getCause() instanceof IllegalArgumentException parametersFailure)
                throw parametersFailure;
            throw execution.exception(
                    AutomationFailure.Code.LANGUAGE_QUERY_INTERNAL_FAILURE,
                    "Language query failed",
                    handle.termination().toCompletableFuture().isDone());
        } catch (InterruptedException failure) {
            execution.record(
                    AutomationFailure.Code.LANGUAGE_QUERY_CANCELLED,
                    "Language query interrupted",
                    Map.of());
            execution.cancel();
            handle.cancel();
            Thread.currentThread().interrupt();
            throw execution.exception(
                    AutomationFailure.Code.LANGUAGE_QUERY_CANCELLED,
                    "Language query interrupted",
                    handle.termination().toCompletableFuture().isDone());
        } catch (TimeoutException failure) {
            execution.record(
                    AutomationFailure.Code.LANGUAGE_QUERY_TIMEOUT,
                    "Language query timed out",
                    Map.of());
            execution.cancel();
            handle.cancel();
            awaitCleanup(handle, execution);
            throw execution.exception(
                    AutomationFailure.Code.LANGUAGE_QUERY_TIMEOUT,
                    "Language query timed out",
                    handle.termination().toCompletableFuture().isDone());
        } catch (CancellationException failure) {
            execution.record(
                    AutomationFailure.Code.LANGUAGE_QUERY_CANCELLED,
                    "Language query cancelled",
                    Map.of());
            execution.cancel();
            handle.cancel();
            awaitCleanup(handle, execution);
            throw execution.exception(
                    AutomationFailure.Code.LANGUAGE_QUERY_CANCELLED,
                    "Language query cancelled",
                    handle.termination().toCompletableFuture().isDone());
        }
    }

    private static void awaitCleanup(
            p.studio.api.operation.OperationHandle<?> handle, LanguageQueryExecution execution) {
        try {
            handle.termination()
                    .toCompletableFuture()
                    .get(
                            Math.max(1, execution.responseDeadlineNanos() - System.nanoTime()),
                            TimeUnit.NANOSECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
            /* The response reports actual termination separately. */
        }
    }

    private static TaskIdentity requireTask(AutomationSession session, String id) {
        var snapshot = session.snapshot();
        if (snapshot.closed()
                || snapshot.state() != ControlState.AGENT_WORKING
                || snapshot.task() == null
                || !snapshot.task().value().equals(id))
            throw new ControlDeniedException(ControlResult.Status.INVALID_TASK);
        return snapshot.task();
    }
}
