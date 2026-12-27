package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendDiagnostic;
import p.studio.compiler.services.FrontendDiagnosticSnapshot;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendQuickFixProvider.Problem;
import p.studio.compiler.services.FrontendQuickFixProvider.Status;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;

class PbsFrontendQuickFixProviderTest {
    private final PbsFrontendQuickFixProvider provider = new PbsFrontendQuickFixProvider();

    @Test
    void insertsSemicolonBeforeCommentUsingActualPublishedDiagnosticAndUtf16() {
        var source =
                source("fn sample() -> int {\r\n  // 😀\r\n  return 1 // explanation\r\n}", false);
        var problem = missingSemicolon(source);
        var unrelated =
                new Problem(
                        1,
                        "other",
                        problem.code(),
                        problem.phase(),
                        "other.template",
                        problem.parameters(),
                        problem.startUtf16(),
                        problem.endUtf16());
        var result = provider.resolve(source, List.of(unrelated, problem), () -> false);
        assertEquals(Status.COMPLETE, result.status());
        assertEquals(1, result.repairs().size());
        var repair = result.repairs().getFirst();
        assertEquals(problem, repair.problem());
        assertEquals(source.text().indexOf("1 //") + 1, repair.startUtf16());
        assertEquals(repair.startUtf16(), repair.endUtf16());
        assertEquals(";", repair.replacement());
        var fixed = source(source.text().replace("1 //", "1; //"), false);
        assertTrue(diagnostics(fixed).isEmpty());
        assertTrue(provider.resolve(fixed, List.of(problem), () -> false).repairs().isEmpty());
    }

    @Test
    void duplicateAttributeRepairRequiresMatchingDiagnosticRangeAndKeepsFirstAttribute() {
        var first = "[Doc(markdown = \"\"\"\nOlá 😀\n\"\"\")]";
        var second = "[Doc(markdown = \"\"\"\nDuplicate\n\"\"\")]";
        var source = source(first + "\n" + second + "\nfn sample() -> void { return; }", false);
        int start = first.length() + 1;
        int end = start + second.length();
        var code = "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE";
        var result =
                provider.resolve(
                        source,
                        List.of(
                                new Problem(
                                        0,
                                        "first",
                                        code,
                                        "static-semantics",
                                        code,
                                        Map.of(),
                                        0,
                                        first.length()),
                                new Problem(
                                        1,
                                        "second",
                                        code,
                                        "static-semantics",
                                        code,
                                        Map.of(),
                                        start,
                                        end)),
                        () -> false);
        assertEquals(1, result.repairs().size());
        var edit = result.repairs().getFirst();
        assertEquals(start, edit.startUtf16());
        assertEquals(end, edit.endUtf16());
        assertEquals("", edit.replacement());
    }

    @Test
    void closesUnterminatedBlockAtEndOfFileWithoutExtendingLineComment() {
        var source = source("fn sample() -> int { return 1; // " + "explain ".repeat(20), false);
        var problem = expectedToken(source, "Expected '}' to end block");
        var result = provider.resolve(source, List.of(problem), () -> false);
        assertEquals(1, result.repairs().size());
        var repair = result.repairs().getFirst();
        assertEquals(source.text().length(), repair.startUtf16());
        assertEquals("\n}", repair.replacement());
        assertTrue(diagnostics(source(source.text() + repair.replacement(), false)).isEmpty());
    }

    @Test
    void reportsReadOnlyAndHonorsCancellation() {
        var source = source("fn sample() -> int { return 1 }", true);
        var problems = List.of(missingSemicolon(source));
        assertEquals(Status.UNAVAILABLE, provider.resolve(source, problems, () -> false).status());
        assertThrows(
                CancellationException.class, () -> provider.resolve(source, problems, () -> true));
    }

    private static Problem missingSemicolon(FrontendSourceDocument source) {
        return expectedToken(source, "Expected ';' after ");
    }

    private static Problem expectedToken(FrontendSourceDocument source, String message) {
        var diagnostic =
                diagnostics(source).stream()
                        .filter(d -> d.code().equals("E_PARSE_EXPECTED_TOKEN"))
                        .filter(d -> d.message().startsWith(message))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError(diagnostics(source)));
        var location = diagnostic.location().orElseThrow();
        return new Problem(
                0,
                diagnostic.identity(),
                diagnostic.code(),
                diagnostic.phase(),
                diagnostic.messageTemplate(),
                diagnostic.parameters(),
                location.startOffset(),
                location.endOffset());
    }

    private static List<FrontendDiagnostic> diagnostics(FrontendSourceDocument source) {
        return new PbsFrontendDiagnosticProvider()
                .analyze(
                        new FrontendDiagnosticSnapshot(source, List.of(source), "capture", false),
                        () -> false)
                .diagnostics();
    }

    private static FrontendSourceDocument source(String text, boolean readOnly) {
        return new FrontendSourceDocument(
                Path.of("src/sample.pbs"),
                text,
                "PROJECT",
                "sample.pbs",
                "pbs",
                readOnly,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                null,
                List.of(),
                FrontendSourceRole.SOURCE);
    }
}
