package p.studio.core.session;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import p.studio.api.ai.*;
import p.studio.api.automation.*;

/** One project activity owns editing admission through ACP and Core worker finalization. */
public final class ProjectAgentConnection implements AgentConnection {
    private final AgentConnection agent;
    private final AutomationSession automation;
    private final Supplier<AgentIntegrationPreparation.Result> preparation, repair;
    private final Executor executor;
    private final Object transportDispatch = new Object();

    private static final class PromptDelivery {
        final CompletableFuture<Boolean> done = new CompletableFuture<>();
        boolean started;
    }

    private PromptDelivery currentDelivery;
    private final List<Consumer<Status>> observers = new CopyOnWriteArrayList<>();
    private volatile boolean occupied, closing, cancelling, requiresAgentCleanup;
    private volatile String activeSession, detail = "";
    private volatile boolean servicesReady;
    private volatile CompletableFuture<Void> settled = CompletableFuture.completedFuture(null);
    private volatile CompletableFuture<TaskIdentity> admissionDone =
            CompletableFuture.completedFuture(null);
    private volatile CompletableFuture<String> currentCompletion;
    private final AutoCloseable observation;
    private final p.studio.api.operation.OperationSubscription shutdownRegistration;

    public ProjectAgentConnection(
            AgentConnection agent,
            AutomationSession automation,
            Supplier<AgentIntegrationPreparation.Result> preparation,
            Executor executor) {
        this(agent, automation, preparation, preparation, executor);
    }

    public ProjectAgentConnection(
            AgentConnection agent,
            AutomationSession automation,
            Supplier<AgentIntegrationPreparation.Result> preparation,
            Supplier<AgentIntegrationPreparation.Result> repair,
            Executor executor) {
        this.agent = Objects.requireNonNull(agent);
        this.automation = Objects.requireNonNull(automation);
        this.preparation = Objects.requireNonNull(preparation);
        this.repair = Objects.requireNonNull(repair);
        this.executor = Objects.requireNonNull(executor);
        shutdownRegistration = automation.registerProjectShutdown(this::closeTransport);
        observation = agent.observe(s -> changed());
    }

    public boolean available() {
        return agent.available();
    }

    public boolean busy() {
        return occupied;
    }

    public boolean servicesReady() {
        return servicesReady;
    }

    public Status status() {
        var s = agent.status();
        return new Status(s.state(), detail.isBlank() ? s.detail() : detail);
    }

    private void changed() {
        for (var observer : observers)
            try {
                observer.accept(status());
            } catch (RuntimeException ignored) {
            }
    }

    public AutoCloseable observe(Consumer<Status> listener) {
        observers.add(listener);
        listener.accept(status());
        return () -> observers.remove(listener);
    }

    public void events(Consumer<Event> listener) {
        agent.events(listener);
    }

    public void permissions(Function<Permission, CompletionStage<String>> handler) {
        agent.permissions(handler);
    }

    public CompletionStage<Void> connect(AcpSettings settings) {
        return agent.connect(settings).thenCompose(v -> refreshPreparation(false));
    }

    private AgentIntegrationPreparation.Result readiness(boolean retry) {
        var result = (retry ? repair : preparation).get();
        if (!result.ready()) return result;
        var channel = automation.prepareIntegratedServices();
        return channel.success()
                ? result
                : new AgentIntegrationPreparation.Result(false, channel.diagnostic());
    }

    private CompletionStage<Void> refreshPreparation(boolean retry) {
        return CompletableFuture.supplyAsync(() -> readiness(retry), executor)
                .thenAccept(result -> {
                    servicesReady = result.ready();
                    detail = result.ready() ? "" : "Studio tools: " + result.message();
                    changed();
                });
    }

    public CompletionStage<Void> login() {
        return agent.login();
    }

    public CompletionStage<String> newSession() {
        return agent.newSession();
    }

    public Turn prompt(String session, String text) {
        var accepted = new CompletableFuture<Void>();
        var completion = new CompletableFuture<String>();
        final CompletableFuture<TaskIdentity> admissionSettled;
        final PromptDelivery delivery;
        synchronized (this) {
            if (occupied || closing) {
                var failure =
                        new IllegalStateException(
                                "Project AI activity is still active or finalizing");
                accepted.completeExceptionally(failure);
                completion.completeExceptionally(failure);
                return new Turn(accepted, completion);
            }
            occupied = true;
            cancelling = false;
            requiresAgentCleanup = false;
            activeSession = session;
            detail = "";
            settled = new CompletableFuture<>();
            currentCompletion = completion;
            admissionSettled = admissionDone = new CompletableFuture<>();
            delivery = currentDelivery = new PromptDelivery();
        }
        changed();
        CompletableFuture.supplyAsync(() -> readiness(false), executor)
                .thenCompose(ready -> {
                    servicesReady = ready.ready();
                    if (!ready.ready())
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(ready.message()));
                    if (cancelling || closing)
                        return CompletableFuture.failedFuture(
                                new CancellationException("Cancelled before admission"));
                    return automation.beginIntegratedActivity();
                })
                .whenComplete((admission, failure) -> {
                    if (failure != null || admission == null || !admission.success()) {
                        var rejected =
                                failure != null
                                        ? failure
                                        : new IllegalStateException(
                                                admission == null
                                                        ? "Project activity admission returned no result"
                                                        : admission.diagnostic());
                        admissionSettled.complete(null);
                        delivery.done.complete(false);
                        accepted.completeExceptionally(rejected);
                        releaseLocal(completion);
                        completion.completeExceptionally(rejected);
                        return;
                    }
                    admissionSettled.complete(admission.task());
                    try {
                        final Turn turn;
                        // Prompt and cancellation must be dispatched in order, even while ACP
                        // registers a turn.
                        // Neither the project authority nor this connection's state monitor is held
                        // across transport calls.
                        synchronized (transportDispatch) {
                            final boolean authorityClosed = automation.snapshot().closed();
                            synchronized (this) {
                                delivery.started =
                                        !authorityClosed
                                                && currentCompletion == completion
                                                && !cancelling
                                                && !closing;
                            }
                            turn = delivery.started ? agent.prompt(session, text) : null;
                        }
                        delivery.done.complete(turn != null);
                        if (turn == null) {
                            accepted.completeExceptionally(
                                    new CancellationException("Cancelled before delivery"));
                            finish("cancelled", null, completion);
                            return;
                        }
                        turn.accepted()
                                .whenComplete((ignored, error) -> {
                                    if (error == null) accepted.complete(null);
                                    else accepted.completeExceptionally(error);
                                });
                        turn.completion()
                                .whenComplete((reason, error) -> finish(reason, error, completion));
                    } catch (RuntimeException problem) {
                        requiresAgentCleanup = delivery.started;
                        delivery.done.complete(false);
                        accepted.completeExceptionally(problem);
                        finish(null, problem, completion);
                    }
                });
        return new Turn(accepted, completion);
    }

    private CompletionStage<ControlResult> finalizeActivity(
            CompletableFuture<String> completion, boolean cancel) {
        final CompletableFuture<TaskIdentity> admission;
        synchronized (this) {
            if (completion == null || currentCompletion != completion) {
                return CompletableFuture.completedFuture(
                        ControlResult.of(ControlResult.Status.RETURNED, ""));
            }
            admission = admissionDone;
        }
        return admission.thenCompose(activity ->
                activity == null
                        ? CompletableFuture.completedFuture(
                                ControlResult.of(ControlResult.Status.RETURNED, ""))
                        : automation.finishIntegratedActivity(activity, cancel));
    }

    private void finish(String reason, Throwable failure, CompletableFuture<String> completion) {
        final CompletableFuture<TaskIdentity> admission;
        synchronized (this) {
            if (currentCompletion != completion) return;
            admission = admissionDone;
            detail = "Finalizing project work";
        }
        changed();
        if (failure != null && agent.status().state() != State.READY) requiresAgentCleanup = true;
        admission
                .thenComposeAsync(
                        activity -> {
                            if (activity != null && (failure != null || cancelling))
                                automation.requestIntegratedCancellation(activity);
                            return requiresAgentCleanup
                                    ? agent.awaitQuiescence()
                                    : CompletableFuture.<Void>completedFuture(null);
                        },
                        executor)
                .thenCompose(ignored -> finalizeActivity(completion, cancelling || failure != null))
                .whenComplete((result, cleanupFailure) -> {
                    if (currentCompletion != completion) return;
                    if (cleanupFailure != null || result == null || !result.success()) {
                        detail =
                                "Project cleanup incomplete: "
                                        + (cleanupFailure != null
                                                ? Objects.toString(
                                                        cleanupFailure.getMessage(),
                                                        "cleanup failed")
                                                : result.diagnostic());
                        changed();
                        completion.completeExceptionally(
                                new IllegalStateException(detail, cleanupFailure));
                        // Keep occupied. Explicit recovery or close owns the remaining cleanup.
                    } else {
                        releaseLocal(completion);
                        if (failure == null) completion.complete(reason);
                        else completion.completeExceptionally(failure);
                    }
                });
    }

    private void releaseLocal(CompletableFuture<String> completion) {
        final CompletableFuture<Void> done;
        synchronized (this) {
            if (currentCompletion != completion) return;
            currentCompletion = null;
            currentDelivery = null;
            occupied = false;
            activeSession = null;
            detail = "";
            done = settled;
        }
        changed();
        done.complete(null);
    }

    public CompletionStage<Void> cancel(String session) {
        final CompletableFuture<String> completion;
        final CompletableFuture<TaskIdentity> admission;
        final CompletableFuture<Void> wait;
        final CompletableFuture<Boolean> delivered;
        synchronized (this) {
            if (!occupied || !Objects.equals(activeSession, session))
                return CompletableFuture.completedFuture(null);
            cancelling = true;
            detail = "Cancelling project work";
            completion = currentCompletion;
            admission = admissionDone;
            wait = settled;
            delivered = currentDelivery.done;
        }
        changed();
        var interruption =
                admission.thenAcceptAsync(
                        activity -> {
                            if (activity != null)
                                automation.requestIntegratedCancellation(activity);
                        },
                        executor);
        var cancelTransport =
                delivered.thenComposeAsync(
                        sent -> {
                            synchronized (transportDispatch) {
                                return sent && currentCompletion == completion
                                        ? agent.cancel(session)
                                        : CompletableFuture.<Void>completedFuture(null);
                            }
                        },
                        executor);
        return cancelTransport
                .thenCombine(interruption, (ignored, interrupted) -> (Void) null)
                .thenCompose(ignored -> wait);
    }

    public CompletionStage<Void> recoverActivity() {
        if (!occupied) return refreshPreparation(true);
        var completion = currentCompletion;
        if (completion != null && !completion.isDone())
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Cancel the active request before retrying cleanup"));
        return CompletableFuture.supplyAsync(
                        () ->
                                requiresAgentCleanup
                                        ? agent.awaitQuiescence()
                                        : CompletableFuture.<Void>completedFuture(null),
                        executor)
                .thenCompose(Function.identity())
                .thenCompose(v -> finalizeActivity(completion, true))
                .thenAccept(result -> {
                    if (!result.success())
                        throw new CompletionException(
                                new IllegalStateException(result.diagnostic()));
                    releaseLocal(completion);
                });
    }

    private CompletionStage<Void> closeTransport() {
        final CompletionStage<?> dispatched;
        synchronized (this) {
            closing = true;
            cancelling = true;
            dispatched =
                    currentDelivery != null && currentDelivery.started
                            ? currentDelivery.done
                            : CompletableFuture.completedFuture(null);
        }
        return dispatched.thenCompose(ignored -> {
            synchronized (transportDispatch) {
                return agent.closeAsync();
            }
        });
    }

    public CompletionStage<Void> closeAsync() {
        final CompletableFuture<String> completion;
        final CompletableFuture<TaskIdentity> admission;
        synchronized (this) {
            closing = true;
            cancelling = true;
            completion = currentCompletion;
            admission = admissionDone;
        }
        return closeTransport()
                .thenCompose(ignored -> admission)
                .thenComposeAsync(ignored -> finalizeActivity(completion, true), executor)
                .thenAccept(result -> {
                    if (!result.success())
                        throw new CompletionException(
                                new IllegalStateException(result.diagnostic()));
                    releaseLocal(completion);
                    if (completion != null) completion.complete("cancelled");
                })
                .whenComplete((ignored, failure) -> {
                    if (failure == null) {
                        shutdownRegistration.unsubscribe();
                        try {
                            observation.close();
                        } catch (Exception ignoredCloseFailure) {
                        }
                    } else closing = false;
                });
    }
}
