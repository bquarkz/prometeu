package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.PbsInstantiationBudget;
import p.studio.compiler.pbs.PbsRomModels;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsEditorialCancellationTest {
    @Test
    void modelConstructionCanBeCancelledDuringDeclarationCollection() {
        var source = "struct A {} struct B {}";
        var id = new FileId(1);
        var diagnostics = DiagnosticSink.empty();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        var calls = new int[1];
        assertThrows(
                CancellationException.class,
                () ->
                        PbsFlowSemanticSupport.Model.from(
                                ast,
                                ReadOnlyList.empty(),
                                FESurfaceContext.empty(),
                                diagnostics,
                                () -> {
                                    if (++calls[0] == 3) throw new CancellationException();
                                }));
    }

    @Test
    void hoverResolutionPropagatesCancellation() {
        var source = "fn f() {}";
        var id = new FileId(1);
        var diagnostics = DiagnosticSink.empty();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        var cancelled = new boolean[1];
        var resolver =
                new PbsEditorialSupportService()
                        .hoverResolver(
                                source,
                                ast,
                                ReadOnlyList.empty(),
                                FESurfaceContext.empty(),
                                () -> {
                                    if (cancelled[0]) throw new CancellationException();
                                });
        cancelled[0] = true;
        assertThrows(CancellationException.class, () -> resolver.apply(source.indexOf("f")));
    }

    @Test
    void preprocessingHonorsCancellation() {
        var source = "struct A {} struct B {}";
        var id = new FileId(1);
        var diagnostics = DiagnosticSink.empty();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        Runnable cancelled =
                () -> {
                    throw new CancellationException();
                };
        assertThrows(
                CancellationException.class,
                () -> new PbsRomModels(ast, ReadOnlyList.empty(), cancelled));
        assertThrows(
                CancellationException.class,
                () ->
                        new PbsContractTypes(
                                ast,
                                ReadOnlyList.empty(),
                                diagnostics,
                                new PbsInstantiationBudget(diagnostics),
                                cancelled));
        assertThrows(
                CancellationException.class,
                () ->
                        new PbsGenericInstantiation(
                                List.of(
                                        new PbsGenericInstantiation.Source(
                                                ast, ReadOnlyList.empty())),
                                diagnostics,
                                FESurfaceContext.empty(),
                                cancelled));
    }
}
