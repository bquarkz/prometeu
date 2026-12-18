package p.studio.ui.javafx.window;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;

class ProjectOpeningTest {
    static final Path ROOT = Path.of("/tmp/loading-fixture");
    static final ProjectReference REF =
            new ProjectReference("Fixture", "1.0", "pbs", 1, ProjectTarget.Game, ROOT);

    static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean reject;

        public void execute(Runnable task) {
            if (reject) throw new RejectedExecutionException("executor unavailable");
            tasks.add(task);
        }

        void next() {
            tasks.remove().run();
        }

        void drain() {
            while (!tasks.isEmpty()) next();
        }
    }

    static final class Clock implements ProjectOpening.Timer {
        long now;
        final List<Job> jobs = new ArrayList<>();

        static final class Job {
            long deadline;
            Runnable action;
            boolean cancelled;
        }

        public Runnable after(long nanos, Runnable action) {
            var job = new Job();
            job.deadline = now + nanos;
            job.action = action;
            jobs.add(job);
            return () -> job.cancelled = true;
        }

        void advance(long millis) {
            now += millis * 1_000_000;
            for (var job : List.copyOf(jobs))
                if (!job.cancelled && job.deadline <= now) {
                    job.cancelled = true;
                    job.action.run();
                }
        }
    }

    static final class Fixture implements ProjectOpening.View {
        final Queue worker = new Queue();
        final Clock clock = new Clock();
        final List<ProjectOpening.Phase> phases = new ArrayList<>();
        final ProjectOpening opening;
        String failAt = "";
        int opened, closed, presented, prepared, failed;
        boolean cleanupRequired, closeFails;
        Throwable lastFailure;

        Fixture() {
            ProjectCatalog catalog =
                    new ProjectCatalog() {
                        public Path projectsRoot() {
                            return ROOT;
                        }

                        public Optional<Path> existingProjectsRoot() {
                            return Optional.of(ROOT);
                        }

                        public List<ProjectReference> listProjects() {
                            return List.of(REF);
                        }

                        public ProjectReference openProject(Path path) {
                            fail("catalog");
                            return REF;
                        }

                        public ProjectReference openProjectManifest(Path path) {
                            return openProject(path);
                        }

                        public ProjectReference createProject(ProjectCreationRequest request) {
                            throw new AssertionError("not a creation");
                        }
                    };
            KnownProjects known =
                    new KnownProjects() {
                        public List<ProjectReference> listKnownProjects() {
                            return List.of(REF);
                        }

                        public void remember(ProjectReference ref) {
                            fail("remember");
                        }

                        public void forget(ProjectReference ref) {}
                    };
            ProjectSessionFactory sessions =
                    new ProjectSessionFactory() {
                        public ProjectSession open(ProjectReference ref) {
                            throw new AssertionError("must use Play slice");
                        }

                        public ProjectSession openForPlay(ProjectReference ref) {
                            fail("session");
                            opened++;
                            return (ProjectSession)
                                    Proxy.newProxyInstance(
                                            getClass().getClassLoader(),
                                            new Class[] {ProjectSession.class},
                                            (proxy, method, args) -> {
                                                if (method.getName().equals("close")) {
                                                    if (closeFails)
                                                        throw new IllegalStateException(
                                                                "cleanup refused");
                                                    closed++;
                                                    return null;
                                                }
                                                if (method.getName().equals("projectReference"))
                                                    return REF;
                                                throw new AssertionError(method.getName());
                                            });
                        }
                    };
            WindowStateStore windows =
                    new WindowStateStore() {
                        public Optional<WindowGeometry> load(ProjectReference ref) {
                            fail("geometry");
                            return Optional.empty();
                        }

                        public void save(ProjectReference ref, WindowGeometry geometry) {}
                    };
            opening =
                    new ProjectOpening(
                            catalog,
                            known,
                            sessions,
                            windows,
                            worker,
                            Runnable::run,
                            () -> clock.now,
                            clock,
                            this);
        }

        void fail(String stage) {
            if (failAt.equals(stage)) throw new IllegalStateException(stage + " failed");
        }

        public void phase(ProjectOpening.Phase phase) {
            phases.add(phase);
        }

        public void prepare(ProjectSession session, WindowGeometry geometry) {
            fail("view");
            prepared++;
        }

        public void present() {
            fail("present");
            presented++;
        }

        public void discard() {}

        public void failed(Throwable failure, boolean cleanupRequired) {
            failed++;
            lastFailure = failure;
            this.cleanupRequired = cleanupRequired;
        }
    }

    @Test
    void fastOpeningWaitsOnlyRemainderAndPublishesRealPhases() {
        var f = new Fixture();
        f.opening.start(ROOT);
        f.worker.drain();
        assertEquals(1, f.prepared);
        assertEquals(0, f.presented);
        assertTrue(f.opening.busy());
        assertEquals(
                List.of(
                        ProjectOpening.Phase.VALIDATING,
                        ProjectOpening.Phase.SESSION,
                        ProjectOpening.Phase.CATALOG,
                        ProjectOpening.Phase.VIEW,
                        ProjectOpening.Phase.READY),
                f.phases);
        f.clock.advance(999);
        assertEquals(0, f.presented);
        f.clock.advance(1);
        assertEquals(1, f.presented);
        assertEquals(0, f.closed);
        assertFalse(f.opening.busy());
    }

    @Test
    void slowOpeningHasNoExtraSecond() {
        var f = new Fixture();
        f.opening.start(ROOT);
        f.clock.advance(1500);
        f.worker.drain();
        assertEquals(1, f.presented);
        assertTrue(f.clock.jobs.isEmpty());
    }

    @Test
    void cancellationOwnsLateSessionAndDoesNotWaitForVisualMinimum() {
        var f = new Fixture();
        f.opening.start(ROOT);
        f.worker.next(); // session acquisition is queued
        var stopped = f.opening.cancel().toCompletableFuture();
        assertFalse(stopped.isDone());
        f.worker.drain();
        assertTrue(stopped.isDone());
        assertEquals(1, f.opened);
        assertEquals(1, f.closed);
        f.clock.advance(2000);
        assertEquals(0, f.presented);
        assertFalse(f.opening.busy());
    }

    @Test
    void cancellationDuringMinimumClosesPendingSessionAndInvalidatesTimer() {
        var f = new Fixture();
        f.opening.start(ROOT);
        f.worker.drain();
        var stopped = f.opening.cancel().toCompletableFuture();
        f.worker.drain();
        assertTrue(stopped.isDone());
        assertEquals(1, f.closed);
        f.clock.advance(2000);
        assertEquals(0, f.presented);
        assertEquals(0, f.failed);
    }

    @Test
    void cancellationWaitsForInFlightCatalogBeforeCleanup() {
        var f = new Fixture();
        f.opening.start(ROOT);
        f.worker.next();
        f.worker.next();
        var stopped = f.opening.cancel().toCompletableFuture();
        assertFalse(stopped.isDone());
        f.worker.drain();
        assertTrue(stopped.isDone());
        assertEquals(1, f.closed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"catalog", "session", "remember", "geometry", "view", "present"})
    void everyFailureReturnsAfterCleanupAndMinimum(String stage) {
        var f = new Fixture();
        f.failAt = stage;
        f.opening.start(ROOT);
        f.worker.drain();
        f.clock.advance(1000);
        f.worker.drain();
        assertEquals(1, f.failed);
        assertFalse(f.cleanupRequired);
        assertFalse(f.opening.busy());
        assertEquals(f.opened, f.closed);
        assertEquals(0, f.presented);
        assertEquals(stage + " failed", f.lastFailure.getMessage());
        f.failAt = "";
        f.opening.start(ROOT);
        f.worker.drain();
        f.clock.advance(1000);
        assertEquals(1, f.presented);
    }

    @Test
    void failedCleanupRetainsOwnershipAndCanBeRetried() {
        var f = new Fixture();
        f.failAt = "view";
        f.closeFails = true;
        f.opening.start(ROOT);
        f.worker.drain();
        assertEquals(0, f.failed);
        f.clock.advance(1000);
        assertTrue(f.opening.cleanupRequired());
        assertTrue(f.cleanupRequired);
        assertThrows(IllegalStateException.class, () -> f.opening.start(ROOT));
        assertEquals("view failed", f.lastFailure.getMessage());
        assertEquals("cleanup refused", f.lastFailure.getSuppressed()[0].getMessage());
        f.closeFails = false;
        f.opening.retryCleanup();
        f.worker.drain();
        f.clock.advance(1000);
        assertEquals(1, f.closed);
        assertFalse(f.opening.busy());
        assertFalse(f.cleanupRequired);
    }

    @Test
    void rejectedExecutorBeforeSessionDoesNotRequireCleanupExecutor() {
        var f = new Fixture();
        f.worker.reject = true;
        f.opening.start(ROOT);
        f.clock.advance(1000);
        assertEquals(1, f.failed);
        assertFalse(f.opening.busy());
        assertFalse(f.cleanupRequired);
    }

    @Test
    void abortingFailedOpeningDuringMinimumDoesNotWaitOrPublishFailure() {
        var f = new Fixture();
        f.failAt = "catalog";
        f.opening.start(ROOT);
        f.worker.drain();
        assertTrue(f.opening.abort().toCompletableFuture().isDone());
        f.clock.advance(1000);
        assertEquals(0, f.failed);
        f.failAt = "";
        f.opening.start(ROOT);
        f.worker.drain();
        f.clock.advance(1000);
        assertEquals(1, f.presented);
    }
}
