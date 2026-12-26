package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.Position;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;
import p.studio.language.api.DocumentLink;
import p.studio.language.api.DocumentLinksResult;

class CodeDocumentLinksTest {
    @Test
    void mapsConfirmedInstalledLinkAndRejectsWrongIdentityAndBrokenUnicodeRange() throws Exception {
        var request = new ProjectSourceReader.FileEntry("src/main.pbs");
        var installed = new ProjectSourceReader.InstalledSource("sdk-math");
        var raw = "\ufeff😀\r\n@math";
        var text = "😀\n@math";
        var revision =
                new ProjectDocuments.Document(
                        "main", "src/main.pbs", "pbs", null, 0, text, false, true);
        var origin =
                new ProjectHighlightSource(
                        Path.of("src/main.pbs"),
                        raw,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        "project",
                        List.of(),
                        ProjectHighlightSourceRole.SOURCE,
                        Optional.of("main"),
                        Optional.of(request),
                        Optional.empty());
        var destination =
                new ProjectHighlightSource(
                        Path.of("sdk/math/mod.barrel"),
                        "",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        "sdk",
                        List.of("math"),
                        ProjectHighlightSourceRole.MODULE_SURFACE,
                        Optional.of("sdk-math"),
                        Optional.of(installed),
                        Optional.empty());
        try (var bridge =
                new CodeHighlightContext(
                        context(revision, origin, destination, () -> true), () -> {})) {
            var input = new CodeDocumentLinks.Input(null, revision, request, "pbs", text, true);
            var target =
                    new DeclarationTarget(
                            destination.path(), 0, 0, "math", DeclarationTargetKind.DECLARATION);
            var absent =
                    new DeclarationTarget(
                            Path.of("different/math/mod.barrel"),
                            0,
                            0,
                            "math",
                            DeclarationTargetKind.DECLARATION);
            var result =
                    CodeDocumentLinks.resolve(
                            input,
                            bridge,
                            (snapshot, cancelled) ->
                                    new DocumentLinksResult(
                                            DeclarationStatus.FOUND,
                                            List.of(
                                                    new DocumentLink(5, 10, target),
                                                    new DocumentLink(2, 3, target),
                                                    new DocumentLink(5, 10, absent))),
                            new AtomicBoolean());
            assertNotNull(result);
            assertEquals(DeclarationStatus.PARTIAL, result.status());
            var link = result.entries().getFirst();
            assertEquals(1, result.entries().size());
            assertEquals(3, link.start());
            assertEquals(8, link.end());
            assertEquals("@math", link.label());
            assertEquals(installed, link.target().request());
            assertNull(
                    CodeDocumentLinks.resolve(
                            input,
                            bridge,
                            (snapshot, cancelled) ->
                                    new DocumentLinksResult(
                                            DeclarationStatus.FOUND,
                                            List.of(new DocumentLink(5, 10, target))),
                            new AtomicBoolean(true)));
        }
    }

    @Test
    void rejectsDiskConfirmationThatFinishesAfterTheNavigationWasCancelled() throws Exception {
        var request = new ProjectSourceReader.FileEntry("src/main.pbs");
        var revision =
                new ProjectDocuments.Document(
                        "main", "src/main.pbs", "pbs", null, 0, "source", false, true);
        var origin =
                new ProjectHighlightSource(
                        Path.of("src/main.pbs"),
                        "source",
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        "project",
                        List.of(),
                        ProjectHighlightSourceRole.SOURCE);
        var target =
                new DefinitionTarget(
                        "main",
                        "main.pbs",
                        request,
                        "source",
                        new Position(0, 0),
                        new Position(0, 0));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        try (var bridge =
                new CodeHighlightContext(
                        context(
                                revision,
                                origin,
                                origin,
                                () -> {
                                    entered.countDown();
                                    try {
                                        assertTrue(release.await(5, TimeUnit.SECONDS));
                                        return true;
                                    } catch (InterruptedException interrupted) {
                                        Thread.currentThread().interrupt();
                                        throw new AssertionError(interrupted);
                                    }
                                }),
                        () -> {})) {
            var snapshot = bridge.capture(revision, cancelled::get).orElseThrow();
            var executor = Executors.newSingleThreadExecutor();
            try {
                var response =
                        executor.submit(() ->
                                CodeDocumentLinks.verifyVisit(
                                        bridge, snapshot, target, cancelled::get));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                cancelled.set(true);
                release.countDown();
                assertEquals(DefinitionStatus.STALE, response.get(5, TimeUnit.SECONDS).status());
            } finally {
                release.countDown();
                executor.shutdownNow();
            }
        }
    }

    private static ProjectHighlightContext context(
            ProjectDocuments.Document revision,
            ProjectHighlightSource origin,
            ProjectHighlightSource destination,
            BooleanSupplier verifyDisk) {
        return new ProjectHighlightContext() {
            @Override
            public Optional<ProjectHighlightView> capture(
                    ProjectDocuments.Document target, BooleanSupplier cancelled) {
                return Optional.of(
                        new ProjectHighlightView() {
                            public ProjectDocuments.Document target() {
                                return revision;
                            }

                            public ProjectHighlightSource targetSource() {
                                return origin;
                            }

                            public List<ProjectHighlightSource> sources() {
                                return List.of(origin, destination);
                            }

                            public boolean moduleSurfaceConfirmed(ProjectHighlightSource source) {
                                return source.equals(destination);
                            }
                        });
            }

            @Override
            public boolean isCurrent(ProjectHighlightView view) {
                return true;
            }

            @Override
            public boolean isCurrentOnDisk(ProjectHighlightView view, BooleanSupplier cancelled) {
                return verifyDisk.getAsBoolean();
            }

            @Override
            public AutoCloseable observe(Runnable changed) {
                return () -> {};
            }

            @Override
            public void close() {}
        };
    }
}
