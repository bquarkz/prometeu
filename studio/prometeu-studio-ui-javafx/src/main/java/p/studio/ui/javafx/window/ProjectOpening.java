package p.studio.ui.javafx.window;

import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.function.*;
import p.studio.api.preferences.WindowGeometry;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.*;
import p.studio.api.session.*;

/** One owned opening attempt. All state and listeners run on the supplied UI executor. */
final class ProjectOpening {
    enum Phase {
        VALIDATING,
        SESSION,
        CATALOG,
        VIEW,
        READY,
        CLEANUP
    }

    interface Timer {
        Runnable after(long nanos, Runnable action);
    }

    interface View {
        void phase(Phase phase);

        default void resolved(ProjectReference reference) {}

        void prepare(ProjectSession session, WindowGeometry geometry);

        void present();

        void discard();

        void failed(Throwable failure, boolean cleanupRequired);
    }

    private static final long MINIMUM_NANOS = 1_000_000_000L;
    private final ProjectCatalog catalog;
    private final KnownProjects known;
    private final ProjectSessionFactory sessions;
    private final WindowStateStore windows;
    private final Executor worker, ui;
    private final LongSupplier clock;
    private final Timer timer;
    private final View view;
    private Attempt active;
    private boolean closed;

    private static final class Attempt {
        final long started;
        final CompletableFuture<Void> settled = new CompletableFuture<>();
        ProjectSession pending;
        Throwable failure;
        boolean cancelled, cleaning, cleanupRequired, inFlight;
        Runnable cancelTimer = () -> {};

        Attempt(long started) {
            this.started = started;
        }
    }

    ProjectOpening(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectSessionFactory sessions,
            WindowStateStore windows,
            Executor worker,
            Executor ui,
            LongSupplier clock,
            Timer timer,
            View view) {
        this.catalog = catalog;
        this.known = known;
        this.sessions = sessions;
        this.windows = windows;
        this.worker = worker;
        this.ui = ui;
        this.clock = clock;
        this.timer = timer;
        this.view = view;
    }

    boolean busy() {
        return active != null;
    }

    boolean cleanupRequired() {
        return active != null && active.cleanupRequired;
    }

    void start(Path path) {
        if (closed || active != null)
            throw new IllegalStateException("A project opening is already active or closing");
        var attempt = new Attempt(clock.getAsLong());
        active = attempt;
        step(
                attempt,
                Phase.VALIDATING,
                () -> catalog.openProject(path),
                reference -> {
                    view.resolved(reference);
                    step(
                            attempt,
                            Phase.SESSION,
                            () -> sessions.openForPlay(reference),
                            session -> {
                                attempt.pending = session;
                                if (attempt.cancelled) {
                                    cleanup(attempt);
                                    return;
                                }
                                step(
                                        attempt,
                                        Phase.CATALOG,
                                        () -> {
                                            known.remember(reference);
                                            return windows.load(reference).orElse(null);
                                        },
                                        geometry -> {
                                            try {
                                                view.phase(Phase.VIEW);
                                                view.prepare(session, geometry);
                                                view.phase(Phase.READY);
                                                afterMinimum(
                                                        attempt,
                                                        () -> {
                                                            if (attempt.cancelled) {
                                                                cleanup(attempt);
                                                                return;
                                                            }
                                                            try {
                                                                view.present();
                                                                attempt.pending = null;
                                                                active = null;
                                                                attempt.settled.complete(null);
                                                            } catch (RuntimeException failure) {
                                                                fail(attempt, failure);
                                                            }
                                                        });
                                            } catch (RuntimeException failure) {
                                                fail(attempt, failure);
                                            }
                                        });
                            });
                });
    }

    private <T> void step(Attempt attempt, Phase phase, Supplier<T> work, Consumer<T> next) {
        if (attempt.cancelled) {
            cleanup(attempt);
            return;
        }
        try {
            view.phase(phase);
            attempt.inFlight = true;
            CompletableFuture.supplyAsync(work, worker)
                    .whenComplete((value, failure) ->
                            ui.execute(() -> {
                                attempt.inFlight = false;
                                // In particular, a late session result must become owned before
                                // checking cancellation.
                                if (value instanceof ProjectSession session)
                                    attempt.pending = session;
                                if (failure != null) {
                                    fail(attempt, unwrap(failure));
                                    return;
                                }
                                if (attempt.cancelled) {
                                    cleanup(attempt);
                                    return;
                                }
                                try {
                                    next.accept(value);
                                } catch (RuntimeException error) {
                                    fail(attempt, error);
                                }
                            }));
        } catch (RuntimeException failure) {
            attempt.inFlight = false;
            fail(attempt, failure);
        }
    }

    private void afterMinimum(Attempt attempt, Runnable action) {
        long remaining = MINIMUM_NANOS - (clock.getAsLong() - attempt.started);
        if (remaining <= 0) action.run();
        else
            attempt.cancelTimer =
                    timer.after(
                            remaining,
                            () -> {
                                attempt.cancelTimer = () -> {};
                                if (active == attempt) action.run();
                            });
    }

    private void fail(Attempt attempt, Throwable failure) {
        if (attempt.failure == null) attempt.failure = failure;
        else if (attempt.failure != failure) attempt.failure.addSuppressed(failure);
        attempt.cancelTimer.run();
        cleanup(attempt);
    }

    private void cleanup(Attempt attempt) {
        if (attempt.cleaning) return;
        attempt.cleaning = true;
        try {
            view.discard();
        } catch (RuntimeException failure) {
            if (attempt.failure == null) attempt.failure = failure;
            else attempt.failure.addSuppressed(failure);
        }
        ProjectSession pending = attempt.pending;
        if (pending == null) {
            cleanupDone(attempt);
            return;
        }
        try {
            CompletableFuture.runAsync(pending::close, worker)
                    .whenComplete((ignored, failure) ->
                            ui.execute(() -> {
                                attempt.cleaning = false;
                                if (failure != null) {
                                    cleanupFailed(attempt, unwrap(failure));
                                    return;
                                }
                                cleanupDone(attempt);
                            }));
        } catch (RuntimeException failure) {
            attempt.cleaning = false;
            cleanupFailed(attempt, failure);
        }
    }

    private void cleanupDone(Attempt attempt) {
        attempt.cleaning = false;
        attempt.pending = null;
        attempt.cleanupRequired = false;
        Runnable finish =
                () -> {
                    active = null;
                    if (!attempt.cancelled) view.failed(attempt.failure, false);
                    attempt.settled.complete(null);
                };
        if (attempt.cancelled) finish.run();
        else afterMinimum(attempt, finish);
    }

    private void cleanupFailed(Attempt attempt, Throwable failure) {
        attempt.cleanupRequired = true;
        if (attempt.failure == null) attempt.failure = failure;
        else if (attempt.failure != failure) attempt.failure.addSuppressed(failure);
        Runnable report = () -> view.failed(attempt.failure, true);
        if (attempt.cancelled) report.run();
        else afterMinimum(attempt, report);
    }

    /**
     * A failed cleanup retains ownership. The human can retry cleanup without starting another
     * open.
     */
    void retryCleanup() {
        if (cleanupRequired()) cleanup(active);
    }

    CompletionStage<Void> cancel() {
        closed = true;
        return abort();
    }

    CompletionStage<Void> abort() {
        if (active == null) return CompletableFuture.completedFuture(null);
        Attempt attempt = active;
        attempt.cancelled = true;
        attempt.cancelTimer.run();
        // If waiting for the minimum, all worker steps have already finished.
        if (!attempt.inFlight && !attempt.cleaning) cleanup(attempt);
        return attempt.settled;
    }

    static Throwable unwrap(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }
}
