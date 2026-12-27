package p.studio.core.execution;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;

/** Watches consumed dependency bytes for live breakpoint reconciliation. */
final class DependencyBreakpointObservation implements AutoCloseable {
    private final java.util.concurrent.ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("debug-dependency-observation").factory());
    private List<Optional<String>> previous;

    DependencyBreakpointObservation(
            Path root,
            List<ExecutionSources.Source> sources,
            Set<CodeDocumentRef> references,
            Runnable changed) {
        executor.scheduleWithFixedDelay(
                () -> {
                    try {
                        var revisions = new ArrayList<Optional<String>>(sources.size());
                        for (var source : sources) {
                            if (executor.isShutdown()) return;
                            boolean matches =
                                    references.stream()
                                            .anyMatch(reference ->
                                                    BreakpointBinder.matches(
                                                            root, reference, source));
                            revisions.add(
                                    matches
                                            ? BreakpointBinder.dependencyRevision(
                                                    source, executor::isShutdown)
                                            : Optional.empty());
                        }
                        if (!executor.isShutdown() && !revisions.equals(previous)) {
                            previous = revisions;
                            changed.run();
                        }
                    } catch (CancellationException closed) {
                        // Closing the watch invalidates the in-progress scan.
                    }
                },
                0,
                2,
                TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
