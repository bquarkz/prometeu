package p.studio.core.project;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import p.studio.api.automation.AutomationException;
import p.studio.api.automation.AutomationFailure;
import p.studio.api.automation.ManualLease;
import p.studio.api.automation.ProjectAccess;
import p.studio.api.operation.OperationSubscription;

/** Application-composed routing only; authority is owned by each project session. */
public final class ProjectAccessRegistry implements ProjectAccess {
    private record Entry(
            Supplier<ManualLease> authority,
            BooleanSupplier available,
            p.studio.api.automation.AutomationSession automation,
            p.studio.api.execution.ExecutionSession execution) {}

    private final Map<Path, Entry> projects = new HashMap<>();
    private final Map<Path, Supplier<Map<Path, String>>> sceneCaptures = new HashMap<>();

    public record Images(
            p.studio.api.assets.ImageLibrary library, p.studio.api.assets.ImageDrafts drafts) {}

    private final Map<Path, Images> images = new HashMap<>();
    private final ThreadLocal<Path> imageTaskRoot = new ThreadLocal<>();

    public OperationSubscription register(Path root, Supplier<ManualLease> authority) {
        return register(root, authority, () -> false);
    }

    public synchronized OperationSubscription register(
            Path root, Supplier<ManualLease> authority, BooleanSupplier available) {
        return register(root, authority, available, null);
    }

    public synchronized OperationSubscription register(
            Path root,
            Supplier<ManualLease> authority,
            BooleanSupplier available,
            p.studio.api.automation.AutomationSession automation) {
        return register(root, authority, available, automation, null);
    }

    public synchronized OperationSubscription register(
            Path root,
            Supplier<ManualLease> authority,
            BooleanSupplier available,
            p.studio.api.automation.AutomationSession automation,
            p.studio.api.execution.ExecutionSession execution) {
        Path key = canonical(root);
        var entry =
                new Entry(
                        java.util.Objects.requireNonNull(authority),
                        java.util.Objects.requireNonNull(available),
                        automation,
                        execution);
        if (projects.putIfAbsent(key, entry) != null)
            throw new IllegalStateException("Project already open: " + key);
        return () -> {
            synchronized (this) {
                if (projects.remove(key, entry)) {
                    images.remove(key);
                    sceneCaptures.remove(key);
                }
            }
        };
    }

    public synchronized void registerSceneCapture(Path root, Supplier<Map<Path, String>> capture) {
        var key = canonical(root);
        if (!projects.containsKey(key) || sceneCaptures.putIfAbsent(key, capture) != null)
            throw new IllegalStateException("Scene capture requires one registered project");
    }

    /** Returns null for a project without an editor document session. */
    public Map<Path, String> captureScenes(Path root) {
        Supplier<Map<Path, String>> capture;
        synchronized (this) {
            capture = sceneCaptures.get(canonical(root));
        }
        return capture == null ? null : Map.copyOf(capture.get());
    }

    public synchronized void registerImages(
            Path root,
            p.studio.api.assets.ImageLibrary library,
            p.studio.api.assets.ImageDrafts drafts) {
        Path key = canonical(root);
        if (!projects.containsKey(key)
                || images.putIfAbsent(key, new Images(library, drafts)) != null)
            throw new IllegalStateException("Image services require one registered project");
    }

    /** True only inside a currently admitted image task on this worker thread. */
    public boolean imageTaskAdmitted(Path path) {
        Path root = imageTaskRoot.get();
        return root != null && canonical(path).startsWith(root);
    }

    public <T> T runImageTask(Path root, String task, java.util.function.Function<Images, T> work) {
        Path key = requireOpenRoot(root);
        var session = requireAutomation(key);
        var current = session.snapshot();
        if (current.task() == null || !current.task().value().equals(task))
            throw new p.studio.api.automation.ControlDeniedException(
                    p.studio.api.automation.ControlResult.Status.INVALID_TASK);
        Images binding;
        synchronized (this) {
            binding = images.get(key);
        }
        if (binding == null) throw new IllegalStateException("Image services unavailable");
        var value = new java.util.concurrent.atomic.AtomicReference<T>();
        var handle =
                session.submit(
                        current.task(),
                        "Image authoring",
                        () -> {
                            imageTaskRoot.set(key);
                            try {
                                value.set(work.apply(binding));
                            } finally {
                                imageTaskRoot.remove();
                            }
                            return new p.studio.api.automation.AutomationOutcome(
                                    p.studio.api.automation.AutomationOutcome.Kind.SUCCEEDED,
                                    0,
                                    0,
                                    java.util.List.of(),
                                    null);
                        });
        boolean interrupted = false;
        try {
            var terminated = handle.termination().toCompletableFuture();
            while (true)
                try {
                    terminated.get();
                    break;
                } catch (InterruptedException stop) {
                    interrupted = true;
                    handle.cancel();
                }
            handle.completion().toCompletableFuture().join();
            if (value.get() == null)
                throw new java.util.concurrent.CancellationException(
                        "Image operation did not complete");
            return value.get();
        } catch (java.util.concurrent.ExecutionException
                | java.util.concurrent.CompletionException failure) {
            Throwable cause = failure.getCause();
            while (cause instanceof java.util.concurrent.CompletionException
                    && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof RuntimeException domain) throw domain;
            throw new IllegalStateException("Image operation failed", cause);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    public p.studio.api.execution.ExecutionSession requireExecution(Path root) {
        Path key = requireOpenRoot(root);
        synchronized (this) {
            var entry = projects.get(key);
            if (entry == null || entry.execution() == null)
                throw new AutomationException(
                        AutomationFailure.Code.PROJECT_NOT_OPEN,
                        "No open project execution session");
            return entry.execution();
        }
    }

    public p.studio.api.automation.AutomationSession requireAutomation(Path root) {
        return findAutomation(root)
                .orElseThrow(() ->
                        new AutomationException(
                                AutomationFailure.Code.PROJECT_NOT_OPEN,
                                "No open project automation session"));
    }

    /** Read-only project context can exist without an automation service in embedded consumers. */
    public java.util.Optional<p.studio.api.automation.AutomationSession> findAutomation(Path root) {
        Path key = requireOpenRoot(root);
        synchronized (this) {
            var entry = projects.get(key);
            return entry == null
                    ? java.util.Optional.empty()
                    : java.util.Optional.ofNullable(entry.automation());
        }
    }

    /** Exact root lookup, never focus-based or a descendant-path admission. No grant is needed. */
    public Path requireOpenRoot(Path root) {
        Path key = canonical(root);
        Entry entry;
        synchronized (this) {
            entry = projects.get(key);
        }
        // Never call session code while holding the routing lock.
        if (!root.isAbsolute() || entry == null || !entry.available().getAsBoolean())
            throw new AutomationException(
                    AutomationFailure.Code.PROJECT_NOT_OPEN,
                    "The explicit project root is not open");
        synchronized (this) {
            if (projects.get(key) != entry)
                throw new AutomationException(
                        AutomationFailure.Code.PROJECT_NOT_OPEN, "The project was closed");
        }
        return key;
    }

    @Override
    public ManualLease enterManual(Path path) {
        Supplier<ManualLease> authority;
        synchronized (this) {
            Path key = canonical(path);
            authority =
                    projects.entrySet().stream()
                            .filter(e -> key.startsWith(e.getKey()))
                            .max(java.util.Comparator.comparingInt(e -> e.getKey().getNameCount()))
                            .map(e -> e.getValue().authority())
                            .orElse(null);
        }
        // Project creation/setup before opening a session is still a manual workflow.
        return authority == null ? () -> {} : authority.get();
    }

    @Override
    public ManualLease enterExecution(Path path) {
        java.util.Optional<p.studio.api.automation.AutomationSession> automation;
        try {
            automation = findAutomation(path);
        } catch (AutomationException unavailable) {
            if (unavailable.failure().code() != AutomationFailure.Code.PROJECT_NOT_OPEN)
                throw unavailable;
            return enterManual(path);
        }
        if (automation.isEmpty()) return enterManual(path);
        var session = automation.get();
        if (session instanceof p.studio.api.automation.ExecutionAuthority owner)
            return owner.enterExecution();
        synchronized (session) {
            if (session.snapshot().manualOperations() != 0 || session.runtimeAttached())
                throw new p.studio.api.automation.ControlDeniedException(
                        p.studio.api.automation.ControlResult.Status.BUSY);
            return enterManual(path);
        }
    }

    @Override
    public <T> T prepareExecution(Path path, java.util.function.Supplier<T> work) {
        java.util.Optional<p.studio.api.automation.AutomationSession> automation;
        try {
            automation = findAutomation(path);
        } catch (AutomationException failure) {
            if (failure.failure().code() != AutomationFailure.Code.PROJECT_NOT_OPEN) throw failure;
            return work.get();
        }
        if (automation.orElse(null) instanceof p.studio.api.automation.ExecutionAuthority owner)
            return owner.prepareExecution(work);
        return work.get();
    }

    @Override
    public <T> p.studio.api.operation.OperationHandle<T> submitManual(
            Path path,
            p.studio.api.operation.OperationExecutor executor,
            String summary,
            java.util.concurrent.Callable<T> work) {
        p.studio.api.automation.ExecutionAuthority owner = null;
        try {
            if (findAutomation(path).orElse(null)
                    instanceof p.studio.api.automation.ExecutionAuthority found) owner = found;
        } catch (AutomationException failure) {
            if (failure.failure().code() != AutomationFailure.Code.PROJECT_NOT_OPEN) throw failure;
        }
        var preparationOwner = owner;
        java.util.concurrent.Callable<T> admitted =
                owner != null && owner.preparingExecution()
                        ? () -> preparationOwner.callExecutionPreparation(work)
                        : work;
        return ProjectAccess.super.submitManual(path, executor, summary, admitted);
    }

    private static Path canonical(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        try {
            return normalized.toRealPath();
        } catch (IOException ignored) {
            Path parent = normalized.getParent();
            return parent == null
                    ? normalized
                    : canonical(parent).resolve(normalized.getFileName());
        }
    }
}
