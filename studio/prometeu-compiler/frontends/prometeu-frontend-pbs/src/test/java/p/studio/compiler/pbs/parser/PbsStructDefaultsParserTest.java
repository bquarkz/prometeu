package p.studio.compiler.pbs.parser;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsStructDefaultsParserTest {
    @Test
    void parsesCollectiveAccessAndDefaultsInStructsAndMixins() {
        var source =
                """
                declare mixin Base pub mut (count: int = -2, enabled: bool = false);
                declare struct Terminal with Base (pub id: int, pub mut on: bool = false);
                declare struct Position pub mut (x: int = 0, y: int = 1);
                declare struct Examples (label: str = "hi", ratio: float = 1.5, value: optional int = none);
                """;
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(0);
        var ast = PbsParser.parse(PbsLexer.lex(source, file, diagnostics), file, diagnostics);
        assertTrue(
                diagnostics.isEmpty(),
                diagnostics.stream().map(d -> d.getMessage()).toList().toString());

        var base = (PbsAst.StructDecl) ast.topDecls().get(0);
        assertTrue(base.fields().stream().allMatch(f -> f.isPublic() && f.isMutable()));
        assertInstanceOf(PbsAst.UnaryExpr.class, base.fields().get(0).defaultValue());
        assertInstanceOf(PbsAst.BoolLiteralExpr.class, base.fields().get(1).defaultValue());
        var terminal = (PbsAst.StructDecl) ast.topDecls().get(1);
        assertTrue(terminal.fields().get(0).isPublic());
        assertFalse(terminal.fields().get(0).isMutable());
        assertNull(terminal.fields().get(0).defaultValue());
        assertTrue(terminal.fields().get(1).isMutable());
        var position = (PbsAst.StructDecl) new PbsAstRewriter().declaration(ast.topDecls().get(2));
        assertTrue(position.fields().stream().allMatch(f -> f.isPublic() && f.isMutable()));
        assertInstanceOf(PbsAst.IntLiteralExpr.class, position.fields().get(0).defaultValue());
        assertInstanceOf(PbsAst.IntLiteralExpr.class, position.fields().get(1).defaultValue());
        var examples = (PbsAst.StructDecl) ast.topDecls().get(3);
        assertInstanceOf(PbsAst.StringLiteralExpr.class, examples.fields().get(0).defaultValue());
        assertInstanceOf(PbsAst.FloatLiteralExpr.class, examples.fields().get(1).defaultValue());
        assertInstanceOf(PbsAst.NoneExpr.class, examples.fields().get(2).defaultValue());
    }

    @Test
    void diagnosesRepeatedAccessAtTheField() {
        var source = "declare struct Terminal pub mut (pub id: int, mut on: bool = false);";
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(0);
        PbsParser.parse(PbsLexer.lex(source, file, diagnostics), file, diagnostics);
        assertEquals(
                2,
                diagnostics.stream()
                        .filter(d ->
                                d.getCode().equals(ParseErrors.E_PARSE_INVALID_DECL_SHAPE.name())
                                        && d.getMessage().contains("already declared"))
                        .count());
    }
}
