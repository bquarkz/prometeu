package p.packer.services;

import java.io.Closeable;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import p.packer.messages.PackerProjectContext;

public final class PackerProjectWriteCoordinator implements Closeable {
    private final ConcurrentMap<ProjectKey, ExecutorService> executors = new ConcurrentHashMap<>();
    private final AtomicInteger nextThreadId = new AtomicInteger(1);
    private final ThreadLocal<java.util.Set<Path>> active =
            ThreadLocal.withInitial(java.util.HashSet::new);

    public <T> Future<T> submit(PackerProjectContext project, Callable<T> task) {
        final PackerProjectContext safeProject = Objects.requireNonNull(project, "project");
        final Callable<T> safeTask = Objects.requireNonNull(task, "task");
        return executorFor(safeProject).submit(() -> guarded(safeProject, safeTask));
    }

    public <T> T execute(PackerProjectContext project, Callable<T> task) {
        Path root = project.rootPath().toAbsolutePath().normalize();
        if (active.get().contains(root)) {
            try {
                return task.call();
            } catch (RuntimeException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }
        var worker = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        Future<T> future =
                submit(
                        project,
                        () -> {
                            worker.set(Thread.currentThread());
                            if (interrupted.get()) Thread.currentThread().interrupt();
                            return task.call();
                        });
        boolean restore = false;
        try {
            while (true)
                try {
                    return future.get();
                } catch (InterruptedException interruption) {
                    restore = true;
                    interrupted.set(true);
                    Thread thread = worker.get();
                    if (thread != null) thread.interrupt();
                }
        } catch (ExecutionException exception) {
            final Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(
                    "Write execution failed for project: " + project.projectId(), cause);
        } finally {
            if (restore) Thread.currentThread().interrupt();
        }
    }

    private <T> T guarded(PackerProjectContext project, Callable<T> work) throws Exception {
        Path root = project.rootPath().toAbsolutePath().normalize();
        if (active.get().contains(root)) return work.call();
        active.get().add(root);
        try {
            return PackerFilePublication.guarded(root, work);
        } finally {
            active.get().remove(root);
            Thread.interrupted();
        }
    }

    @Override
    public void close() {
        executors
                .values()
                .forEach(executor -> {
                    executor.shutdownNow();
                    try {
                        executor.awaitTermination(5, TimeUnit.SECONDS);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                });
        executors.clear();
    }

    private ExecutorService executorFor(PackerProjectContext project) {
        final ProjectKey key = ProjectKey.from(project);
        return executors.computeIfAbsent(
                key,
                ignored ->
                        new ThreadPoolExecutor(
                                1,
                                1,
                                0L,
                                TimeUnit.MILLISECONDS,
                                new LinkedBlockingQueue<>(),
                                runnable -> {
                                    final Thread thread =
                                            new Thread(
                                                    runnable,
                                                    "packer-write-"
                                                            + project.projectId()
                                                            + "-"
                                                            + nextThreadId.getAndIncrement());
                                    thread.setDaemon(true);
                                    return thread;
                                }));
    }

    private record ProjectKey(String projectId, Path rootPath) {

        private static ProjectKey from(PackerProjectContext project) {
            return new ProjectKey(
                    Objects.requireNonNull(project.projectId(), "projectId"),
                    Objects.requireNonNull(project.rootPath(), "rootPath")
                            .toAbsolutePath()
                            .normalize());
        }
    }
}
