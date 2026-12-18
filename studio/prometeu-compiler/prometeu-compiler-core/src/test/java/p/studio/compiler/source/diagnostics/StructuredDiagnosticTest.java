package p.studio.compiler.source.diagnostics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;

class StructuredDiagnosticTest {
    @Test
    void backendPhaseMustRoundTripWithoutInventingASemanticPhase() {
        var issue =
                BuildingIssue.builder()
                        .error(true)
                        .code("MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT")
                        .phase("BACKEND_LOWER_TO_IRVM")
                        .message("ret mismatch")
                        .context(
                                DiagnosticContext.unknown()
                                        .withStage("BACKEND_LOWER_TO_IRVM")
                                        .withFailureKind(FailureKind.INTERNAL_FAILURE))
                        .build();
        var diagnostic = issue.toDiagnostic();
        assertEquals(DiagnosticPhase.UNKNOWN, diagnostic.getPhase());
        assertEquals("BACKEND_LOWER_TO_IRVM", diagnostic.getReportedPhase());
        assertEquals(issue.getPhase(), BuildingIssue.fromDiagnostic(diagnostic).getPhase());
        assertEquals(issue.getContext(), BuildingIssue.fromDiagnostic(diagnostic).getContext());
    }

    @Test
    void projectionMustPreservePhaseParametersRelatedAndLongSpan() {
        var span = new Span(new FileId(2), 0, (long) Integer.MAX_VALUE + 12);
        var related =
                new RelatedSpan(
                        "declared here", new Span(new FileId(3), 20, 25), "declaration", "context");
        var context =
                new DiagnosticContext(
                        "FrontendPhasePipelineStage",
                        null,
                        null,
                        FailureKind.PROGRAM_REJECTION,
                        Map.of("argument", 7));
        var original =
                new Diagnostic(
                        Severity.Error,
                        "E_SEM_TEST",
                        DiagnosticPhase.STATIC_SEMANTICS,
                        "semantic.test",
                        Map.of("name", "value"),
                        "Original message",
                        span,
                        List.of(related),
                        context);
        var issue = BuildingIssue.fromDiagnostic(original);
        var projected = issue.toDiagnostic();
        assertEquals(0, issue.getStart());
        assertSame(span, projected.getSpan());
        assertEquals(original.getPhase(), projected.getPhase());
        assertEquals(original.getCode(), projected.getCode());
        assertEquals(original.getMessage(), projected.getMessage());
        assertEquals(original.getTemplateId(), projected.getTemplateId());
        assertEquals(original.getPlaceholders(), projected.getPlaceholders());
        assertEquals(context, projected.getContext());
        assertEquals("declaration", projected.getRelated().getFirst().getRelation());
        assertEquals("context", projected.getRelated().getFirst().getRole());
    }

    @Test
    void provenanceMustRemainIndependentFromAvailability() {
        var zero = new Span(new FileId(0), 0, 1);
        assertEquals("detection", SourceAttribution.source(zero).role());
        assertEquals("context", SourceAttribution.generated(zero).role());
        assertEquals("generated-without-anchor", SourceAttribution.generated(null).absenceReason());
        assertEquals("unknown", SourceAttribution.source(Span.none()).originKind());
        assertEquals("function", SourceAttribution.function(zero).locationKind());
        assertEquals("context", SourceAttribution.function(zero).role());
        assertThrows(
                IllegalArgumentException.class,
                () -> new SourceAttribution("generated", "instruction", "detection", zero, null));
    }

    @Test
    void structuredParametersMustBeCopiedRecursively() {
        var list = new ArrayList<>(List.of("before"));
        var parameters = new HashMap<String, Object>();
        parameters.put("values", list);
        var context = new DiagnosticContext(null, null, null, null, parameters);
        list.clear();
        parameters.clear();
        assertEquals(List.of("before"), context.parameters().get("values"));
        assertThrows(UnsupportedOperationException.class, () -> context.parameters().put("x", 1));
    }

    @Test
    void failuresMustKeepIndependentFileIdsAfterTablesAreCleared() {
        var left = table("left");
        var right = table("right");
        var issues =
                new ArrayList<>(
                        List.of(BuildingIssue.builder().error(true).code("E_SEM_TEST").build()));
        var a =
                new BuildException(
                        "rejected", null, issues, "analyze", SourceReference.snapshot(left));
        var b =
                new BuildException(
                        "rejected", null, issues, "analyze", SourceReference.snapshot(right));
        left.clear();
        right.clear();
        issues.clear();
        assertEquals("/left/main.pbs", a.getSourceReferences().get(0).canonicalPath());
        assertEquals("/right/main.pbs", b.getSourceReferences().get(0).canonicalPath());
        assertEquals(1, a.getDiagnostics().size());
        assertTrue(a.hasDiagnosticPayload());
        assertThrows(UnsupportedOperationException.class, () -> a.getSourceReferences().clear());
        assertFalse(new BuildException("legacy").hasDiagnosticPayload());
        assertFalse(
                new BuildException("legacy", new IllegalStateException()).hasDiagnosticPayload());
    }

    private FileTable table(String root) {
        var files = new FileTable(1);
        files.register(
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("main.pbs"),
                        Path.of("/" + root + "/main.pbs"),
                        0,
                        0,
                        path ->
                                () -> {
                                    throw new AssertionError(
                                            "identity snapshots must not read live source");
                                }));
        return files;
    }
}
