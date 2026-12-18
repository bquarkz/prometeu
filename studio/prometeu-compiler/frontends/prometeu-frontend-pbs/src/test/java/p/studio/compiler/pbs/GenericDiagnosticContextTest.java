package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.*;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class GenericDiagnosticContextTest {
    @Test
    void specializationWrapperPreservesDetectorAndReportedPhase() {
        var span = new Span(new FileId(0), 0, 4);
        var declaration =
                new PbsAst.HostDecl("Fixture", ReadOnlyList.empty(), ReadOnlyList.empty(), span);
        var application =
                new PbsAst.ApplicationOrigin(
                        declaration, ReadOnlyList.empty(), "fixture", "Fixture<int>", span);
        var original =
                DiagnosticDescriptions.attach(
                        new Diagnostic(
                                Severity.Error,
                                "E_SEM_UNSUPPORTED_LOWERING",
                                "failed",
                                span,
                                List.of()),
                        "pbs.lowering.call-resolution",
                        Map.of("requestedSymbol", "probe", "argumentCount", 0),
                        FailureKind.PROGRAM_REJECTION);
        var sink = DiagnosticSink.empty();
        PbsGenericDiagnostics.forOrigin(application, sink).report(original);
        var output = sink.asCollection().iterator().next();
        assertEquals(original.getContext(), output.getContext());
        assertEquals(original.getReportedPhase(), output.getReportedPhase());
        assertEquals(original.getCode(), output.getCode());
        assertEquals(2, output.getRelated().size());
        assertTrue(output.getMessage().contains("Fixture<int>"));
    }
}
