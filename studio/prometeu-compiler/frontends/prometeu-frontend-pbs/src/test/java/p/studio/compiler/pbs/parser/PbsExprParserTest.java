package p.studio.compiler.pbs.parser;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsExprParserTest {

    @Test
    void preservesAnUnclosedGenericConstructionAndTheNextStatementWithSyntaxErrors() {
        var source =
                """
                fn main() {
                    new Box<int>.make(
                    let next = 1;
                }
                """;
        var diagnostics = DiagnosticSink.empty();
        var id = FileId.none();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        assertEquals(2, diagnostics.errorCount());
        var firstError = diagnostics.asCollection().iterator().next();
        assertEquals("E_PARSE_EXPECTED_TOKEN", firstError.getCode());
        assertEquals("Expected ')' after new arguments, found LET", firstError.getMessage());
        assertEquals(source.indexOf("let next"), firstError.getSpan().getStart());

        var statements = ast.functions().getFirst().body().statements();
        assertEquals(2, statements.size());
        var statement = assertInstanceOf(PbsAst.ExpressionStatement.class, statements.getFirst());
        var construction = assertInstanceOf(PbsAst.NewExpr.class, statement.expression());
        assertEquals("Box<int>", construction.explicitType().surface());
        assertTrue(construction.arguments().isEmpty());
        assertInstanceOf(PbsAst.LetStatement.class, statements.get(1));

        var truncated = "new Box<int>.make(";
        var strict = DiagnosticSink.empty();
        assertNull(PbsParser.parseExpression(PbsLexer.lex(truncated, id, strict), id, strict));
        assertTrue(strict.hasErrors());
    }

    @Test
    void extraClosingParensRecoverAtStatementBoundaries() {
        var source =
                """
                fn main() {
                    clamp(f(1))))
                    let next = clamp(1, 6, 10))));
                    next = clamp(1, 6, 10))));
                    return next;
                }
                """;
        var diagnostics = DiagnosticSink.empty();
        var id = FileId.none();
        var parsed =
                PbsParser.parseForHighlightDependencies(
                        PbsLexer.lex(source, id, diagnostics),
                        id,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY,
                        () -> {});
        assertTrue(parsed.declarationsAreIntact());
        var statements = parsed.file().functions().getFirst().body().statements();
        assertEquals(4, statements.size());
        var first = assertInstanceOf(PbsAst.ExpressionStatement.class, statements.getFirst());
        var call = assertInstanceOf(PbsAst.CallExpr.class, first.expression());
        assertInstanceOf(PbsAst.CallExpr.class, call.arguments().getFirst());
        assertInstanceOf(PbsAst.LetStatement.class, statements.get(1));
        assertInstanceOf(PbsAst.AssignStatement.class, statements.get(2));
        assertInstanceOf(PbsAst.ReturnStatement.class, statements.get(3));
        assertEquals(4, diagnostics.errorCount());
        var firstError = diagnostics.asCollection().iterator().next();
        assertEquals("E_PARSE_EXPECTED_TOKEN", firstError.getCode());
        assertEquals("Expected ';' after expression", firstError.getMessage());
        assertEquals(
                source.indexOf("clamp(f(1))") + "clamp(f(1))".length(),
                firstError.getSpan().getStart());
    }

    @Test
    void extraClosingParensDoNotRecoverBeforeAnExpressionContinuation() {
        var source = "fn main() { clamp(1))) + other(); }";
        var diagnostics = DiagnosticSink.empty();
        var id = FileId.none();
        var parsed =
                PbsParser.parseForHighlightDependencies(
                        PbsLexer.lex(source, id, diagnostics),
                        id,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY,
                        () -> {});
        assertFalse(parsed.declarationsAreIntact());
        assertTrue(diagnostics.hasErrors());
    }

    @Test
    void reportsMissingCallArgumentAtClosingParenAndParsesNextStatement() {
        var source = "fn main() { clamp(1,); let next = clamp(1, 6, 10); }";
        var diagnostics = DiagnosticSink.empty();
        var id = FileId.none();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        assertEquals(1, diagnostics.errorCount());
        var diagnostic = diagnostics.asCollection().iterator().next();
        assertEquals("E_PARSE_UNEXPECTED_TOKEN", diagnostic.getCode());
        assertEquals("Unexpected token in expression: RIGHT_PAREN", diagnostic.getMessage());
        assertEquals(source.indexOf(");"), diagnostic.getSpan().getStart());

        var statements = ast.functions().getFirst().body().statements();
        assertEquals(2, statements.size());
        var first = assertInstanceOf(PbsAst.ExpressionStatement.class, statements.getFirst());
        assertTrue(assertInstanceOf(PbsAst.CallExpr.class, first.expression()).incomplete());
        var next = assertInstanceOf(PbsAst.LetStatement.class, statements.get(1));
        assertFalse(assertInstanceOf(PbsAst.CallExpr.class, next.initializer()).incomplete());
    }

    @Test
    void typeCursorPeelsCompoundClosersAndPreservesRemainderSpans() {
        var cursor =
                new PbsTokenCursor(
                        ReadOnlyList.from(
                                new PbsToken(PbsTokenKind.GREATER_EQUAL, ">>=", 10, 13),
                                new PbsToken(PbsTokenKind.EOF, "", 13, 13)));
        assertEquals(10, cursor.consumeTypeClose().start());
        assertEquals(">=", cursor.peek().lexeme());
        assertEquals(11, cursor.consumeTypeClose().start());
        assertEquals(PbsTokenKind.EQUAL, cursor.peek().kind());
        assertEquals(12, cursor.peek().start());
        assertEquals(13, cursor.peek().end());
        assertNull(cursor.consumeTypeClose());
    }

    @Test
    void parametricArraysPreserveArgumentsSpansAndContextualForms() {
        var source =
                "fn main() { let a: array<array<int>>=new array<array<int>>(2); "
                        + "let b: array<int>=new array<>(2); let c: array<int>=new array(2); let cmp = 2 >= 1; }";
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        assertFalse(diagnostics.hasErrors(), diagnostics.toString());
        var statements = ast.functions().getFirst().body().statements();
        var a = (PbsAst.LetStatement) statements.get(0);
        var explicit = (PbsAst.NewExpr) a.initializer();
        assertEquals(
                "array<array<int>>",
                source.substring(
                        (int) a.explicitType().span().getStart(),
                        (int) a.explicitType().span().getEnd()));
        assertEquals(
                "array<int>",
                source.substring(
                        (int) explicit.explicitType().inner().span().getStart(),
                        (int) explicit.explicitType().inner().span().getEnd()));
        assertEquals("int", explicit.explicitType().inner().inner().name());
        assertFalse(explicit.diamond());
        var diamond = (PbsAst.NewExpr) ((PbsAst.LetStatement) statements.get(1)).initializer();
        assertTrue(diamond.diamond());
        assertNull(diamond.explicitType());
        var omitted = (PbsAst.NewExpr) ((PbsAst.LetStatement) statements.get(2)).initializer();
        assertFalse(omitted.diamond());
        assertNull(omitted.explicitType());
        assertEquals(
                ">=",
                ((PbsAst.BinaryExpr) ((PbsAst.LetStatement) statements.get(3)).initializer())
                        .operator());
    }

    @Test
    void excessiveNestingAndMissingClosersAreDiagnosed() {
        for (var type : List.of("array<int", "array<".repeat(257) + "int" + ">".repeat(257))) {
            var diagnostics = DiagnosticSink.empty();
            var id = new FileId(0);
            var source = "fn main() { let a: " + type + " = new array(1); }";
            PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
            assertTrue(diagnostics.hasErrors(), type);
        }
    }

    @Test
    void shouldParseApplyElseAndPostfixChains() {
        final var source =
                """
                fn exprs(opt: int, fallback: int, x: int) -> int {
                  f apply g apply x;
                  opt else fallback else x;
                  obj.member().next!;
                  return x;
                }
                """;

        final var diagnostics = DiagnosticSink.empty();
        final var fileId = new FileId(0);
        final var ast =
                PbsParser.parse(PbsLexer.lex(source, fileId, diagnostics), fileId, diagnostics);

        assertTrue(diagnostics.isEmpty(), "Valid expression forms should parse cleanly");

        final var body = ast.functions().getFirst().body().statements();
        final var applyExpr =
                assertInstanceOf(
                        PbsAst.ApplyExpr.class,
                        assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(0))
                                .expression());
        assertInstanceOf(PbsAst.ApplyExpr.class, applyExpr.argument());

        final var elseExpr =
                assertInstanceOf(
                        PbsAst.ElseExpr.class,
                        assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(1))
                                .expression());
        assertInstanceOf(PbsAst.ElseExpr.class, elseExpr.fallbackExpression());

        assertInstanceOf(
                PbsAst.PropagateExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(2)).expression());
    }

    @Test
    void shouldParseIfSwitchAndHandleExpressionsWithTailBlocks() {
        final var source =
                """
                fn flow(cond: bool, state: int) -> int {
                  let a: int = if cond { 1 } else { 2 };
                  let b: int = switch state { default: { 0 }, _: { 1 } };
                  let c: int = handle run apply () { Err.fail -> Other.fail, _ -> { 1 } };
                  return 0;
                }
                """;

        final var diagnostics = DiagnosticSink.empty();
        final var fileId = new FileId(0);
        final var ast =
                PbsParser.parse(PbsLexer.lex(source, fileId, diagnostics), fileId, diagnostics);

        assertTrue(diagnostics.isEmpty(), "Expression control-flow forms should parse cleanly");

        final var body = ast.functions().getFirst().body().statements();
        final var ifExpr =
                assertInstanceOf(
                        PbsAst.IfExpr.class,
                        assertInstanceOf(PbsAst.LetStatement.class, body.get(0)).initializer());
        assertInstanceOf(PbsAst.IntLiteralExpr.class, ifExpr.thenBlock().tailExpression());
        final var elseBlock =
                assertInstanceOf(PbsAst.BlockExpr.class, ifExpr.elseExpression()).block();
        assertInstanceOf(PbsAst.IntLiteralExpr.class, elseBlock.tailExpression());

        final var switchExpr =
                assertInstanceOf(
                        PbsAst.SwitchExpr.class,
                        assertInstanceOf(PbsAst.LetStatement.class, body.get(1)).initializer());
        assertEquals(2, switchExpr.arms().size());
        final var defaultPattern =
                assertInstanceOf(
                        PbsAst.WildcardSwitchPattern.class, switchExpr.arms().getFirst().pattern());
        assertEquals(PbsAst.WildcardSwitchKind.DEFAULT, defaultPattern.kind());
        assertInstanceOf(
                PbsAst.IntLiteralExpr.class, switchExpr.arms().getFirst().block().tailExpression());
        final var underscorePattern =
                assertInstanceOf(
                        PbsAst.WildcardSwitchPattern.class, switchExpr.arms().get(1).pattern());
        assertEquals(PbsAst.WildcardSwitchKind.UNDERSCORE, underscorePattern.kind());
        assertInstanceOf(
                PbsAst.IntLiteralExpr.class, switchExpr.arms().get(1).block().tailExpression());

        final var handle =
                assertInstanceOf(
                        PbsAst.HandleExpr.class,
                        assertInstanceOf(PbsAst.LetStatement.class, body.get(2)).initializer());
        assertEquals(2, handle.arms().size());
        assertInstanceOf(
                PbsAst.IntLiteralExpr.class, handle.arms().get(1).block().tailExpression());
    }

    @Test
    void shouldParseIfSwitchAndHandleExpressionsWithReturnBlocks() {
        final var source =
                """
                fn flow(cond: bool, state: int) -> int {
                  let a: int = if cond { return 1; } else { return 2; };
                  let b: int = switch state { default: { return 0; } };
                  let c: int = handle run apply () { Err.fail -> Other.fail, _ -> { return 1; } };
                  return 0;
                }
                """;

        final var diagnostics = DiagnosticSink.empty();
        final var fileId = new FileId(0);
        final var ast =
                PbsParser.parse(PbsLexer.lex(source, fileId, diagnostics), fileId, diagnostics);

        assertTrue(
                diagnostics.isEmpty(),
                "Expression control-flow forms with return blocks should parse cleanly");

        final var body = ast.functions().getFirst().body().statements();
        final var ifExpr =
                assertInstanceOf(
                        PbsAst.IfExpr.class,
                        assertInstanceOf(PbsAst.LetStatement.class, body.get(0)).initializer());
        assertEquals(1, ifExpr.thenBlock().statements().size());
        assertInstanceOf(PbsAst.ReturnStatement.class, ifExpr.thenBlock().statements().getFirst());
        assertNull(ifExpr.thenBlock().tailExpression());
        final var elseBlock =
                assertInstanceOf(PbsAst.BlockExpr.class, ifExpr.elseExpression()).block();
        assertEquals(1, elseBlock.statements().size());
        assertInstanceOf(PbsAst.ReturnStatement.class, elseBlock.statements().getFirst());
        assertNull(elseBlock.tailExpression());

        final var switchExpr =
                assertInstanceOf(
                        PbsAst.SwitchExpr.class,
                        assertInstanceOf(PbsAst.LetStatement.class, body.get(1)).initializer());
        assertEquals(1, switchExpr.arms().getFirst().block().statements().size());
        assertInstanceOf(
                PbsAst.ReturnStatement.class,
                switchExpr.arms().getFirst().block().statements().getFirst());
        assertNull(switchExpr.arms().getFirst().block().tailExpression());

        final var handle =
                assertInstanceOf(
                        PbsAst.HandleExpr.class,
                        assertInstanceOf(PbsAst.LetStatement.class, body.get(2)).initializer());
        assertEquals(2, handle.arms().size());
        assertEquals(1, handle.arms().get(1).block().statements().size());
        assertInstanceOf(
                PbsAst.ReturnStatement.class, handle.arms().get(1).block().statements().getFirst());
        assertNull(handle.arms().get(1).block().tailExpression());
    }

    @Test
    void shouldParseConstructionAndResultSurfaces() {
        final var source =
                """
                fn build(ctx: int, v: int) -> int {
                  some(v);
                  none;
                  ok(v);
                  err(Game.Fail);
                  new Vec(v);
                  new Vec.zero(v);
                  fn [ctx](x: int) -> int { return ctx + x; };
                  return v;
                }
                """;

        final var diagnostics = DiagnosticSink.empty();
        final var fileId = new FileId(0);
        final var ast =
                PbsParser.parse(PbsLexer.lex(source, fileId, diagnostics), fileId, diagnostics);

        assertTrue(
                diagnostics.isEmpty(),
                "Constructor and optional/result expression surfaces should parse cleanly");

        final var body = ast.functions().getFirst().body().statements();
        assertInstanceOf(
                PbsAst.SomeExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(0)).expression());
        assertInstanceOf(
                PbsAst.NoneExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(1)).expression());
        assertInstanceOf(
                PbsAst.OkExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(2)).expression());
        assertInstanceOf(
                PbsAst.ErrExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(3)).expression());
        assertInstanceOf(
                PbsAst.NewExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(4)).expression());
        assertInstanceOf(
                PbsAst.NewExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(5)).expression());
        assertInstanceOf(
                PbsAst.LambdaExpr.class,
                assertInstanceOf(PbsAst.ExpressionStatement.class, body.get(6)).expression());
    }

    @Test
    void shouldRejectInvalidExpressionFormsDeterministically() {
        final var source =
                """
                fn bad(a: int, b: int, c: int) -> int {
                  a < b < c;
                  a == b == c;
                  value?;
                  (a: 1);
                  (a: 1, 2);
                  (1, 2, 3, 4, 5, 6, 7);
                  if a { 1; };
                  return 0;
                }
                """;

        final var diagnostics = DiagnosticSink.empty();
        final var fileId = new FileId(0);
        PbsParser.parse(PbsLexer.lex(source, fileId, diagnostics), fileId, diagnostics);

        assertTrue(diagnostics.hasErrors(), "Invalid expression forms should produce diagnostics");
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d -> d.getCode().equals(ParseErrors.E_PARSE_NON_ASSOC.name())));
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                ParseErrors.E_PARSE_INVALID_PROPAGATE_OPERATOR
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL.name())));
    }
}
