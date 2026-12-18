package p.studio.compiler.pbs.parser;

import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsTokenKind;

final class PbsExprLiteralSupport {
    private final PbsExprParserContext context;
    private final PbsTokenCursor cursor;

    PbsExprLiteralSupport(final PbsExprParserContext context) {
        this.context = context;
        this.cursor = context.cursor();
    }

    PbsAst.Expression parseLiteralExpression() {
        if (cursor.match(PbsTokenKind.TRUE)) {
            final var token = cursor.previous();
            return new PbsAst.BoolLiteralExpr(true, context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.FALSE)) {
            final var token = cursor.previous();
            return new PbsAst.BoolLiteralExpr(false, context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.INT_LITERAL)) {
            final var token = cursor.previous();
            return new PbsAst.IntLiteralExpr(
                    parseLongOrDefault(token.lexeme()), context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.FLOAT_LITERAL)) {
            final var token = cursor.previous();
            return new PbsAst.FloatLiteralExpr(
                    parseDoubleOrDefault(token.lexeme()), context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.BOUNDED_LITERAL)) {
            final var token = cursor.previous();
            final var raw = token.lexeme().substring(0, Math.max(token.lexeme().length() - 1, 0));
            return new PbsAst.BoundedLiteralExpr(
                    parseIntOrDefault(raw), context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.STRING_LITERAL)) {
            final var token = cursor.previous();
            return new PbsAst.StringLiteralExpr(
                    PbsSourceNames.decodeString(token.lexeme()),
                    context.span(token.start(), token.end()));
        }
        return null;
    }

    private long parseLongOrDefault(final String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ignored) {
            context.report(
                    cursor.previous(),
                    ParseErrors.E_PARSE_EXPECTED_TOKEN,
                    "Integer literal is outside the Int64 range");
            return 0L;
        }
    }

    private int parseIntOrDefault(final String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private double parseDoubleOrDefault(final String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }
}
