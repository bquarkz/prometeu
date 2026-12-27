package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.ExecutionDiagnostic.Excerpt;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.execution.ExecutionSources.Source;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;

class CodeExecutionSourceTest {
    @Test
    void opensInstalledSourceByCatalogueIdentityAndChecksTheCompiledRevision() {
        var source = source("sdk", "@sdk/math.pbs", CodeDocumentRef.Kind.INSTALLED, "sdk:math");
        var excerpt = excerpt(source, source.sha256(), "available");

        assertSame(source, CodeExecutionSource.confirmed(excerpt));
        assertEquals(
                new ProjectSourceReader.InstalledSource("sdk:math"),
                CodeExecutionSource.openRequest(source));
        assertTrue(matches(excerpt, source.reference(), source.sha256()));
        assertFalse(matches(excerpt, source.reference(), "older"));
        assertFalse(
                matches(
                        excerpt,
                        new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, "core:math"),
                        source.sha256()));
        assertNull(CodeExecutionSource.confirmed(excerpt(source, "older", "available")));
        assertNull(CodeExecutionSource.confirmed(excerpt(source, source.sha256(), "unavailable")));
    }

    @Test
    void dependencyAndGeneratedViewsUseFullCapturedTextAtTheCompiledRevision() {
        var dependency =
                source(
                        "dependency",
                        "@lib/math.pbs",
                        CodeDocumentRef.Kind.SOLUTION,
                        "/deps/math.pbs");
        var generated =
                source(
                        "generated",
                        "@generated/main.pbs",
                        CodeDocumentRef.Kind.GENERATED,
                        "@generated/main.pbs");
        for (var source : new Source[] {dependency, generated}) {
            var excerpt = excerpt(source, source.sha256(), "available");
            assertTrue(CodeExecutionSource.capturedTab(CodeExecutionSource.confirmed(excerpt)));
            assertEquals("fn main() {}\n", CodeExecutionSource.capturedText(source));
            assertTrue(matches(excerpt, source.reference(), source.sha256()));
        }
        assertNull(CodeExecutionSource.openRequest(generated));
    }

    @Test
    void matchesCompiledSolutionSourceInAnAlreadyOpenFilesTab() {
        var source =
                source(
                        "source",
                        "src/main.pbs",
                        CodeDocumentRef.Kind.SOLUTION,
                        "/project/src/main.pbs");
        var excerpt = excerpt(source, source.sha256(), "available");
        var tab = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "src/main.pbs");
        assertTrue(
                CodeExecutionSource.matches(
                        excerpt,
                        tab,
                        source.sha256(),
                        ProjectSourceReader.Origin.PROJECT,
                        "local:/project/src/main.pbs",
                        tab.value()));
        assertFalse(
                CodeExecutionSource.matches(
                        excerpt,
                        tab,
                        source.sha256(),
                        ProjectSourceReader.Origin.PROJECT,
                        "local:/other/src/main.pbs",
                        tab.value()));
        assertFalse(
                CodeExecutionSource.matches(
                        excerpt,
                        tab,
                        "older",
                        ProjectSourceReader.Origin.PROJECT,
                        "local:/project/src/main.pbs",
                        tab.value()));
    }

    @Test
    void replacingGeneratedTextDoesNotReuseTheObsoleteTab() {
        var old =
                source(
                        "generated",
                        "@generated/main.pbs",
                        CodeDocumentRef.Kind.GENERATED,
                        "@generated/main.pbs");
        String text = "fn changed() {}\n";
        String sha256 = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var replacement =
                new Source(
                        old.fileId(),
                        old.projectId(),
                        old.path(),
                        old.logicalPath(),
                        old.kind(),
                        sha256,
                        text,
                        old.reference());

        assertNotEquals(
                CodeExecutionSource.capturedTabId(old),
                CodeExecutionSource.capturedTabId(replacement));
        assertFalse(
                matches(excerpt(replacement, sha256, "available"), old.reference(), old.sha256()));
    }

    @Test
    void capturedTabUsesTheBuildLanguageEvenWithAnIdenticalPathAndRevision() {
        var old = source("generated", "main.pbs", CodeDocumentRef.Kind.GENERATED, "main.pbs");
        var replacement =
                new Source(
                        old.fileId(),
                        old.projectId(),
                        old.path(),
                        old.logicalPath(),
                        old.kind(),
                        old.sha256(),
                        old.text(),
                        old.reference(),
                        "another-language");

        assertNotEquals(
                CodeExecutionSource.capturedTabId(old),
                CodeExecutionSource.capturedTabId(replacement));
    }

    private static boolean matches(Excerpt excerpt, CodeDocumentRef reference, String revision) {
        return CodeExecutionSource.matches(excerpt, reference, revision, null, null, null);
    }

    private static Source source(
            String kind, String path, CodeDocumentRef.Kind refKind, String ref) {
        String text = "\ufefffn main() {}\r\n";
        String sha256 = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        return new Source(1, 0, path, path, kind, sha256, text, new CodeDocumentRef(refKind, ref));
    }

    private static Excerpt excerpt(Source source, String revision, String availability) {
        return new Excerpt(
                "build",
                source.logicalPath(),
                source.kind(),
                revision,
                1,
                1,
                "fn",
                true,
                availability,
                source);
    }
}
