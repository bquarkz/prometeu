package p.studio.compiler.pbs.parser;

import java.util.ArrayList;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsExprPrimaryParser {
    private static final int MAX_TUPLE_LITERAL_ARITY = 6;

    @FunctionalInterface
    interface ExpressionParserDelegate {
        PbsAst.Expression parse();
    }

    @FunctionalInterface
    interface ErrorPathParserDelegate {
        PbsAst.ErrorPath parse();
    }

    private final PbsExprParserContext context;
    private final PbsTokenCursor cursor;
    private final ExpressionParserDelegate expressionParserDelegate;
    private final ErrorPathParserDelegate errorPathParserDelegate;
    private final PbsExprLiteralSupport literalSupport;
    private int callArgumentDepth;

    PbsExprPrimaryParser(
            final PbsExprParserContext context,
            final ExpressionParserDelegate expressionParserDelegate,
            final ErrorPathParserDelegate errorPathParserDelegate) {
        this.context = context;
        this.cursor = context.cursor();
        this.expressionParserDelegate = expressionParserDelegate;
        this.errorPathParserDelegate = errorPathParserDelegate;
        this.literalSupport = new PbsExprLiteralSupport(context);
    }

    PbsAst.Expression parsePostfix() {
        var expression = parsePrimary();

        while (true) {
            if (expression instanceof PbsAst.IdentifierExpr identifier
                    && !identifier.applied()
                    && cursor.check(PbsTokenKind.LESS)) {
                var applied = parseFunctionApplication(identifier);
                if (applied != null) {
                    expression = applied;
                    continue;
                }
            }
            if (cursor.match(PbsTokenKind.LEFT_PAREN)) {
                expression = parseCall(expression);
                continue;
            }

            if (cursor.match(PbsTokenKind.LEFT_BRACKET)) {
                final var index = expressionParserDelegate.parse();
                final var close =
                        context.consume(
                                PbsTokenKind.RIGHT_BRACKET, "Expected ']' after array index");
                expression =
                        new PbsAst.IndexExpr(
                                expression,
                                index,
                                context.span(expression.span().getStart(), close.end()));
                continue;
            }
            if (cursor.match(PbsTokenKind.DOT)) {
                final var member = context.consumeMemberName("Expected member name after '.'");
                expression =
                        new PbsAst.MemberExpr(
                                expression,
                                member.lexeme(),
                                context.span(expression.span().getStart(), member.end()));
                continue;
            }

            if (cursor.match(PbsTokenKind.BANG)) {
                final var bang = cursor.previous();
                expression =
                        new PbsAst.PropagateExpr(
                                expression, context.span(expression.span().getStart(), bang.end()));
                continue;
            }

            if (cursor.match(PbsTokenKind.QUESTION)) {
                final var question = cursor.previous();
                context.report(
                        question,
                        ParseErrors.E_PARSE_INVALID_PROPAGATE_OPERATOR,
                        "Use '!' as propagation operator; '?' is not valid PBS syntax");
                continue;
            }

            return expression;
        }
    }

    private PbsAst.CallExpr parseCall(PbsAst.Expression callee) {
        final var recoveriesBefore = context.recoveredExpressionErrors();
        final var arguments = parseCallArguments("Expected ')' after call arguments");
        return new PbsAst.CallExpr(
                callee,
                arguments.values(),
                context.span(callee.span().getStart(), arguments.end()),
                context.recoveredExpressionErrors() != recoveriesBefore);
    }

    private CallArguments parseCallArguments(String expectedClose) {
        final var arguments = new ArrayList<PbsAst.Expression>();
        if (!cursor.check(PbsTokenKind.RIGHT_PAREN) && !atCallStatementBoundary()) {
            callArgumentDepth++;
            do {
                arguments.add(expressionParserDelegate.parse());
            } while (cursor.match(PbsTokenKind.COMMA));
            callArgumentDepth--;
        }
        final long end;
        if (atCallStatementBoundary()) {
            final var token = cursor.peek();
            context.reportRecoveredExpressionError(
                    token,
                    ParseErrors.E_PARSE_EXPECTED_TOKEN,
                    expectedClose + ", found " + token.kind());
            end = cursor.previous().end();
        } else {
            end = context.consume(PbsTokenKind.RIGHT_PAREN, expectedClose).end();
        }
        return new CallArguments(ReadOnlyList.wrap(arguments), end);
    }

    private record CallArguments(ReadOnlyList<PbsAst.Expression> values, long end) {}

    private boolean atCallStatementBoundary() {
        return switch (cursor.peek().kind()) {
            case SEMICOLON, RIGHT_BRACE, LET, RETURN, BREAK, CONTINUE, EOF -> true;
            default -> false;
        };
    }

    PbsAst.Expression parsePrimary() {
        if (cursor.match(PbsTokenKind.FN)) return parseLambda(cursor.previous());
        if (cursor.match(PbsTokenKind.LEFT_BRACKET)) {
            final var open = cursor.previous();
            final var elements = new ArrayList<PbsAst.Expression>();
            if (!cursor.check(PbsTokenKind.RIGHT_BRACKET)) {
                do {
                    elements.add(expressionParserDelegate.parse());
                } while (cursor.match(PbsTokenKind.COMMA));
            }
            final var close =
                    context.consume(PbsTokenKind.RIGHT_BRACKET, "Expected ']' after array literal");
            return new PbsAst.ArrayLiteralExpr(
                    ReadOnlyList.wrap(elements), context.span(open.start(), close.end()));
        }
        final var literal = literalSupport.parseLiteralExpression();
        if (literal != null) {
            return literal;
        }
        if (cursor.match(PbsTokenKind.ASSET_ROUTE)) {
            var token = cursor.previous();
            int end = token.start() + "@@assets".length();
            PbsAst.Expression route =
                    new PbsAst.IdentifierExpr("assets", context.span(token.start(), end));
            for (String segment : token.lexeme().substring("@@assets.".length()).split("\\.")) {
                end += 1 + segment.length();
                route = new PbsAst.MemberExpr(route, segment, context.span(token.start(), end));
            }
            return route;
        }
        if (cursor.match(PbsTokenKind.THIS)) {
            final var token = cursor.previous();
            return new PbsAst.ThisExpr(context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.NEW)) {
            return parseNewExpression(cursor.previous());
        }

        if (cursor.match(PbsTokenKind.SOME)) {
            return parseSomeExpression(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.NONE)) {
            final var token = cursor.previous();
            return new PbsAst.NoneExpr(context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.OK)) {
            return parseOkExpression(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.ERR)) {
            return parseErrExpression(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.IDENTIFIER)) {
            final var token = cursor.previous();
            return new PbsAst.IdentifierExpr(
                    token.lexeme(), context.span(token.start(), token.end()));
        }
        if (cursor.match(PbsTokenKind.LEFT_PAREN)) {
            return parseParenthesizedPrimary(cursor.previous());
        }
        if (cursor.check(PbsTokenKind.LEFT_BRACE)) {
            final var block = context.parseSurfaceBlock("Expected block expression");
            return new PbsAst.BlockExpr(block, block.span());
        }

        final var token = cursor.peek();
        if (callArgumentDepth > 0
                && (token.kind() == PbsTokenKind.COMMA
                        || token.kind() == PbsTokenKind.RIGHT_PAREN
                        || atCallStatementBoundary())) {
            context.reportRecoveredExpressionError(
                    token,
                    ParseErrors.E_PARSE_UNEXPECTED_TOKEN,
                    "Unexpected token in expression: " + token.kind());
            final var end = cursor.previous().end();
            return new PbsAst.IdentifierExpr("", context.span(end, end));
        }
        context.report(
                token,
                ParseErrors.E_PARSE_UNEXPECTED_TOKEN,
                "Unexpected token in expression: " + token.kind());
        cursor.advance();
        return new PbsAst.IntLiteralExpr(0L, context.span(token.start(), token.end()));
    }

    PbsAst.Expression parseParenthesizedPrimary(final PbsToken open) {
        if (cursor.match(PbsTokenKind.RIGHT_PAREN)) {
            final var close = cursor.previous();
            return new PbsAst.UnitExpr(context.span(open.start(), close.end()));
        }

        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.checkNext(PbsTokenKind.COLON)) {
            final var items = parseTupleItems(true);
            final var close =
                    context.consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after tuple literal");
            if (items.size() < 2) {
                context.report(
                        close,
                        ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL,
                        "Single-slot tuple literal is not allowed in PBS core syntax");
            }
            if (items.size() > MAX_TUPLE_LITERAL_ARITY) {
                context.report(
                        close,
                        ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL,
                        "Tuple literal arity must be between 2 and 6 items");
            }
            return new PbsAst.TupleExpr(
                    ReadOnlyList.wrap(items), context.span(open.start(), close.end()));
        }

        final var first = expressionParserDelegate.parse();
        if (!cursor.match(PbsTokenKind.COMMA)) {
            final var close =
                    context.consume(
                            PbsTokenKind.RIGHT_PAREN, "Expected ')' after grouped expression");
            return new PbsAst.GroupExpr(first, context.span(open.start(), close.end()));
        }

        final var items = new ArrayList<PbsAst.TupleItem>();
        items.add(new PbsAst.TupleItem(null, first, first.span()));
        var hasLabels = false;
        while (!cursor.check(PbsTokenKind.RIGHT_PAREN) && !cursor.isAtEnd()) {
            final var item = parseTupleItem();
            if (item.label() != null) {
                hasLabels = true;
            }
            items.add(item);
            if (!cursor.match(PbsTokenKind.COMMA)) {
                break;
            }
        }

        if (items.size() < 2) {
            context.report(
                    cursor.peek(),
                    ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL,
                    "Tuple literals require at least two items");
        }

        final var close =
                context.consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after tuple literal");
        if (items.size() > MAX_TUPLE_LITERAL_ARITY) {
            context.report(
                    close,
                    ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL,
                    "Tuple literal arity must be between 2 and 6 items");
        }
        if (hasLabels) {
            for (final var item : items) {
                if (item.label() == null) {
                    context.report(
                            close,
                            ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL,
                            "Mixed labeled/unlabeled tuple items are not allowed");
                    break;
                }
            }
        }

        return new PbsAst.TupleExpr(
                ReadOnlyList.wrap(items), context.span(open.start(), close.end()));
    }

    private ArrayList<PbsAst.TupleItem> parseTupleItems(final boolean labeledOnly) {
        final var items = new ArrayList<PbsAst.TupleItem>();
        do {
            final var item = parseTupleItem();
            items.add(item);
            if (labeledOnly && item.label() == null) {
                context.report(
                        cursor.previous(),
                        ParseErrors.E_PARSE_INVALID_TUPLE_LITERAL,
                        "Named tuple literal items must use labels");
            }
        } while (cursor.match(PbsTokenKind.COMMA) && !cursor.check(PbsTokenKind.RIGHT_PAREN));
        return items;
    }

    private PbsAst.TupleItem parseTupleItem() {
        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.checkNext(PbsTokenKind.COLON)) {
            final var label = cursor.advance();
            context.consume(PbsTokenKind.COLON, "Expected ':' after tuple label");
            final var value = expressionParserDelegate.parse();
            return new PbsAst.TupleItem(
                    label.lexeme(), value, context.span(label.start(), value.span().getEnd()));
        }

        final var value = expressionParserDelegate.parse();
        return new PbsAst.TupleItem(null, value, value.span());
    }

    private PbsAst.Expression parseNewExpression(final PbsToken newToken) {
        final var typeName =
                context.consume(PbsTokenKind.IDENTIFIER, "Expected type name after 'new'");
        PbsAst.TypeRef explicitType = null;
        boolean diamond = false;
        if (cursor.match(PbsTokenKind.LESS)) {
            var types = context.typeParser();
            if (cursor.check(PbsTokenKind.GREATER)) {
                diamond = true;
                types.consumeTypeClose();
            } else {
                var arguments = new ArrayList<PbsAst.TypeRef>();
                do {
                    arguments.add(
                            typeName.lexeme().equals("array")
                                    ? types.parseArrayElementType()
                                    : types.parseTypeRef());
                } while (cursor.match(PbsTokenKind.COMMA));
                var closeType = types.consumeTypeClose();
                var typeSpan = context.span(typeName.start(), closeType.end());
                if (typeName.lexeme().equals("array")) {
                    if (arguments.size() != 1)
                        context.report(
                                typeName,
                                ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                                "Array construction requires exactly one type argument");
                    explicitType = PbsAst.TypeRef.array(arguments.getFirst(), typeSpan);
                } else
                    explicitType =
                            PbsAst.TypeRef.applied(
                                    typeName.lexeme(), ReadOnlyList.wrap(arguments), typeSpan);
            }
        }
        String ctorName = null;
        if (cursor.match(PbsTokenKind.DOT)) {
            ctorName =
                    context.consume(
                                    PbsTokenKind.IDENTIFIER,
                                    "Expected constructor name after '.' in new target")
                            .lexeme();
        }

        context.consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after new target");
        final var arguments = parseCallArguments("Expected ')' after new arguments");
        return new PbsAst.NewExpr(
                typeName.lexeme(),
                ctorName,
                arguments.values(),
                explicitType,
                diamond,
                context.span(typeName.start(), typeName.end()),
                context.span(newToken.start(), arguments.end()));
    }

    /**
     * A complete type-argument expression is recognized without consuming comparison tokens on
     * failure.
     */
    private PbsAst.IdentifierExpr parseFunctionApplication(PbsAst.IdentifierExpr identifier) {
        var trial = cursor.fork();
        var diagnostics = DiagnosticSink.empty();
        var types =
                new PbsTypeParser(
                        new PbsParserContext(
                                trial,
                                identifier.span().getFileId(),
                                diagnostics,
                                PbsParser.ParseMode.ORDINARY));
        trial.advance();
        var arguments = new ArrayList<PbsAst.TypeRef>();
        if (!trial.check(PbsTokenKind.GREATER)) {
            do {
                arguments.add(types.parseTypeRef());
            } while (trial.match(PbsTokenKind.COMMA));
        }
        var close = types.consumeTypeClose();
        if (diagnostics.hasErrors() || close.lexeme().isEmpty()) return null;
        // A following primary continues an ordinary comparison, rather than a type application.
        if (switch (trial.peek().kind()) {
            case IDENTIFIER, ASSET_ROUTE, INT_LITERAL, FLOAT_LITERAL, STRING_LITERAL, TRUE, FALSE ->
                    true;
            default -> false;
        }) return null;
        cursor.commit(trial);
        return new PbsAst.IdentifierExpr(
                identifier.name(),
                ReadOnlyList.wrap(arguments),
                true,
                context.span(identifier.span().getStart(), close.end()));
    }

    private PbsAst.Expression parseLambda(PbsToken start) {
        context.consume(
                PbsTokenKind.LEFT_BRACKET, "Lambda requires explicit capture list, including []");
        var captures = new ArrayList<PbsAst.IdentifierExpr>();
        if (!cursor.check(PbsTokenKind.RIGHT_BRACKET))
            do {
                var name =
                        context.consume(PbsTokenKind.IDENTIFIER, "Expected captured binding name");
                captures.add(
                        new PbsAst.IdentifierExpr(
                                name.lexeme(), context.span(name.start(), name.end())));
            } while (cursor.match(PbsTokenKind.COMMA));
        context.consume(PbsTokenKind.RIGHT_BRACKET, "Expected ']' after captures");
        context.consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after captures");
        var types = context.typeParser();
        var parameters = types.parseParametersUntilRightParen();
        context.consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after lambda parameters");
        context.consume(PbsTokenKind.ARROW, "Lambda requires explicit result type");
        var result = types.parseTypeRef();
        var body = context.parseSurfaceBlock("Lambda requires a block body");
        return new PbsAst.LambdaExpr(
                ReadOnlyList.wrap(captures),
                ReadOnlyList.wrap(parameters),
                result,
                body,
                context.span(start.start(), body.span().getEnd()));
    }

    private PbsAst.Expression parseSomeExpression(final PbsToken someToken) {
        context.consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after 'some'");
        final var value = expressionParserDelegate.parse();
        final var close =
                context.consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after some(payload)");
        return new PbsAst.SomeExpr(value, context.span(someToken.start(), close.end()));
    }

    private PbsAst.Expression parseOkExpression(final PbsToken okToken) {
        context.consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after 'ok'");
        final var value = expressionParserDelegate.parse();
        final var close =
                context.consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after ok(payload)");
        return new PbsAst.OkExpr(value, context.span(okToken.start(), close.end()));
    }

    private PbsAst.Expression parseErrExpression(final PbsToken errToken) {
        context.consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after 'err'");
        final var errorPath = errorPathParserDelegate.parse();
        final var close =
                context.consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after err(Error.case)");
        return new PbsAst.ErrExpr(errorPath, context.span(errToken.start(), close.end()));
    }
}
