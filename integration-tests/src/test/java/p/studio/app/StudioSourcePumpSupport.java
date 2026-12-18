package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.input.*;
import org.junit.jupiter.api.*;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.window.*;

class StudioSourcePumpSupport extends StudioDesktopWindowSupport {
    private final Path temporary;

    StudioSourcePumpSupport(Path temporary) {
        this.temporary = temporary;
    }

    SourcePumpFixture sourcePumpFixture(ControlledSourceReader reader) throws Exception {
        return sourcePumpFixture(reader, ref -> new ProjectFileTree(ref.rootPath())::scan);
    }

    SourcePumpFixture sourcePumpFixture(
            ControlledSourceReader reader, Function<ProjectReference, ProjectFiles> files)
            throws Exception {
        return sourcePumpFixture(reader, files, ProjectLanguageService.unavailable());
    }

    SourcePumpFixture sourcePumpFixture(
            ControlledSourceReader reader,
            Function<ProjectReference, ProjectFiles> files,
            ProjectLanguageService language)
            throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Read pump first",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var second =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Read pump second",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        for (int i = 0; i <= 9; i++) {
            Files.writeString(first.rootPath().resolve("queue-0" + i + ".txt"), "reader fixture");
        }
        Files.writeString(second.rootPath().resolve("second.txt"), "second project");
        var source = new ProjectSolution.Source("admitted-source", "queue-00.txt", "queue-00.txt");
        var groups =
                List.of(
                        new ProjectSolution.Group(
                                "one",
                                Optional.empty(),
                                "Placement one",
                                ProjectSolution.GroupKind.UNIT),
                        new ProjectSolution.Group(
                                "two",
                                Optional.empty(),
                                "Placement two",
                                ProjectSolution.GroupKind.UNIT));
        var occurrences =
                groups.stream()
                        .map(group ->
                                new ProjectSolution.Occurrence(
                                        Optional.of(group.id()), source, List.of()))
                        .toList();
        var snapshot =
                new ProjectSolution.Snapshot(
                        Optional.empty(),
                        "Read pump first",
                        ProjectSolution.State.COMPLETE,
                        List.of(),
                        groups,
                        occurrences,
                        List.of(),
                        Optional.empty());
        var h =
                harness(
                        catalog,
                        known,
                        setups,
                        windows,
                        noRuntimeSettings(),
                        null,
                        ref -> Optional.of(files.apply(ref)),
                        ref ->
                                ref.rootPath().equals(first.rootPath())
                                        ? Optional.of(cancelled -> snapshot)
                                        : Optional.empty(),
                        ref -> Optional.empty(),
                        ref -> Optional.of(reader),
                        reader.executor,
                        language);
        return new SourcePumpFixture(h, first, second, reader);
    }

    record SourcePumpFixture(
            Harness harness,
            ProjectReference first,
            ProjectReference second,
            ControlledSourceReader reader)
            implements AutoCloseable {
        @Override
        public void close() throws Exception {
            reader.holds.forEach(hold -> hold.release.countDown());
            harness.close();
        }
    }

    static final class ControlledSourceReader implements ProjectSourceReader {
        final List<Request> requests = new CopyOnWriteArrayList<>();
        String languageId = "text";
        final List<HeldSourceRead> holds = new ArrayList<>();
        final AtomicReference<HeldSourceRead> nextHold = new AtomicReference<>();
        final AtomicReference<String> firstDocumentText = new AtomicReference<>("first version\n");
        final ThreadLocal<HeldSourceRead> heldReadOnWorker = new ThreadLocal<>();
        final ExecutorService executor =
                new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()) {
                    @Override
                    protected void afterExecute(Runnable command, Throwable error) {
                        var held = heldReadOnWorker.get();
                        if (held != null) {
                            heldReadOnWorker.remove();
                            // The coordinator posts its FX completion before this executor task
                            // returns.
                            held.completionPosted.countDown();
                        }
                    }
                };

        HeldSourceRead holdNext() {
            var hold = new HeldSourceRead();
            assertTrue(nextHold.compareAndSet(null, hold));
            holds.add(hold);
            return hold;
        }

        @Override
        public Result read(Request request, BooleanSupplier cancelled) {
            assertFalse(Platform.isFxApplicationThread());
            requests.add(request);
            String path =
                    switch (request) {
                        case FileEntry file -> file.relativePath();
                        case SolutionSource source -> {
                            assertEquals("admitted-source", source.sourceId());
                            yield "queue-00.txt";
                        }
                        case InstalledSource ignored -> throw new AssertionError(request);
                    };
            var text = path.equals("queue-00.txt") ? firstDocumentText.get() : path + "\n";
            var hold = nextHold.getAndSet(null);
            if (hold != null) {
                heldReadOnWorker.set(hold);
                hold.cancelled.set(cancelled);
                hold.started.countDown();
                try {
                    assertTrue(hold.release.await(10, TimeUnit.SECONDS), "Release the held read");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
            return new Snapshot(
                    path,
                    path,
                    Origin.PROJECT,
                    languageId,
                    text,
                    new Format(false, LineEndings.LF, true, "fixture", text.length()));
        }
    }

    static final class HeldSourceRead {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch completionPosted = new CountDownLatch(1);
        final AtomicReference<BooleanSupplier> cancelled = new AtomicReference<>();

        void awaitStart() throws InterruptedException {
            assertTrue(started.await(10, TimeUnit.SECONDS), "Expected an off-FX source read");
        }
    }
}
