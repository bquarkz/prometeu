package p.studio.core.language;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import p.studio.api.automation.*;
import p.studio.api.values.ValueMaps;

/**
 * Per-admitted-call budget/resources. Session and operation handle retain authority and admission.
 */
public final class LanguageQueryExecution {
    private final String queryId = UUID.randomUUID().toString();
    private final long executionMillis, cleanupMillis, deadline;
    private final String operation;
    private final List<Runnable> cancellations = new CopyOnWriteArrayList<>();
    private final AtomicReference<AutomationFailure> primary = new AtomicReference<>();
    private volatile String cleanup = "not-started", method;
    private volatile boolean cancelled, cleanupFailed;
    private volatile Map<String, Object> context = Map.of();

    public void correlate(Map<String, Object> additions) {
        var merged = new LinkedHashMap<>(context);
        merged.putAll(additions);
        context = ValueMaps.object(merged);
    }

    public LanguageQueryExecution(String operation, long executionMillis, long cleanupMillis) {
        this.operation = operation;
        this.method = operation;
        this.executionMillis = executionMillis;
        this.cleanupMillis = cleanupMillis;
        this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(executionMillis);
    }

    public String queryId() {
        return queryId;
    }

    public long deadlineNanos() {
        return deadline;
    }

    public long responseDeadlineNanos() {
        return deadline + TimeUnit.MILLISECONDS.toNanos(cleanupMillis);
    }

    public void method(String method) {
        this.method = method;
    }

    public void own(Runnable cancellation) {
        cancellations.add(cancellation);
        if (cancelled) cancellation.run();
    }

    public void cancel() {
        cancelled = true;
        for (var action : cancellations)
            try {
                action.run();
            } catch (RuntimeException failure) {
                cleanupFailed = true;
                cleanup = "failed";
                record(
                        AutomationFailure.Code.LANGUAGE_QUERY_CLEANUP_FAILED,
                        "Language query resource cleanup failed",
                        Map.of());
            }
    }

    public void record(AutomationFailure failure) {
        primary.compareAndSet(null, failure);
    }

    public boolean hasFailure() {
        return primary.get() != null;
    }

    public void record(AutomationFailure.Code code, String message, Map<String, Object> details) {
        record(new AutomationFailure(code, message, Map.of(), details));
    }

    /**
     * Keep the managed worker alive until its owned executor really stops, even after the caller's
     * response budget.
     */
    public void finishWorkers(ExecutorService workers) {
        cleanup = "running";
        workers.shutdownNow();
        boolean interrupted = Thread.interrupted();
        try {
            while (!workers.isTerminated()) {
                try {
                    workers.awaitTermination(50, TimeUnit.MILLISECONDS);
                } catch (InterruptedException stop) {
                    interrupted = true;
                }
                if (!workers.isTerminated() && System.nanoTime() >= responseDeadlineNanos())
                    cleanup = "pending";
            }
            cleanup = "terminated";
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    public AutomationException exception(
            AutomationFailure.Code fallback, String message, boolean workerTerminated) {
        var failure = primary.get();
        if (failure == null) {
            record(fallback, message, Map.of());
            failure = primary.get();
        }
        var details = new LinkedHashMap<>(failure.details());
        details.putAll(context);
        details.putAll(
                ValueMaps.fields(
                        "component",
                        "lsp",
                        "operation",
                        operation,
                        "method",
                        method,
                        "queryId",
                        queryId,
                        "executionBudgetMs",
                        executionMillis,
                        "cleanupBudgetMs",
                        cleanupMillis,
                        "workerTerminated",
                        workerTerminated,
                        "cleanup",
                        cleanupFailed ? "failed" : workerTerminated ? "terminated" : cleanup));
        return new AutomationException(
                new AutomationFailure(
                        failure.code(), failure.message(), failure.runtimeError(), details));
    }
}
