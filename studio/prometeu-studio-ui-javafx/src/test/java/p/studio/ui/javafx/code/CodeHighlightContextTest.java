package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import p.studio.api.session.*;

class CodeHighlightContextTest {
    @Test
    void acceptsConcurrentSnapshotsAndRejectsInvalidatedSnapshots() throws Exception {
        var service = new FakeContext();
        var changes = new AtomicInteger();
        var bridge = new CodeHighlightContext(service, changes::incrementAndGet);
        var first = bridge.capture(service.document, () -> false).orElseThrow();
        assertTrue(bridge.isCurrent(first));
        assertTrue(bridge.view(first).isPresent());
        assertEquals(List.of("nested"), first.document().modulePath());
        var second = bridge.capture(service.document, () -> false).orElseThrow();
        assertTrue(bridge.isCurrent(first));
        assertTrue(bridge.isCurrent(second));
        var generation = bridge.generation();
        assertTrue(bridge.isGenerationCurrent(generation));
        service.changed.run();
        assertFalse(bridge.isGenerationCurrent(generation));
        assertEquals(1, changes.get());
        assertFalse(bridge.isCurrent(first));
        assertTrue(bridge.view(first).isEmpty());
        assertTrue(bridge.projectInputs(first).isEmpty());
        assertFalse(bridge.isCurrent(second));
        assertTrue(bridge.dependenciesCurrent(first));
        service.dependenciesValid = false;
        assertFalse(bridge.dependenciesCurrent(first));
        service.dependenciesValid = true;
        var third = bridge.capture(service.document, () -> false).orElseThrow();
        service.valid = false;
        assertFalse(bridge.isCurrent(third));
        bridge.close();
        assertTrue(service.unsubscribed);
        assertFalse(bridge.isCurrent(third));
    }

    @Test
    void generationGuardPublishesBeforeAConcurrentInvalidationOrRejectsIt() throws Exception {
        var service = new FakeContext();
        var bridge = new CodeHighlightContext(service, () -> {});
        var workers = Executors.newFixedThreadPool(2);
        var entered = new CountDownLatch(1);
        var invalidationStarted = new CountDownLatch(1);
        try {
            long generation = bridge.generation();
            var publication =
                    workers.submit(() ->
                            bridge.runIfGenerationCurrent(
                                    generation,
                                    () -> {
                                        entered.countDown();
                                        try {
                                            if (!invalidationStarted.await(5, TimeUnit.SECONDS))
                                                throw new AssertionError(
                                                        "invalidation did not start");
                                        } catch (InterruptedException interrupted) {
                                            Thread.currentThread().interrupt();
                                            throw new AssertionError(interrupted);
                                        }
                                        assertTrue(bridge.isGenerationCurrent(generation));
                                    }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var invalidation =
                    workers.submit(() -> {
                        invalidationStarted.countDown();
                        service.changed.run();
                    });
            assertTrue(publication.get(5, TimeUnit.SECONDS));
            invalidation.get(5, TimeUnit.SECONDS);
            assertFalse(bridge.runIfGenerationCurrent(generation, () -> fail("stale publication")));
        } finally {
            workers.shutdownNow();
            bridge.close();
        }
    }

    private static final class FakeContext implements ProjectHighlightContext {
        final ProjectDocuments.Document document =
                new ProjectDocuments.Document(
                        "id", "main.pbs", "pbs", null, 0, "text", false, true);
        final ProjectHighlightSource source =
                new ProjectHighlightSource(
                        Path.of("main.pbs"),
                        "text",
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        "project",
                        List.of("nested"),
                        ProjectHighlightSourceRole.SOURCE);
        Runnable changed;
        boolean valid = true;
        boolean dependenciesValid = true;
        boolean unsubscribed;

        public Optional<ProjectHighlightView> capture(
                ProjectDocuments.Document target, BooleanSupplier cancelled) {
            return Optional.of(
                    new ProjectHighlightView() {
                        public ProjectDocuments.Document target() {
                            return target;
                        }

                        public ProjectHighlightSource targetSource() {
                            return source;
                        }

                        public List<ProjectHighlightSource> sources() {
                            return List.of(source);
                        }
                    });
        }

        public boolean isCurrent(ProjectHighlightView view) {
            return valid;
        }

        public boolean dependenciesCurrent(ProjectHighlightView view) {
            return dependenciesValid;
        }

        public AutoCloseable observe(Runnable changed) {
            this.changed = changed;
            return () -> unsubscribed = true;
        }

        public void close() {}
    }
}
