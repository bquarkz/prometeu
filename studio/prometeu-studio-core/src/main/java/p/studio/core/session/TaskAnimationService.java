package p.studio.core.session;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import p.studio.api.assets.animation.*;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.core.assets.AnimationOperations;
import p.studio.core.project.ProjectAccessRegistry;

/** Existing task lifecycle owns admission, cancellation and atomic publication. */
public final class TaskAnimationService implements AnimationTasks {
    private final ProjectAccessRegistry projects;
    private final ProjectCatalog catalog;
    private final AnimationOperations service;

    public TaskAnimationService(
            ProjectAccessRegistry projects, ProjectCatalog catalog, AnimationOperations service) {
        this.projects = projects;
        this.catalog = catalog;
        this.service = service;
    }

    @Override
    public AnimationService.Response execute(
            Path root, String id, Function<ProjectReference, AnimationService.Request> factory) {
        var session = projects.requireAutomation(root);
        var task = requireTask(session, id);
        var result = new AtomicReference<AnimationService.Response>();
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var handle =
                session.submit(
                        task,
                        "Animation authoring",
                        () -> {
                            requireTask(session, id);
                            var request = factory.apply(catalog.openProject(root));
                            if (!request.project().rootPath().equals(task.projectRoot()))
                                throw new AutomationException(
                                        AutomationFailure.Code.OUTSIDE_PROJECT_SCOPE,
                                        "Animation request changed project scope");
                            Thread owner = Thread.currentThread();
                            Runnable admitted =
                                    () -> {
                                        requireTask(session, id);
                                        if (cancelled.get() || owner.isInterrupted())
                                            throw new CancellationException();
                                    };
                            try {
                                result.set(
                                        service.execute(
                                                request,
                                                admitted,
                                                work -> {
                                                    synchronized (session) {
                                                        admitted.run();
                                                        work.run();
                                                    }
                                                }));
                            } finally {
                                if (owner.isInterrupted()) cancelled.set(true);
                            }
                            return new AutomationOutcome(
                                    AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null);
                        });
        var cancellation =
                handle.subscribe(snapshot -> {
                    if (snapshot.state() == p.studio.api.operation.OperationState.CANCELLED)
                        cancelled.set(true);
                });
        try {
            handle.completion()
                    .handle((value, error) -> null)
                    .thenCompose(ignored -> handle.termination())
                    .toCompletableFuture()
                    .get(12, TimeUnit.SECONDS);
            handle.completion().toCompletableFuture().get();
            requireTask(session, id);
            return Objects.requireNonNull(result.get());
        } catch (ExecutionException error) {
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            throw new AutomationException(
                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE, "Animation operation failed");
        } catch (InterruptedException error) {
            handle.cancel();
            Thread.currentThread().interrupt();
            throw new AutomationException(
                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                    "Animation operation interrupted");
        } catch (TimeoutException | CancellationException error) {
            cancelled.set(true);
            handle.cancel();
            throw new AutomationException(
                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                    "Animation operation cancelled or timed out");
        } finally {
            cancellation.unsubscribe();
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
