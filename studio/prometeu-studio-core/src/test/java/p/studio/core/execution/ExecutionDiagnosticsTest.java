package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;

class ExecutionDiagnosticsTest {
    private static final String RUN = "1".repeat(32), NEXT = "2".repeat(32), SHA = "a".repeat(64);
    private static final String TEXT = "// á 😀\r\nfn crash() { let value = 1 / 0; }\n";

    @Test
    void debugSourceCatalogueUsesTheAdmittedImageAndPositionsMatchEditorLineEndings() {
        String text = "\ufefffirst\rsecond\r\n😀x\nlast";
        var ref = new CodeDocumentRef(CodeDocumentRef.Kind.GENERATED, "@generated/main.pbs");
        var source =
                new ExecutionSources.Source(
                        7,
                        0,
                        "/virtual/source.pbs",
                        ref.value(),
                        "generated",
                        ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8)),
                        text,
                        ref);
        var capture = new ExecutionSources("build", SHA, Map.of(7, source));
        try (var session = new DefaultExecutionSession()) {
            session.beginPreparationCycle();
            session.prepareSources(RUN, capture);
            assertNull(session.snapshot().debugSources());
            session.admitSources(RUN, SHA);
            assertEquals(
                    new ExecutionSnapshot.DebugSources(RUN, SHA, List.of(source)),
                    session.snapshot().debugSources());
            int offset =
                    text.substring(0, text.indexOf('x')).getBytes(StandardCharsets.UTF_8).length;
            var excerpt =
                    ExecutionExcerpts.resolveDebug(fault(RUN, SHA, offset, offset + 1), capture)
                            .excerpt();
            assertEquals(3, excerpt.line());
            assertEquals(3, excerpt.column());
            assertEquals(source, excerpt.source());
            assertEquals("first\nsecond\n😀x\nlast", excerpt.text());
            var normal = ExecutionExcerpts.resolve(fault(RUN, SHA, offset, offset + 1), capture);
            assertNull(normal.excerpt().source());
            session.beginPreparationCycle();
            assertNull(session.snapshot().debugSources());
        }
    }

    @Test
    void sourceReferencesDoNotReduceExistingCaptureBudget() {
        String path = "/virtual/generated/source.pbs", logical = "@generated/source.pbs";
        String full = "a".repeat(ExecutionSources.MAX_FILE_BYTES);
        int metadata =
                "build".length() + SHA.length() + 16 + 4 * (path.length() + logical.length() + 128);
        String last = full.substring(metadata);
        var sources = new HashMap<Integer, ExecutionSources.Source>();
        var ref = new CodeDocumentRef(CodeDocumentRef.Kind.GENERATED, logical);
        for (int i = 0; i < 4; i++) {
            var text = i == 3 ? last : full;
            sources.put(
                    i,
                    new ExecutionSources.Source(
                            i,
                            0,
                            path,
                            logical,
                            "generated",
                            ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8)),
                            text,
                            ref));
        }
        assertEquals(4, new ExecutionSources("build", SHA, sources).sources().size());
    }

    private static ExecutionSources sources() {
        return new ExecutionSources(
                "build",
                SHA,
                Map.of(
                        7,
                        new ExecutionSources.Source(
                                7,
                                0,
                                "/virtual/source.pbs",
                                "@generated/main.pbs",
                                "generated",
                                ExecutionSources.digest(TEXT.getBytes(StandardCharsets.UTF_8)),
                                TEXT)));
    }

    private static RuntimeDiagnostic fault(String run, String sha, int start, int end) {
        return new RuntimeDiagnostic(
                run,
                sha,
                "vm_trap",
                "division by zero",
                1L,
                2L,
                3L,
                new RuntimeDiagnostic.Span(7, start, end),
                false,
                Map.of());
    }

    @Test
    void retainedExecutionSurvivesFailedPreparationAndLateCallbacksCannotReplaceIt() {
        var session = new DefaultExecutionSession();
        session.beginPreparationCycle();
        session.prepareSources(RUN, sources());
        session.admitSources(RUN, SHA);
        session.transitionToConnecting();
        session.transitionToRunning();
        int offset =
                TEXT.substring(0, TEXT.indexOf("1 / 0")).getBytes(StandardCharsets.UTF_8).length;
        session.recordDiagnostic(fault(RUN, SHA, offset, offset + 5));
        session.transitionToRuntimeFailed();
        var first = session.snapshot().diagnostics().getFirst();
        assertEquals(2, first.excerpt().line());
        assertTrue(first.excerpt().text().contains("1 / 0"));
        assertEquals("available", first.excerpt().availability());
        session.beginPreparationCycle();
        session.prepareSources(NEXT, sources());
        session.discardCandidate(NEXT);
        session.transitionToPrepareFailed();
        assertEquals(first, session.snapshot().diagnostics().getFirst());
        session.recordDiagnostic(fault(NEXT, SHA, 0, 1));
        assertEquals(1, session.snapshot().diagnostics().size());
        session.beginPreparationCycle();
        session.prepareSources(NEXT, sources());
        session.admitSources(NEXT, SHA);
        assertTrue(session.snapshot().diagnostics().isEmpty());
        session.recordDiagnostic(fault(RUN, SHA, offset, offset + 5));
        assertTrue(session.snapshot().diagnostics().isEmpty());
        session.close();
        session.recordDiagnostic(fault(NEXT, SHA, 0, 1));
        assertTrue(session.snapshot().diagnostics().isEmpty());
    }

    @Test
    void digestAndUtf8BoundariesMustMatchBeforeShowingLocation() {
        var session = new DefaultExecutionSession();
        session.prepareSources(RUN, sources());
        assertThrows(IllegalStateException.class, () -> session.admitSources(RUN, "b".repeat(64)));
        assertEquals(
                "program-not-confirmed",
                ExecutionExcerpts.resolve(fault(RUN, "b".repeat(64), 0, 1), sources())
                        .excerpt()
                        .availability());
        int inside = TEXT.indexOf('á');
        assertEquals(
                "invalid-span",
                ExecutionExcerpts.resolve(fault(RUN, SHA, inside + 1, inside + 2), sources())
                        .excerpt()
                        .availability());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ExecutionSources.Source(0, 0, "x", "x", "source", SHA, TEXT));
    }

    @Test
    void excerptsStayWithinSevenLinesAndEightKiBAndKeepTheFaultInView() {
        String text =
                "before\n".repeat(8)
                        + "😀".repeat(4000)
                        + "1 / 0"
                        + "é".repeat(10000)
                        + "\r\n"
                        + "after\n".repeat(8);
        var sources =
                new ExecutionSources(
                        "build",
                        SHA,
                        Map.of(
                                7,
                                new ExecutionSources.Source(
                                        7,
                                        0,
                                        "/virtual/x",
                                        "@generated/x",
                                        "generated",
                                        ExecutionSources.digest(
                                                text.getBytes(StandardCharsets.UTF_8)),
                                        text)));
        int offset =
                text.substring(0, text.indexOf("1 / 0")).getBytes(StandardCharsets.UTF_8).length;
        var resolved =
                ExecutionExcerpts.resolve(fault(RUN, SHA, offset, offset + 5), sources).excerpt();
        assertEquals("available", resolved.availability());
        assertEquals(9, resolved.line());
        assertEquals(8001, resolved.column());
        assertTrue(resolved.text().contains("1 / 0"));
        assertTrue(resolved.truncated());
        assertTrue(resolved.text().lines().count() <= 7);
        assertTrue(resolved.text().getBytes(StandardCharsets.UTF_8).length <= 8192);
        assertFalse(resolved.text().contains("\ufffd"));
    }
}
