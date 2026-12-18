package p.studio.compiler.workspaces.stages;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.*;
import p.studio.compiler.source.identifiers.FileId;

class FrontendDiagnosticProjectionTest {
    @Test
    void frontendProjectionMustRetainMessageRelatedAndParameters() {
        var original =
                new Diagnostic(
                        Severity.Error,
                        "E_SEM_FIXTURE",
                        DiagnosticPhase.STATIC_SEMANTICS,
                        "fixture",
                        Map.of("receiver", "Probe"),
                        "original message",
                        new Span(new FileId(2), 0, 3),
                        List.of(
                                new RelatedSpan(
                                        "declaration",
                                        new Span(new FileId(3), 8, 12),
                                        "declaration",
                                        "context")),
                        new DiagnosticContext(
                                null, null, null, FailureKind.UNKNOWN, Map.of("arity", 2)));
        var diagnostics = DiagnosticSink.empty();
        diagnostics.report(original);
        var issues = BuildingIssueSink.empty();
        new FrontendPhasePipelineStage().adaptDiagnostics(diagnostics, issues);
        var issue = issues.asCollection().iterator().next();
        assertTrue(issues.hasErrors());
        assertEquals("original message", issue.getMessage());
        assertEquals("static-semantics", issue.getPhase());
        assertEquals(Map.of("receiver", "Probe"), issue.getPlaceholders());
        assertEquals(Map.of("arity", 2), issue.getContext().parameters());
        assertEquals(FailureKind.PROGRAM_REJECTION, issue.getContext().failureKind());
        assertEquals("FrontendPhasePipelineStage", issue.getContext().stageId());
        assertEquals("declaration", issue.toDiagnostic().getRelated().getFirst().getRelation());
        assertNull(issue.getPc());
    }
}
