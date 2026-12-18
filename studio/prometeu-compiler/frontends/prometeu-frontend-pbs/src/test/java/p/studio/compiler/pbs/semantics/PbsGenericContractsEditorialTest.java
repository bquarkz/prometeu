package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsDocumentFormatter;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsGenericContractsEditorialTest {
    @Test
    void importedAliasesNavigateToOriginsAndShowCanonicalArguments() {
        String provider =
                "declare struct Enemy() {} declare contract Echo<T> { fn echo(value: T) -> T; }";
        String source =
                """
                import { Echo as Policy, Enemy as Opponent } from @sdk:policy;
                fn use(reader: Policy<Opponent>) {}
                """;
        var diagnostics = DiagnosticSink.empty();
        var providerId = new FileId(1);
        var localId = new FileId(2);
        var remote =
                PbsParser.parse(
                        PbsLexer.lex(provider, providerId, diagnostics),
                        providerId,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY);
        var local =
                PbsParser.parse(
                        PbsLexer.lex(source, localId, diagnostics),
                        localId,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY);
        assertFalse(
                diagnostics.hasErrors(),
                () -> diagnostics.stream().map(d -> d.getMessage()).toList().toString());
        var enemy = remote.topDecls().get(0);
        var contract = remote.topDecls().get(1);
        var supplemental =
                ReadOnlyList.wrap(
                        List.<PbsAst.TopDecl>of(
                                new PbsAst.TypeBindingDecl("Opponent", enemy, local.span()),
                                new PbsAst.TypeBindingDecl("Policy", contract, local.span())));
        var service = new PbsEditorialSupportService();
        int application = source.indexOf("Policy<");
        assertEquals(
                contract.span(),
                service.definition(source, local, supplemental, application).getFirst().span());
        assertEquals(
                enemy.span(),
                service.definition(source, local, supplemental, application + 7).getFirst().span());
        var hover = service.hover(source, local, supplemental, application).orElseThrow();
        assertEquals("Echo<Enemy>", hover.displayName());
        assertEquals("echo(value: Enemy) -> Enemy", hover.signatures().getFirst().label());
    }

    @Test
    void parameterNavigationAndInstantiatedPresentationShareTheCompilerModel() {
        String source =
                """
                declare contract Echo<T> { fn echo(value: T) -> T; }
                fn demo(reader: Echo<int>) -> int { return reader.echo(42); }
                """;
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, id, diagnostics),
                        id,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY);
        assertFalse(diagnostics.hasErrors());
        var service = new PbsEditorialSupportService();
        int parameterUse = source.indexOf("value: T") + 7;
        var definition = service.definition(source, ast, ReadOnlyList.empty(), parameterUse);
        assertEquals(source.indexOf("<T>") + 1, definition.getFirst().span().getStart());
        assertTrue(
                service.hover(source, ast, ReadOnlyList.empty(), parameterUse)
                        .orElseThrow()
                        .detail()
                        .contains("type parameter"));
        var application =
                service.hover(source, ast, ReadOnlyList.empty(), source.indexOf("Echo<int>"));
        assertEquals("Echo<int>", application.orElseThrow().displayName());
        assertEquals(
                "echo(value: int) -> int",
                application.orElseThrow().signatures().getFirst().label());
        int call = source.indexOf("reader.echo");
        assertTrue(
                service.completion(source, ast, ReadOnlyList.empty(), call + 7).stream()
                        .anyMatch(c -> c.label().equals("echo") && c.detail().contains("int")));
        assertEquals(
                "echo(value: int) -> int",
                service.signatureHelp(source, ast, ReadOnlyList.empty(), source.indexOf("42)"))
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label());
        assertFalse(service.definition(source, ast, ReadOnlyList.empty(), call + 7).isEmpty());
        var formatted = PbsDocumentFormatter.format(source);
        assertEquals(formatted, PbsDocumentFormatter.format(formatted));
        var formattedDiagnostics = DiagnosticSink.empty();
        PbsParser.parse(
                PbsLexer.lex(formatted, id, formattedDiagnostics),
                id,
                formattedDiagnostics,
                PbsParser.ParseMode.ORDINARY);
        assertFalse(formattedDiagnostics.hasErrors());
    }
}
