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

class PbsGenericStructsEditorialTest {
    private PbsAst.File parse(String source, int id) {
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(id);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, file, diagnostics),
                        file,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY);
        assertFalse(diagnostics.hasErrors(), diagnostics.toString());
        return ast;
    }

    @Test
    void symbolicNavigationAndConcreteSignaturesShareSourceOrigins() {
        var source =
                """
                declare struct Box<T>(value: T) { fn get() -> T { return this.value; } }
                fn identity<U>(value: U) -> U { return value; }
                fn demo() -> int {
                    let box: Box<int> = new Box<int>(42);
                    let copy = identity<int>(42);
                    return box.get();
                }
                """;
        var ast = parse(source, 0);
        var service = new PbsEditorialSupportService();
        var empty = ReadOnlyList.<PbsAst.TopDecl>empty();
        var parameter = service.definition(source, ast, empty, source.indexOf("value: T") + 7);
        assertEquals(source.indexOf("<T>") + 1, parameter.getFirst().span().getStart());
        assertTrue(
                service.hover(source, ast, empty, source.indexOf("value: T") + 7)
                        .orElseThrow()
                        .detail()
                        .contains("type parameter"));
        var hover = service.hover(source, ast, empty, source.indexOf("Box<int>"));
        assertEquals("Box<int>", hover.orElseThrow().displayName());
        assertEquals("get() -> int", hover.orElseThrow().signatures().getFirst().label());
        int member = source.indexOf("box.get") + 4;
        assertTrue(
                service.completion(source, ast, empty, member).stream()
                        .anyMatch(c -> c.label().equals("get") && c.detail().contains("int")));
        assertFalse(service.definition(source, ast, empty, member).isEmpty());
        assertEquals(
                "identity<int>(value: int) -> int",
                service.signatureHelp(source, ast, empty, source.indexOf("identity<int>(42") + 14)
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label());
        var usages = service.references(source, ast, empty, source.indexOf("<T>") + 1);
        assertTrue(usages.size() >= 3);
        int symbolicMember = source.indexOf("this.value") + 5;
        assertTrue(
                service.completion(source, ast, empty, symbolicMember).stream()
                        .anyMatch(c -> c.label().equals("value") && c.detail().equals("T")));
        assertEquals("T", service.hover(source, ast, empty, symbolicMember).orElseThrow().detail());
        var formatted = PbsDocumentFormatter.format(source);
        parse(formatted, 0);
        assertEquals(formatted, PbsDocumentFormatter.format(formatted));
    }

    @Test
    void importedGenericAliasesKeepCanonicalPresentationAndDefinitionSpans() {
        var remote =
                parse(
                        "declare struct Box<T>(value: T) { fn get() -> T { return this.value; } }",
                        1);
        var source =
                "import { Box as Package } from @sdk:boxes; fn demo(box: Package<int>) -> int { return box.get(); }";
        var ast = parse(source, 2);
        var supplemental =
                ReadOnlyList.wrap(
                        List.<PbsAst.TopDecl>of(
                                new PbsAst.TypeBindingDecl(
                                        "Package", remote.topDecls().getFirst(), ast.span())));
        var service = new PbsEditorialSupportService();
        assertEquals(
                remote.topDecls().getFirst().span(),
                service.definition(source, ast, supplemental, source.indexOf("Package<int>"))
                        .getFirst()
                        .span());
        assertEquals(
                "Box<int>",
                service.hover(source, ast, supplemental, source.indexOf("Package<int>"))
                        .orElseThrow()
                        .displayName());
        assertEquals(
                "get() -> int",
                service.hover(source, ast, supplemental, source.indexOf("box.get") + 4)
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label());
    }
}
