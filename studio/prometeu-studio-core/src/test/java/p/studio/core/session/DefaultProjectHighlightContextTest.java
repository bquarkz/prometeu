package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.project.*;
import p.studio.api.project.ProjectGroupCoordinates;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.ProjectDocuments.Document;
import p.studio.api.session.ProjectHighlightFileVersion;
import p.studio.api.session.ProjectHighlightScope;
import p.studio.api.session.ProjectHighlightSourceRole;
import p.studio.api.session.ProjectHighlightView;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.FileDraftStore;
import p.vfs.impl.LocalVfs;

final class DefaultProjectHighlightContextTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void installedResourceMutationInvalidatesCapturedView(
            boolean internalDependency, @TempDir Path temporary) throws Exception {
        var root = Files.createDirectory(temporary.resolve("project")).toRealPath();
        var dependency =
                Files.createDirectory((internalDependency ? root : temporary).resolve("dep"));
        var transitive = Files.createDirectory(root.resolve("new-owner"));
        var admittedRoots = new AtomicReference<>(List.of(dependency));
        var index =
                Files.writeString(dependency.resolve("authoring-resources-v1.json"), "original");
        var project = new ProjectReference("game", "1", "pbs", 1, ProjectTarget.Game, root);
        var revision = new AtomicInteger(1);
        var dependencyReadCount = new AtomicInteger();
        var dependencyText = new AtomicReference<>("fn before() {}");
        var listener = new AtomicReference<Runnable>();
        var observed = new CountDownLatch(1);
        var identity = UUID.randomUUID();
        ProjectSourceReader reader =
                new ProjectSourceReader() {
                    @Override
                    public DependencySources readDependencies(BooleanSupplier cancelled) {
                        dependencyReadCount.incrementAndGet();
                        var request = new SolutionSource("library");
                        var text = dependencyText.get();
                        var source =
                                new Snapshot(
                                        "library",
                                        "library.pbs",
                                        Origin.STUDIO_MANAGED,
                                        "pbs",
                                        text,
                                        new Format(
                                                false, LineEndings.NONE, false, "", text.length()),
                                        Optional.of(new SourceRevision(identity, revision.get())));
                        return new DependencySources(
                                true,
                                Map.of(
                                        request,
                                        new DependencySource(
                                                source, Optional.empty(), Optional.empty())));
                    }

                    public AutoCloseable observeInstalled(
                            InstalledSource source, Runnable changed) {
                        if (source.sourceId().equals("resource")) {
                            listener.set(changed);
                            observed.countDown();
                        }
                        return () -> {};
                    }

                    public boolean isCurrentInstalled(
                            InstalledSource source, SourceRevision version) {
                        return version.equals(new SourceRevision(identity, revision.get()));
                    }

                    public Result read(Request request, BooleanSupplier cancelled) {
                        var id = ((InstalledSource) request).sourceId();
                        String text =
                                id.equals("resource") ? "doc " + revision.get() : "fn foo() {}";
                        return new Snapshot(
                                id,
                                id,
                                Origin.CORE,
                                "pbs",
                                text,
                                new Format(false, LineEndings.NONE, false, "", text.length()),
                                Optional.of(new SourceRevision(identity, revision.get())));
                    }
                };
        ProjectBundledSources bundle =
                cancelled ->
                        new ProjectBundledSources.Snapshot(
                                new ProjectBundledSources.Selection("pbs", 1, ProjectTarget.Game),
                                List.of(
                                        new ProjectBundledSources.Root(
                                                ProjectBundledSources.Family.CORE,
                                                ProjectBundledSources.State.AVAILABLE,
                                                List.of(
                                                        new ProjectBundledSources.Module(
                                                                "module",
                                                                List.of("color"),
                                                                List.of(
                                                                        new ProjectBundledSources
                                                                                .Source(
                                                                                "source",
                                                                                "main.pbs",
                                                                                ProjectBundledSources
                                                                                        .Role
                                                                                        .SOURCE)),
                                                                List.of(
                                                                        new ProjectBundledSources
                                                                                .Resource(
                                                                                "resource",
                                                                                "i18n/pt.properties")))),
                                                Optional.empty())));
        ProjectSolution solution =
                cancelled ->
                        new ProjectSolution.Snapshot(
                                Optional.empty(),
                                "game",
                                ProjectSolution.State.COMPLETE,
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                Optional.empty());
        try (var vfs = LocalVfs.open(root);
                var docs =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                (DocumentPublisher)
                                                        Proxy.newProxyInstance(
                                                                getClass().getClassLoader(),
                                                                new Class<?>[] {
                                                                    DocumentPublisher.class
                                                                },
                                                                (proxy, method, args) -> {
                                                                    throw new UnsupportedOperationException();
                                                                }),
                                                path -> {})),
                                new FileDraftStore(temporary.resolve("drafts")));
                var context =
                        new DefaultProjectHighlightContext(
                                project,
                                new ProjectDocumentAdapter(docs, () -> () -> {}, null),
                                solution,
                                bundle,
                                reader,
                                admittedRoots::get)) {
            assertTrue(observed.await(5, TimeUnit.SECONDS));
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            Optional<ProjectHighlightView> captured;
            do {
                captured =
                        context.captureInstalled(
                                new ProjectSourceReader.InstalledSource("source"), () -> false);
                if (captured.isEmpty()) Thread.sleep(10);
            } while (captured.isEmpty() && System.nanoTime() < deadline);
            var view = captured.orElseThrow();
            var projectView = context.captureProject(() -> false).orElseThrow();
            assertNull(projectView.target());
            assertNull(projectView.targetSource());
            assertTrue(projectView.scopeComplete(ProjectHighlightScope.PROJECT));
            assertFalse(projectView.scopeComplete(ProjectHighlightScope.SDK));
            assertEquals(
                    ProjectHighlightScope.SDK,
                    projectView.sourceScope(
                            projectView.sources().stream()
                                    .filter(source -> source.origin().equals("CORE"))
                                    .findFirst()
                                    .orElseThrow()));
            assertTrue(context.isCurrentOnDisk(projectView, () -> false));
            assertEquals("doc 1", view.installedResources().getFirst().text());
            assertTrue(context.isCurrentOnDisk(view, () -> false));
            assertEquals("original", view.dependencyIndices().getFirst().text());
            assertEquals(1, view.sources().size());
            var library = new ProjectSourceReader.SolutionSource("library");
            var externalHover = context.captureHover(library, () -> false).orElseThrow();
            assertEquals("fn before() {}", externalHover.targetSource().text());
            assertEquals(library, externalHover.targetSource().request().orElseThrow());
            assertTrue(externalHover.targetSource().readOnly());
            assertEquals("original", externalHover.dependencyIndices().getFirst().text());
            var installedHover =
                    context.captureHover(
                                    new ProjectSourceReader.InstalledSource("source"), () -> false)
                            .orElseThrow();
            assertTrue(installedHover.sources().contains(externalHover.targetSource()));
            assertTrue(context.isCurrentOnDisk(externalHover, () -> false));
            assertTrue(context.captureHover(library, () -> true).isEmpty());
            var dependencyChanged = new CountDownLatch(1);
            var symbolsChanged = new CountDownLatch(1);
            try (var observation =
                            context.observeDependencySources(
                                    externalHover, dependencyChanged::countDown);
                    var symbolsObservation =
                            context.observeDependencySources(
                                    projectView, symbolsChanged::countDown)) {
                dependencyText.set("fn revised() {}");
                assertTrue(dependencyChanged.await(5, TimeUnit.SECONDS));
                assertTrue(symbolsChanged.await(5, TimeUnit.SECONDS));
                assertFalse(context.isCurrentOnDisk(externalHover, () -> false));
            }
            dependencyText.set("fn before() {}");
            var consultation = context.captureConsultation(library, () -> false).orElseThrow();
            var resourceChanged = new CountDownLatch(1);
            var consultationChanges = new AtomicInteger();
            try (var resourceObservation = context.observe(resourceChanged::countDown);
                    var consultationObservation =
                            context.observeConsultation(consultationChanges::incrementAndGet)) {
                var updatedIndex = Files.writeString(temporary.resolve("updated-index"), "changed");
                Files.move(updatedIndex, index, StandardCopyOption.REPLACE_EXISTING);
                assertTrue(resourceChanged.await(5, TimeUnit.SECONDS));
                assertTrue(context.isCurrentOnDisk(consultation, () -> false));
                assertEquals(0, consultationChanges.get());
            }
            assertFalse(context.isCurrentOnDisk(view, () -> false));
            assertFalse(context.isCurrentOnDisk(externalHover, () -> false));
            var reads = dependencyReadCount.get();
            var local =
                    context.captureProject(Set.of(ProjectHighlightScope.PROJECT), () -> false)
                            .orElseThrow();
            assertTrue(local.sources().isEmpty());
            assertTrue(local.scopeComplete(ProjectHighlightScope.PROJECT));
            assertFalse(local.scopeComplete(ProjectHighlightScope.DEPENDENCIES));
            dependencyText.set("fn after() {}");
            assertTrue(context.isCurrentOnDisk(local, () -> false));
            assertEquals(reads, dependencyReadCount.get());
            assertFalse(context.isCurrentOnDisk(projectView, () -> false));
            assertEquals(reads + 1, dependencyReadCount.get());
            assertTrue(context.isCurrentOnDisk(local, () -> false));
            admittedRoots.set(List.of(dependency, transitive));
            assertFalse(context.isCurrentOnDisk(local, () -> false));
            assertEquals(reads + 1, dependencyReadCount.get());
            revision.set(2);
            assertFalse(context.isCurrentOnDisk(view, () -> false));
            listener.get().run();
            assertFalse(context.isCurrent(view));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void distinguishesUnreadableSourcesFromMissingDocumentation(
            boolean omitSource, @TempDir Path root) throws Exception {
        var project = new ProjectReference("game", "1", "pbs", 1, ProjectTarget.Game, root);
        for (String id : List.of("project-duplicate", "project-unique", "missing-project"))
            Files.writeString(root.resolve(id), "");
        var coordinates = new ProjectGroupCoordinates("game", List.of("math"));
        var unique = new ProjectGroupCoordinates("game", List.of("color"));
        var solution =
                (ProjectSolution)
                        cancelled ->
                                new ProjectSolution.Snapshot(
                                        Optional.empty(),
                                        "game",
                                        ProjectSolution.State.COMPLETE,
                                        List.of(),
                                        List.of(
                                                surfaceGroup("duplicate", coordinates),
                                                surfaceGroup("unique", unique)),
                                        List.of(
                                                surfaceOccurrence("duplicate", "project-duplicate"),
                                                surfaceOccurrence("duplicate", "missing-project"),
                                                surfaceOccurrence("unique", "project-unique")),
                                        List.of(),
                                        Optional.empty());
        var bundle =
                (ProjectBundledSources)
                        cancelled ->
                                new ProjectBundledSources.Snapshot(
                                        new ProjectBundledSources.Selection(
                                                "pbs", 1, ProjectTarget.Game),
                                        List.of(
                                                new ProjectBundledSources.Root(
                                                        ProjectBundledSources.Family.CORE,
                                                        ProjectBundledSources.State.AVAILABLE,
                                                        List.of(
                                                                new ProjectBundledSources.Module(
                                                                        "duplicate",
                                                                        List.of("math"),
                                                                        List.of(
                                                                                installedSurface(
                                                                                        "installed-duplicate"),
                                                                                installedSurface(
                                                                                        "missing-installed")),
                                                                        List.of()),
                                                                new ProjectBundledSources.Module(
                                                                        "unique",
                                                                        List.of("color"),
                                                                        List.of(
                                                                                installedSurface(
                                                                                        "installed-unique")),
                                                                        List.of(
                                                                                new ProjectBundledSources
                                                                                        .Resource(
                                                                                        "missing-docs",
                                                                                        "i18n/pt.properties")))),
                                                        Optional.empty())));
        var reader =
                (ProjectSourceReader)
                        (request, cancelled) -> {
                            boolean installed =
                                    request instanceof ProjectSourceReader.InstalledSource;
                            String id =
                                    installed
                                            ? ((ProjectSourceReader.InstalledSource) request)
                                                    .sourceId()
                                            : ((ProjectSourceReader.SolutionSource) request)
                                                    .sourceId();
                            if (id.equals("missing-docs")
                                    || omitSource && id.startsWith("missing-"))
                                return new ProjectSourceReader.Problem(
                                        ProjectSourceReader.Issue.READ_FAILED);
                            return new ProjectSourceReader.Snapshot(
                                    installed ? id : "local:" + id,
                                    id,
                                    installed
                                            ? ProjectSourceReader.Origin.CORE
                                            : id.equals("project-unique")
                                                    ? ProjectSourceReader.Origin.STUDIO_MANAGED
                                                    : ProjectSourceReader.Origin.PROJECT,
                                    "pbs",
                                    "",
                                    new ProjectSourceReader.Format(
                                            false,
                                            ProjectSourceReader.LineEndings.NONE,
                                            false,
                                            "",
                                            0));
                        };

        try (var vfs = LocalVfs.open(root);
                var docs =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                (DocumentPublisher)
                                                        Proxy.newProxyInstance(
                                                                getClass().getClassLoader(),
                                                                new Class<?>[] {
                                                                    DocumentPublisher.class
                                                                },
                                                                (proxy, method, args) -> {
                                                                    throw new UnsupportedOperationException();
                                                                }),
                                                path -> {})),
                                new FileDraftStore(root.resolve(".drafts")));
                var context =
                        new DefaultProjectHighlightContext(
                                project,
                                new ProjectDocumentAdapter(docs, () -> () -> {}, null),
                                solution,
                                bundle,
                                reader,
                                List::of)) {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            Optional<ProjectHighlightView> captured;
            do {
                captured =
                        context.captureInstalled(
                                new ProjectSourceReader.InstalledSource("installed-unique"),
                                () -> false);
                if (captured.isEmpty()) Thread.sleep(10);
            } while (captured.isEmpty() && System.nanoTime() < deadline);
            var view = captured.orElseThrow();
            var moduleSources =
                    view.sources().stream()
                            .collect(
                                    Collectors.toMap(
                                            source -> source.sourceId().orElseThrow(),
                                            source -> source));
            assertEquals(omitSource ? 4 : 6, moduleSources.size());
            var projectOnly =
                    context.captureProject(Set.of(ProjectHighlightScope.PROJECT), () -> false)
                            .orElseThrow();
            var managedProjectSource =
                    projectOnly.sources().stream()
                            .filter(item ->
                                    item.sourceId().equals(Optional.of("local:project-unique")))
                            .findFirst()
                            .orElseThrow();
            assertTrue(managedProjectSource.readOnly());
            assertEquals(
                    ProjectHighlightScope.PROJECT, projectOnly.sourceScope(managedProjectSource));
            assertTrue(managedProjectSource.fileVersion().isPresent());
            assertFalse(view.moduleSurfaceConfirmed(moduleSources.get("local:project-duplicate")));
            assertFalse(view.moduleSurfaceConfirmed(moduleSources.get("installed-duplicate")));
            assertTrue(view.moduleSurfaceConfirmed(moduleSources.get("local:project-unique")));
            assertTrue(view.moduleSurfaceConfirmed(moduleSources.get("installed-unique")));
            assertFalse(view.availability().complete());
            assertEquals(!omitSource, view.availability().sourceInventoryComplete());
        }
    }

    private static ProjectSolution.Group surfaceGroup(
            String id, ProjectGroupCoordinates coordinates) {
        return new ProjectSolution.Group(
                id,
                Optional.empty(),
                id,
                ProjectSolution.GroupKind.UNIT,
                ProjectSolution.GroupPresentation.GROUP_NODE,
                Optional.of(coordinates));
    }

    private static ProjectSolution.Occurrence surfaceOccurrence(String group, String id) {
        return new ProjectSolution.Occurrence(
                Optional.of(group),
                new ProjectSolution.Source(id, id, id),
                List.of(
                        new ProjectSolution.Participation(
                                "game",
                                Set.of(),
                                false,
                                Optional.of(ProjectSolution.SourceRole.MODULE_SURFACE))));
    }

    private static ProjectBundledSources.Source installedSurface(String id) {
        return new ProjectBundledSources.Source(id, id, ProjectBundledSources.Role.MODULE_SURFACE);
    }

    @Test
    void comparesDisplayedTextAfterBomAndLineEndingNormalization() {
        assertTrue(
                DefaultProjectHighlightContext.sameDisplayText("\ufeffone\r\ntwo\r", "one\ntwo\n"));
        assertFalse(
                DefaultProjectHighlightContext.sameDisplayText("\ufeffone\r\ntwo", "one\nchanged"));
    }

    @Test
    void invalidatesOpenBufferAndObservedClosedFile(@TempDir Path temporary) throws Exception {
        temporary = temporary.toRealPath();
        var root = Files.createDirectory(temporary.resolve("project"));
        Files.writeString(root.resolve("main.pbs"), "main");
        Files.writeString(root.resolve("other.pbs"), "other");
        Files.writeString(root.resolve("asset.json"), "first");
        Files.createDirectory(root.resolve(".git"));
        try (var large = new RandomAccessFile(root.resolve(".git/large.bin").toFile(), "rw")) {
            large.setLength(256L * 1024 * 1024);
        }
        boolean linkCreated;
        try {
            Files.createSymbolicLink(root.resolve("unrelated-link"), Path.of("missing"));
            linkCreated = true;
        } catch (UnsupportedOperationException | IOException | SecurityException unavailable) {
            linkCreated = false;
        }
        var project = new ProjectReference("game", "1", "pbs", 1, ProjectTarget.Game, root);
        try (var vfs = ProjectDocumentSessionFactory.openDocumentVfs(root);
                var docs =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                (DocumentPublisher)
                                                        Proxy.newProxyInstance(
                                                                getClass().getClassLoader(),
                                                                new Class<?>[] {
                                                                    DocumentPublisher.class
                                                                },
                                                                (proxy, method, args) -> {
                                                                    throw new UnsupportedOperationException();
                                                                }),
                                                path -> {})),
                                new FileDraftStore(temporary.resolve("drafts")))) {
            var adapter = new ProjectDocumentAdapter(docs, () -> () -> {}, null);
            var sdkText = new AtomicReference<>("sdk one");
            var failSecondSdk = new AtomicBoolean(true);
            var failOther = new AtomicBoolean(true);
            var failMain = new AtomicBoolean(false);
            var sdkListener = new AtomicReference<Runnable>();
            var sdkReleased = new CountDownLatch(1);
            var observeEntered = new CountDownLatch(1);
            var releaseObserve = new CountDownLatch(1);
            var lateLeaseClosed = new CountDownLatch(1);
            var scanEntered = new CountDownLatch(1);
            var releaseScan = new CountDownLatch(1);
            var blockSdkScan = new AtomicBoolean();
            var blockedScanReads = new AtomicInteger();
            var staleScanEntered = new CountDownLatch(1);
            var releaseStaleScan = new CountDownLatch(1);
            var blockStaleScan = new AtomicBoolean();
            ProjectSourceReader reader =
                    new ProjectSourceReader() {
                        @Override
                        public AutoCloseable observeInstalled(
                                InstalledSource source, Runnable changed) {
                            if (source.sourceId().equals("sdk-blocked")) {
                                observeEntered.countDown();
                                boolean waiting = true;
                                while (waiting) {
                                    try {
                                        releaseObserve.await();
                                        waiting = false;
                                    } catch (InterruptedException ignored) {
                                    }
                                }
                                return lateLeaseClosed::countDown;
                            }
                            sdkListener.set(changed);
                            return () -> {
                                sdkListener.compareAndSet(changed, null);
                                sdkReleased.countDown();
                            };
                        }

                        @Override
                        public Result read(Request request, BooleanSupplier cancelled) {
                            try {
                                if (request instanceof InstalledSource installed) {
                                    if (installed.sourceId().equals("sdk-id")
                                            && blockStaleScan.compareAndSet(true, false)) {
                                        staleScanEntered.countDown();
                                        releaseStaleScan.await();
                                    }
                                    if (installed.sourceId().equals("sdk-second")
                                            && blockSdkScan.get()) {
                                        blockedScanReads.incrementAndGet();
                                        scanEntered.countDown();
                                        releaseScan.await();
                                    }
                                    if (installed.sourceId().equals("sdk-second")
                                            && failSecondSdk.get())
                                        return new Problem(Issue.READ_FAILED);
                                    return new Snapshot(
                                            installed.sourceId(),
                                            "sdk/math.pbs",
                                            Origin.SDK,
                                            "pbs",
                                            sdkText.get(),
                                            new Format(
                                                    false,
                                                    LineEndings.NONE,
                                                    false,
                                                    "",
                                                    sdkText.get().length()),
                                            Optional.of(
                                                    new SourceRevision(
                                                            UUID.fromString(
                                                                    "00000000-0000-0000-0000-000000000123"),
                                                            7)));
                                }
                                var id = ((SolutionSource) request).sourceId();
                                if ((id.equals("other.pbs") && failOther.get())
                                        || (id.equals("main.pbs") && failMain.get()))
                                    return new Problem(Issue.READ_FAILED);
                                var text = Files.readString(root.resolve(id));
                                return new Snapshot(
                                        id.equals("other.pbs") ? "local:other.pbs" : id,
                                        id,
                                        Origin.PROJECT,
                                        "pbs",
                                        text,
                                        new Format(
                                                false, LineEndings.NONE, false, "", text.length()));
                            } catch (Exception failure) {
                                return new Problem(Issue.READ_FAILED);
                            }
                        }
                    };
            var role =
                    new ProjectSolution.Participation(
                            "game",
                            Set.of(ProjectSolution.RootRole.SOURCE),
                            false,
                            Optional.of(ProjectSolution.SourceRole.SOURCE));
            ProjectSolution solution =
                    cancelled ->
                            new ProjectSolution.Snapshot(
                                    Optional.empty(),
                                    "game",
                                    ProjectSolution.State.COMPLETE,
                                    List.of(),
                                    List.of(
                                            new ProjectSolution.Group(
                                                    "root",
                                                    Optional.empty(),
                                                    "game",
                                                    ProjectSolution.GroupKind.UNIT,
                                                    ProjectSolution.GroupPresentation.ROOT_CONTENTS,
                                                    Optional.of(
                                                            new ProjectGroupCoordinates(
                                                                    "game", List.of())))),
                                    List.of(
                                            new ProjectSolution.Occurrence(
                                                    Optional.of("root"),
                                                    new ProjectSolution.Source(
                                                            "main.pbs", "main.pbs", "main.pbs"),
                                                    List.of(role)),
                                            new ProjectSolution.Occurrence(
                                                    Optional.of("root"),
                                                    new ProjectSolution.Source(
                                                            "other.pbs", "other.pbs", "other.pbs"),
                                                    List.of(role))),
                                    List.of(),
                                    Optional.empty());
            var catalogue =
                    new AtomicReference<>(
                            new ProjectBundledSources.Snapshot(
                                    new ProjectBundledSources.Selection(
                                            "pbs", 1, ProjectTarget.Game),
                                    List.of()));
            ProjectBundledSources bundle = cancelled -> catalogue.get();
            var source =
                    (ProjectSourceReader.Snapshot)
                            reader.read(
                                    new ProjectSourceReader.SolutionSource("main.pbs"),
                                    () -> false);
            var prepared =
                    new ProjectDocumentAdmission(
                            adapter,
                            source,
                            docs.openForAdmission(
                                    new DocumentKey("project", Path.of("main.pbs")), () -> false));
            var pauseListener = new AtomicBoolean();
            var listenerEntered = new CountDownLatch(1);
            var releaseListener = new CountDownLatch(1);
            prepared.document()
                    .observe(ignored -> {
                        if (!pauseListener.get()) return;
                        listenerEntered.countDown();
                        try {
                            releaseListener.await();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
            var editor = adapter.open(prepared);
            failMain.set(true);
            try (var context =
                    new DefaultProjectHighlightContext(
                            project, adapter, solution, bundle, reader)) {
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> captured;
                do {
                    captured = context.capture(editor.snapshot(), () -> false);
                    if (captured.isEmpty()) Thread.sleep(10);
                } while (captured.isEmpty() && System.nanoTime() < deadline);
                var first = captured.orElseThrow();
                assertTrue(context.isCurrent(first));
                // Persisting editor state must not invalidate an otherwise coherent source view.
                var sourceVersions = vfs.snapshot();
                Files.createDirectory(root.resolve(".studio"));
                Files.writeString(root.resolve(".studio/state.json"), "{}");
                var temporaryState = root.resolve(".studio/state.json.tmp");
                Files.writeString(temporaryState, "{\"tab\": 1}");
                Files.move(
                        temporaryState,
                        root.resolve(".studio/state.json"),
                        StandardCopyOption.REPLACE_EXISTING);
                assertEquals(sourceVersions, vfs.refresh());
                assertEquals("{\"tab\": 1}", Files.readString(root.resolve(".studio/state.json")));
                assertTrue(context.isCurrent(first));
                assertFalse(first.availability().projectComplete());
                assertTrue(first.availability().missingSources().contains("other.pbs"));
                assertTrue(first.availability().missingSources().contains("main.pbs"));
                var global = context.captureProject(() -> false).orElseThrow();
                assertNull(global.target());
                assertNull(global.targetSource());
                assertEquals(
                        Optional.of(editor.snapshot()),
                        global.sources().stream()
                                .filter(item -> item.sourceId().equals(Optional.of("main.pbs")))
                                .findFirst()
                                .orElseThrow()
                                .openDocument());
                assertEquals("main", first.targetSource().text());
                assertEquals("game", first.targetSource().moduleProject());
                assertEquals(ProjectHighlightSourceRole.SOURCE, first.targetSource().role());
                assertEquals(Optional.of("main.pbs"), first.targetSource().sourceId());
                assertEquals(
                        Optional.of(new ProjectSourceReader.SolutionSource("main.pbs")),
                        first.targetSource().request());
                assertEquals(editor.snapshot(), first.targetSource().openDocument().orElseThrow());
                assertTrue(
                        first.sources().stream().anyMatch(item -> item.name().equals("main.pbs")));
                Files.writeString(root.resolve("other.pbs"), "changed");
                vfs.refresh();
                assertFalse(context.isCurrent(first));
                assertFalse(context.dependenciesCurrent(first));
                Files.writeString(root.resolve("other.pbs"), "other");
                vfs.refresh();
                failOther.set(false);
                failMain.set(false);
                var recoveryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> recovered;
                do {
                    recovered = context.capture(editor.snapshot(), () -> false);
                    if (recovered.isPresent() && !recovered.get().availability().projectComplete())
                        recovered = Optional.empty();
                    if (recovered.isEmpty()) Thread.sleep(10);
                } while (recovered.isEmpty() && System.nanoTime() < recoveryDeadline);
                assertTrue(recovered.isPresent());
                assertFalse(context.isCurrent(first));
                var beforeOpen = recovered.orElseThrow();
                var otherSource =
                        beforeOpen.sources().stream()
                                .filter(item ->
                                        item.sourceId().equals(Optional.of("local:other.pbs")))
                                .findFirst()
                                .orElseThrow();
                assertEquals(
                        Optional.of(new ProjectSourceReader.SolutionSource("other.pbs")),
                        otherSource.request());
                var otherSnapshot =
                        (ProjectSourceReader.Snapshot)
                                reader.read(
                                        new ProjectSourceReader.SolutionSource("other.pbs"),
                                        () -> false);
                var otherAdmission =
                        new ProjectDocumentAdmission(
                                adapter,
                                otherSnapshot,
                                docs.openForAdmission(
                                        new DocumentKey("project", Path.of("other.pbs")),
                                        () -> false));
                var otherEditor = adapter.open(otherAdmission);
                assertTrue(
                        context.isCurrentAfterOpening(
                                beforeOpen, otherSource, otherEditor.snapshot()));
                assertFalse(context.isCurrent(beforeOpen));
                var withOther = context.capture(editor.snapshot(), () -> false).orElseThrow();
                assertTrue(context.dependenciesCurrent(withOther));
                var comparisonEntered = new CountDownLatch(1);
                var releaseComparison = new CountDownLatch(1);
                var validation =
                        CompletableFuture.supplyAsync(() ->
                                context.dependenciesCurrent(
                                        withOther,
                                        () -> {
                                            comparisonEntered.countDown();
                                            try {
                                                if (!releaseComparison.await(5, TimeUnit.SECONDS))
                                                    throw new AssertionError(
                                                            "Timed out waiting for edit");
                                            } catch (InterruptedException interrupted) {
                                                Thread.currentThread().interrupt();
                                                throw new AssertionError(interrupted);
                                            }
                                        }));
                Document editedOther;
                try {
                    assertTrue(comparisonEntered.await(5, TimeUnit.SECONDS));
                    editedOther = otherEditor.replace(otherEditor.snapshot().revision(), 0, 0, "z");
                } finally {
                    releaseComparison.countDown();
                }
                assertFalse(validation.get(5, TimeUnit.SECONDS));
                assertFalse(context.dependenciesCurrent(withOther));
                assertFalse(context.isCurrentAfterOpening(beforeOpen, otherSource, editedOther));
                assertTrue(otherEditor.close(otherEditor.snapshot().revision(), true));
                var afterCloseDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                do {
                    recovered = context.capture(editor.snapshot(), () -> false);
                    if (recovered.isEmpty()) Thread.sleep(10);
                } while (recovered.isEmpty() && System.nanoTime() < afterCloseDeadline);
                var beforeAssetChange = recovered.orElseThrow();
                var entry = vfs.snapshot().entries().get(Path.of("other.pbs"));
                var closedSource =
                        beforeAssetChange.sources().stream()
                                .filter(item ->
                                        item.sourceId().equals(Optional.of("local:other.pbs")))
                                .findFirst()
                                .orElseThrow();
                assertEquals(
                        new ProjectHighlightFileVersion(entry.id(), entry.revision()),
                        closedSource.fileVersion().orElseThrow());
                assertTrue(closedSource.openDocument().isEmpty());
                assertEquals(
                        Optional.of(new SourceRevision(entry.id(), entry.revision())),
                        context.backingVersion(
                                closedSource.request().orElseThrow(), closedSource.path()));
                assertEquals(
                        context.backingVersion(
                                closedSource.request().orElseThrow(), closedSource.path()),
                        context.backingVersion(new ProjectSourceReader.FileEntry("other.pbs")));
                assertTrue(
                        context.backingVersion(new ProjectSourceReader.FileEntry("../other.pbs"))
                                .isEmpty());
                assertTrue(
                        context.backingVersion(
                                        new ProjectSourceReader.SolutionSource("main.pbs"),
                                        closedSource.path())
                                .isEmpty());
                var oldInputs = beforeAssetChange.projectInputs().orElseThrow();
                var unregistered = new AtomicBoolean();
                var registration = oldInputs.onClose(() -> unregistered.set(true));
                registration.close();
                assertFalse(unregistered.get());
                var sessionClosed = new AtomicBoolean();
                oldInputs.onClose(() -> sessionClosed.set(true));
                assertTrue(oldInputs.files().contains(Path.of(".git/large.bin")));
                if (linkCreated)
                    assertTrue(oldInputs.symbolicLinks().contains(Path.of("unrelated-link")));
                assertEquals(
                        "first",
                        new String(oldInputs.read(Path.of("asset.json")), StandardCharsets.UTF_8));
                Files.writeString(root.resolve("asset.json"), "second");
                vfs.refresh();
                assertFalse(context.isCurrent(beforeAssetChange));
                assertThrows(IOException.class, () -> oldInputs.read(Path.of("asset.json")));
                Optional<ProjectHighlightView> afterAssetChange;
                var assetDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                do {
                    afterAssetChange = context.capture(editor.snapshot(), () -> false);
                    if (afterAssetChange.isEmpty()) Thread.sleep(10);
                } while (afterAssetChange.isEmpty() && System.nanoTime() < assetDeadline);
                var initial = afterAssetChange.orElseThrow();
                var newInputs = initial.projectInputs().orElseThrow();
                assertEquals(oldInputs.sessionIdentity(), newInputs.sessionIdentity());
                assertNotEquals(oldInputs.identity(), newInputs.identity());
                assertEquals(
                        "second",
                        new String(newInputs.read(Path.of("asset.json")), StandardCharsets.UTF_8));
                var analysisStarted = new CountDownLatch(1);
                var finishAnalysis = new CountDownLatch(1);
                var staleResult =
                        CompletableFuture.supplyAsync(() -> {
                            analysisStarted.countDown();
                            try {
                                finishAnalysis.await();
                            } catch (InterruptedException e) {
                                throw new RuntimeException(e);
                            }
                            return context.isCurrent(initial);
                        });
                assertTrue(analysisStarted.await(5, TimeUnit.SECONDS));
                pauseListener.set(true);
                var editing = CompletableFuture.runAsync(() -> editor.replace(0, 0, 0, "dirty "));
                assertTrue(listenerEntered.await(5, TimeUnit.SECONDS));
                try {
                    assertFalse(
                            CompletableFuture.supplyAsync(() -> context.isCurrent(initial))
                                    .get(1, TimeUnit.SECONDS));
                } finally {
                    pauseListener.set(false);
                    releaseListener.countDown();
                }
                editing.get(5, TimeUnit.SECONDS);
                assertTrue(context.dependenciesCurrent(initial));
                finishAnalysis.countDown();
                assertFalse(staleResult.get(5, TimeUnit.SECONDS));
                var changed = new CountDownLatch(1);
                try (var observation = context.observe(changed::countDown)) {
                    catalogue.set(
                            new ProjectBundledSources.Snapshot(
                                    catalogue.get().selection(),
                                    List.of(
                                            new ProjectBundledSources.Root(
                                                    ProjectBundledSources.Family.SDK,
                                                    ProjectBundledSources.State.AVAILABLE,
                                                    List.of(
                                                            new ProjectBundledSources.Module(
                                                                    "math",
                                                                    List.of("math"),
                                                                    List.of(
                                                                            new ProjectBundledSources
                                                                                    .Source(
                                                                                    "sdk-id",
                                                                                    "math.pbs",
                                                                                    ProjectBundledSources
                                                                                            .Role
                                                                                            .SOURCE)))),
                                                    Optional.empty()))));
                    assertTrue(changed.await(5, TimeUnit.SECONDS));
                }
                assertFalse(context.isCurrent(first));
                var sdkDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> withSdk;
                do {
                    withSdk = context.capture(editor.snapshot(), () -> false);
                    if (withSdk.isPresent()
                            && withSdk.get().sources().stream()
                                    .noneMatch(item -> item.text().equals("sdk one")))
                        withSdk = Optional.empty();
                    if (withSdk.isEmpty()) Thread.sleep(10);
                } while (withSdk.isEmpty() && System.nanoTime() < sdkDeadline);
                var beforeSdkChange = withSdk.orElseThrow();
                var sdkSource =
                        beforeSdkChange.sources().stream()
                                .filter(item -> item.sourceId().equals(Optional.of("sdk-id")))
                                .findFirst()
                                .orElseThrow();
                assertEquals(Optional.of("sdk-id"), sdkSource.sourceId());
                assertEquals(
                        Optional.of(new ProjectSourceReader.InstalledSource("sdk-id")),
                        sdkSource.request());
                assertEquals(
                        new ProjectHighlightFileVersion(
                                UUID.fromString("00000000-0000-0000-0000-000000000123"), 7),
                        sdkSource.fileVersion().orElseThrow());
                assertEquals(
                        sdkSource.revision(),
                        context.backingVersion(
                                sdkSource.request().orElseThrow(), sdkSource.path()));
                assertEquals(
                        sdkSource.revision(),
                        context.backingVersion(sdkSource.request().orElseThrow()));
                assertTrue(
                        beforeSdkChange.sources().stream()
                                .anyMatch(item -> item.text().equals("sdk one")));
                var installedView =
                        context.captureInstalled(
                                        new ProjectSourceReader.InstalledSource("sdk-id"),
                                        () -> false)
                                .orElseThrow();
                assertEquals("sdk one", installedView.targetSource().text());
                assertTrue(context.isCurrent(installedView));
                assertTrue(
                        context.captureInstalled(
                                        new ProjectSourceReader.InstalledSource("unknown"),
                                        () -> false)
                                .isEmpty());
                assertTrue(
                        context.captureInstalled(
                                        new ProjectSourceReader.InstalledSource("sdk-id"),
                                        () -> true)
                                .isEmpty());
                sdkText.set("sdk two");
                sdkListener.get().run();
                assertTrue(
                        context.backingVersion(sdkSource.request().orElseThrow(), sdkSource.path())
                                .isEmpty());
                assertFalse(context.isCurrent(beforeSdkChange));
                assertFalse(context.isCurrent(installedView));
                var updated = editor.replace(1, 0, 0, "new ");
                assertFalse(context.isCurrent(first));
                var nextDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> next;
                do {
                    next = context.capture(updated, () -> false);
                    if (next.isEmpty()) Thread.sleep(10);
                } while (next.isEmpty() && System.nanoTime() < nextDeadline);
                var second = next.orElseThrow();
                assertTrue(
                        second.sources().stream().anyMatch(item -> item.text().equals("sdk two")));
                Files.writeString(root.resolve("other.pbs"), "changed");
                vfs.refresh();
                assertFalse(context.isCurrent(second));
                blockSdkScan.set(true);
                catalogue.set(
                        new ProjectBundledSources.Snapshot(
                                catalogue.get().selection(),
                                List.of(
                                        new ProjectBundledSources.Root(
                                                ProjectBundledSources.Family.SDK,
                                                ProjectBundledSources.State.UNAVAILABLE,
                                                catalogue.get().roots().getFirst().modules(),
                                                Optional.empty()))));
                assertTrue(sdkReleased.await(5, TimeUnit.SECONDS));
                var unavailableDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> withoutSdk;
                do {
                    withoutSdk = context.capture(editor.snapshot(), () -> false);
                    if (withoutSdk.isEmpty()) Thread.sleep(10);
                } while (withoutSdk.isEmpty() && System.nanoTime() < unavailableDeadline);
                var available = withoutSdk.orElseThrow();
                assertTrue(
                        available.sources().stream()
                                .anyMatch(item -> item.name().equals("main.pbs")));
                assertTrue(
                        available.sources().stream()
                                .noneMatch(item -> item.origin().equals("SDK")));
                catalogue.set(
                        new ProjectBundledSources.Snapshot(
                                catalogue.get().selection(),
                                List.of(
                                        new ProjectBundledSources.Root(
                                                ProjectBundledSources.Family.SDK,
                                                ProjectBundledSources.State.AVAILABLE,
                                                catalogue.get().roots().getFirst().modules(),
                                                Optional.empty()))));
                var reactivationDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> reactivated;
                do {
                    reactivated = context.capture(editor.snapshot(), () -> false);
                    if (reactivated.isPresent()
                            && reactivated.get().sources().stream()
                                    .noneMatch(item -> item.origin().equals("SDK")))
                        reactivated = Optional.empty();
                    if (reactivated.isEmpty()) Thread.sleep(10);
                } while (reactivated.isEmpty() && System.nanoTime() < reactivationDeadline);
                assertTrue(reactivated.isPresent());
                assertNotNull(sdkListener.get());
                var invalidations = new AtomicInteger();
                try (var observation = context.observe(invalidations::incrementAndGet)) {
                    sdkListener.get().run();
                    sdkListener.get().run();
                    assertEquals(1, invalidations.get());
                }
                catalogue.set(
                        new ProjectBundledSources.Snapshot(
                                catalogue.get().selection(),
                                List.of(
                                        new ProjectBundledSources.Root(
                                                ProjectBundledSources.Family.SDK,
                                                ProjectBundledSources.State.AVAILABLE,
                                                List.of(
                                                        new ProjectBundledSources.Module(
                                                                "math",
                                                                List.of("math"),
                                                                List.of(
                                                                        new ProjectBundledSources
                                                                                .Source(
                                                                                "sdk-id",
                                                                                "math.pbs",
                                                                                ProjectBundledSources
                                                                                        .Role
                                                                                        .SOURCE),
                                                                        new ProjectBundledSources
                                                                                .Source(
                                                                                "sdk-second",
                                                                                "other.pbs",
                                                                                ProjectBundledSources
                                                                                        .Role
                                                                                        .SOURCE)))),
                                                Optional.empty()))));
                assertTrue(scanEntered.await(5, TimeUnit.SECONDS));
                var editedDuringScan = editor.replace(editor.snapshot().revision(), 0, 0, "x");
                var scanPublished = new CountDownLatch(1);
                try (var observation = context.observe(scanPublished::countDown)) {
                    releaseScan.countDown();
                    assertTrue(scanPublished.await(5, TimeUnit.SECONDS));
                    assertEquals(1, blockedScanReads.get());
                    var capturedDuringScan =
                            context.capture(editedDuringScan, () -> false).orElseThrow();
                    assertTrue(capturedDuringScan.targetSource().text().startsWith("x"));
                }
                blockSdkScan.set(false);
                var incompleteDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> incomplete;
                do {
                    incomplete = context.capture(editor.snapshot(), () -> false);
                    if (incomplete.isPresent()
                            && !incomplete
                                    .get()
                                    .availability()
                                    .missingSources()
                                    .contains("sdk-second")) incomplete = Optional.empty();
                    if (incomplete.isEmpty()) Thread.sleep(10);
                } while (incomplete.isEmpty() && System.nanoTime() < incompleteDeadline);
                assertTrue(
                        incomplete.orElseThrow().sources().stream()
                                .anyMatch(item -> item.name().equals("main.pbs")));
                assertFalse(incomplete.orElseThrow().availability().familyComplete().get("SDK"));
                assertTrue(
                        incomplete.orElseThrow().sources().stream()
                                .anyMatch(item -> item.origin().equals("SDK")));
                assertFalse(incomplete.orElseThrow().availability().complete());
                failSecondSdk.set(false);
                var retryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                Optional<ProjectHighlightView> retried;
                do {
                    retried = context.capture(editor.snapshot(), () -> false);
                    if (retried.isPresent()
                            && retried.get().sources().stream()
                                            .filter(item -> item.origin().equals("SDK"))
                                            .count()
                                    != 2) retried = Optional.empty();
                    if (retried.isEmpty()) Thread.sleep(10);
                } while (retried.isEmpty() && System.nanoTime() < retryDeadline);
                var beforeClose = retried.orElseThrow();
                assertTrue(context.isCurrent(beforeClose));
                blockStaleScan.set(true);
                sdkListener.get().run();
                assertTrue(staleScanEntered.await(5, TimeUnit.SECONDS));
                Files.writeString(root.resolve("asset.json"), "third");
                vfs.refresh();
                releaseStaleScan.countDown();
                Optional<ProjectHighlightView> afterStaleScan;
                var staleDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                do {
                    afterStaleScan = context.capture(editor.snapshot(), () -> false);
                    if (afterStaleScan.isEmpty()) Thread.sleep(10);
                } while (afterStaleScan.isEmpty() && System.nanoTime() < staleDeadline);
                var freshInputs = afterStaleScan.orElseThrow().projectInputs().orElseThrow();
                assertEquals(
                        "third",
                        new String(
                                freshInputs.read(Path.of("asset.json")), StandardCharsets.UTF_8));
                beforeClose = afterStaleScan.orElseThrow();
                adapter.forgetClosedBindings();
                assertTrue(context.isCurrent(beforeClose));
                ((ProjectDocumentBinding) editor)
                        .bindSource(
                                new ProjectSourceReader.Snapshot(
                                        "changed-id",
                                        source.path(),
                                        source.origin(),
                                        source.languageId(),
                                        source.text(),
                                        source.format(),
                                        source.revision()));
                assertFalse(context.isCurrent(beforeClose));
                ((ProjectDocumentBinding) editor).bindSource(source);
                var rebound = context.capture(editor.snapshot(), () -> false).orElseThrow();
                assertTrue(context.isCurrent(rebound));
                var assetPath = root.resolve("asset.json");
                var timestamp = Files.getLastModifiedTime(assetPath);
                var oldAsset = Files.readString(assetPath);
                var changedAsset =
                        oldAsset.isEmpty()
                                ? "x"
                                : (oldAsset.charAt(0) == 'x' ? "y" : "x") + oldAsset.substring(1);
                Files.writeString(assetPath, changedAsset);
                Files.setLastModifiedTime(assetPath, timestamp);
                assertFalse(context.isCurrentOnDisk(rebound, () -> false));
                var removed = new CountDownLatch(1);
                try (var observation = context.observe(removed::countDown)) {
                    adapter.forgetBindings(Set.of(prepared.document()));
                    assertTrue(removed.await(1, TimeUnit.SECONDS));
                }
                assertFalse(context.isCurrent(rebound));
                assertTrue(editor.close(editor.snapshot().revision(), true));
                catalogue.set(
                        new ProjectBundledSources.Snapshot(
                                catalogue.get().selection(),
                                List.of(
                                        new ProjectBundledSources.Root(
                                                ProjectBundledSources.Family.SDK,
                                                ProjectBundledSources.State.AVAILABLE,
                                                List.of(
                                                        new ProjectBundledSources.Module(
                                                                "late",
                                                                List.of("late"),
                                                                List.of(
                                                                        new ProjectBundledSources
                                                                                .Source(
                                                                                "sdk-blocked",
                                                                                "late.pbs",
                                                                                ProjectBundledSources
                                                                                        .Role
                                                                                        .SOURCE)))),
                                                Optional.empty()))));
                assertTrue(observeEntered.await(5, TimeUnit.SECONDS));
                context.close();
                releaseObserve.countDown();
                assertTrue(lateLeaseClosed.await(5, TimeUnit.SECONDS));
                assertTrue(sessionClosed.get());
                assertFalse(unregistered.get());
                var alreadyClosed = new AtomicBoolean();
                oldInputs.onClose(() -> alreadyClosed.set(true));
                assertTrue(alreadyClosed.get());
            }
        }
    }
}
