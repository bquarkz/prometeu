package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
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
import p.studio.language.api.CallHierarchyEdge;
import p.studio.language.api.CallHierarchyResult;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;

class CodeCallHierarchyTest {
    @Test
    void groupsDistinctCallSitesAndRejectsAnUncapturedEdge() throws Exception {
        var request = new ProjectSourceReader.FileEntry("src/main.pbs");
        var installed = new ProjectSourceReader.InstalledSource("sdk-math");
        var raw = "\ufeff😀\r\nmain f() f()";
        var text = "😀\nmain f() f()";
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
                        Path.of("sdk/math/interface.pbs"),
                        "f",
                        "SDK",
                        "interface.pbs",
                        "pbs",
                        true,
                        "sdk",
                        List.of("math"),
                        ProjectHighlightSourceRole.SOURCE,
                        Optional.of("sdk-math"),
                        Optional.of(installed),
                        Optional.empty());
        var caller = target(origin.path(), 5, 9, "main");
        var callee = target(destination.path(), 0, 1, "f");
        var first = target(origin.path(), 10, 11, "f");
        var second = target(origin.path(), 14, 15, "f");
        var absent = target(Path.of("different/interface.pbs"), 0, 1, "f");
        try (var bridge =
                new CodeHighlightContext(
                        CodeDocumentLinksTest.context(revision, origin, destination, () -> true),
                        () -> {})) {
            var input = new CodeConsultationInput(null, revision, request, "pbs", text, true);
            var result =
                    CodeCallHierarchy.resolve(
                            input,
                            3,
                            bridge,
                            (capture, cancelled) -> {
                                assertEquals(5, capture.offsetUtf16());
                                return new CallHierarchyResult(
                                        DeclarationStatus.FOUND,
                                        List.of(caller),
                                        List.of(
                                                new CallHierarchyEdge(caller, callee, first),
                                                new CallHierarchyEdge(caller, callee, first),
                                                new CallHierarchyEdge(caller, callee, second),
                                                new CallHierarchyEdge(caller, absent, second)));
                            },
                            new AtomicBoolean());
            assertNotNull(result);
            assertEquals(DeclarationStatus.PARTIAL, result.status());
            var root = result.roots().getFirst();
            var graph = result.graph();
            var outbound = graph.branches(root, CodeCallHierarchyGraph.Direction.OUTGOING);
            assertEquals(1, outbound.size());
            var child = outbound.getFirst();
            assertEquals(installed, graph.destination(child.target()).target().request());
            assertEquals(
                    List.of(
                            CodeCallHierarchyGraph.Key.of(first),
                            CodeCallHierarchyGraph.Key.of(second)),
                    child.sites());
            var inbound = graph.branches(child.target(), CodeCallHierarchyGraph.Direction.INCOMING);
            assertEquals(root, inbound.getFirst().target());
            assertEquals(child.sites(), inbound.getFirst().sites());
            var cancelled = new AtomicBoolean();
            assertNull(
                    CodeCallHierarchy.resolve(
                            input,
                            3,
                            bridge,
                            (capture, token) -> {
                                cancelled.set(true);
                                return new CallHierarchyResult(
                                        DeclarationStatus.FOUND, List.of(caller), List.of());
                            },
                            cancelled));
            assertNull(
                    CodeCallHierarchy.resolve(
                            input,
                            1,
                            bridge,
                            (capture, token) -> {
                                throw new AssertionError("Invalid UTF-16 boundary");
                            },
                            new AtomicBoolean()));
        }
    }

    @Test
    void acceptsVerifiedAdmissionAfterItInvalidatesTheRenderedCapture() throws Exception {
        var request = new ProjectSourceReader.FileEntry("src/calls.pbs");
        var revision =
                new ProjectDocuments.Document(
                        "calls", "src/calls.pbs", "pbs", null, 0, "calls", false, true);
        var source =
                new ProjectHighlightSource(
                        Path.of("src/calls.pbs"),
                        "calls",
                        "PROJECT",
                        "calls.pbs",
                        "pbs",
                        false,
                        "project",
                        List.of(),
                        ProjectHighlightSourceRole.SOURCE);
        var delegate = CodeDocumentLinksTest.context(revision, source, source, () -> true);
        var admitted = new AtomicBoolean();
        var dialogOpen = new AtomicBoolean(true);
        var context =
                new ProjectHighlightContext() {
                    @Override
                    public Optional<ProjectHighlightView> capture(
                            ProjectDocuments.Document target, BooleanSupplier cancelled) {
                        return delegate.capture(target, cancelled);
                    }

                    @Override
                    public boolean isCurrent(ProjectHighlightView view) {
                        return !admitted.get();
                    }

                    @Override
                    public boolean isCurrentOnDisk(
                            ProjectHighlightView view, BooleanSupplier cancelled) {
                        return !admitted.get();
                    }

                    @Override
                    public boolean isCurrentAfterOpening(
                            ProjectHighlightView view,
                            ProjectHighlightSource openedSource,
                            ProjectDocuments.Document opened) {
                        return admitted.get()
                                && source.equals(openedSource)
                                && revision.equals(opened);
                    }

                    @Override
                    public AutoCloseable observe(Runnable changed) {
                        return () -> {};
                    }

                    @Override
                    public void close() {}
                };
        try (var bridge = new CodeHighlightContext(context, () -> {})) {
            var snapshot = bridge.capture(revision, () -> false).orElseThrow();
            var view = bridge.view(snapshot).orElseThrow();
            var target =
                    new DefinitionTarget(
                            "calls",
                            "calls.pbs",
                            request,
                            "calls",
                            new Position(0, 0),
                            new Position(0, 5));
            var query =
                    CodeNavigation.capturedTargetQuery(
                            target, source, bridge, snapshot, view, dialogOpen::get);
            assertTrue(query.current());
            admitted.set(true);
            assertFalse(query.current());
            assertTrue(query.currentAfterOpening("calls", revision));
            assertFalse(query.currentAfterOpening("different", revision));
            dialogOpen.set(false);
            assertFalse(query.currentAfterOpening("calls", revision));
        }
    }

    private static DeclarationTarget target(Path source, int start, int end, String label) {
        return new DeclarationTarget(source, start, end, label, DeclarationTargetKind.DECLARATION);
    }
}
