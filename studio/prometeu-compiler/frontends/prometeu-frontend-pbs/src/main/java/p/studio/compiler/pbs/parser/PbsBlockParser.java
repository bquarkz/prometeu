package p.studio.compiler.pbs.parser;

import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsBlockParser {
    private static final boolean ALLOW_TAIL_EXPRESSION = true;

    private final PbsParserContext context;
    private final PbsTokenCursor cursor;
    private final PbsExprParser exprParser;
    private final PbsTypeParser typeParser;

    PbsBlockParser(
            final PbsParserContext context,
            final PbsExprParser exprParser,
            final PbsTypeParser typeParser) {
        this.context = context;
        this.cursor = context.cursor();
        this.exprParser = exprParser;
        this.typeParser = typeParser;
    }

    PbsAst.Block parseBlock() {
        return parseBlock("Expected '{' to start block");
    }

    PbsAst.Block parseBlock(final String message) {
        final var leftBrace = consume(PbsTokenKind.LEFT_BRACE, message);
        final var statements = new ArrayList<PbsAst.Statement>();
        PbsAst.Expression tailExpression = null;
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            if (startsStructuredStatement() || isAssignmentStatementStart()) {
                statements.add(parseStatement());
                continue;
            }

            final var expressionStart = cursor.peek().start();
            final var expression = exprParser.parseExpression();
            if (cursor.check(PbsTokenKind.EQUAL)) {
                cursor.advance();
                final var value = exprParser.parseExpression();
                final var end = consumeExpressionTerminator("Expected ';' after assignment");
                if (!(expression instanceof PbsAst.IndexExpr)) {
                    context.report(
                            cursor.previous(),
                            ParseErrors.E_PARSE_INVALID_ASSIGN_TARGET,
                            "Expected array index assignment target");
                }
                statements.add(
                        new PbsAst.AssignStatement(
                                new PbsAst.LValue(
                                        "", ReadOnlyList.empty(), expression.span(), expression),
                                PbsAst.AssignOperator.ASSIGN,
                                value,
                                context.span(expression.span().getStart(), end.end())));
                continue;
            }
            recoverExtraClosingParens("Expected ';' after expression");
            if (cursor.match(PbsTokenKind.SEMICOLON)) {
                statements.add(
                        new PbsAst.ExpressionStatement(
                                expression,
                                context.span(
                                        expression.span().getStart(), cursor.previous().end())));
                continue;
            }

            if (ALLOW_TAIL_EXPRESSION && cursor.check(PbsTokenKind.RIGHT_BRACE)) {
                tailExpression = expression;
                break;
            }

            if (cursor.peek().start() > expressionStart && startsStatement()) {
                context.reportRecoveredExpressionSemicolon(cursor.peek());
                statements.add(new PbsAst.ExpressionStatement(expression, expression.span()));
                continue;
            }

            context.report(
                    cursor.peek(),
                    ParseErrors.E_PARSE_EXPECTED_TOKEN,
                    "Expected ';' after expression");
            if (cursor.isAtEnd() && cursor.peek().start() > expressionStart) {
                // Keep the parsed expression when the document ends inside the block.
                statements.add(new PbsAst.ExpressionStatement(expression, expression.span()));
            }
            if (!cursor.isAtEnd() && !cursor.check(PbsTokenKind.RIGHT_BRACE)) {
                cursor.advance();
            }
        }
        final var rightBrace = consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end block");
        return new PbsAst.Block(
                ReadOnlyList.wrap(statements),
                tailExpression,
                context.span(leftBrace.start(), rightBrace.end()));
    }

    private boolean startsStatement() {
        return startsStructuredStatement() || isAssignmentStatementStart();
    }

    private boolean startsStructuredStatement() {
        return startsStructuredStatement(cursor.peek().kind());
    }

    private boolean startsStructuredStatement(PbsTokenKind kind) {
        return switch (kind) {
            case LET, IF, FOR, ITERATE, WHILE, BREAK, CONTINUE, RETURN -> true;
            default -> false;
        };
    }

    private PbsAst.Statement parseStatement() {
        if (cursor.match(PbsTokenKind.LET)) {
            return parseLetStatement(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.IF)) {
            return parseIfStatement(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.FOR)) {
            return parseForStatement(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.ITERATE)) {
            return parseIteration(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.WHILE)) {
            return parseWhileStatement(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.BREAK)) {
            return parseBreakStatement(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.CONTINUE)) {
            return parseContinueStatement(cursor.previous());
        }
        if (cursor.match(PbsTokenKind.RETURN)) {
            return parseReturnStatement(cursor.previous());
        }
        if (isAssignmentStatementStart()) {
            return parseAssignStatement();
        }
        return parseExpressionStatement();
    }

    private PbsAst.Statement parseIteration(final PbsToken iterate) {
        final var source = exprParser.parseExpression();
        consume(PbsTokenKind.USING, "Expected 'using' after iteration source");
        final var binding = consume(PbsTokenKind.IDENTIFIER, "Expected element name after 'using'");
        context.presentName(binding, PbsSemanticKind.LOCAL);
        context.enterLoop();
        final var body = parseBlock();
        context.exitLoop();
        final var span = context.span(iterate.start(), body.span().getEnd());
        final var nameSpan = context.span(binding.start(), binding.end());
        final String suffix = Long.toString(iterate.start());
        final String array = "$iterate_array_" + suffix;
        final String index = "$iterate_index_" + suffix;
        final var arrayRef = new PbsAst.IdentifierExpr(array, span);
        final var indexRef = new PbsAst.IdentifierExpr(index, span);
        final var item = new PbsAst.IndexExpr(arrayRef, indexRef, span);
        final var present =
                new PbsAst.IfStatement(item, body, null, null, span, binding.lexeme(), nameSpan);
        final var iterationBody =
                new PbsAst.Block(ReadOnlyList.wrap(List.of(present)), null, body.span());
        final var start = new PbsAst.AsExpr(new PbsAst.IntLiteralExpr(0, span), "long", span);
        final var length = new PbsAst.MemberExpr(arrayRef, "length", span);
        final var loop =
                new PbsAst.ForStatement(
                        index,
                        PbsAst.TypeRef.simple("long", span),
                        start,
                        length,
                        null,
                        iterationBody,
                        span);
        final var contents = new PbsAst.Block(ReadOnlyList.wrap(List.of(loop)), null, span);
        return new PbsAst.IfStatement(
                new PbsAst.SomeExpr(source, span),
                contents,
                null,
                null,
                span,
                array,
                context.span(iterate.start(), iterate.start()));
    }

    private PbsAst.Statement parseLetStatement(final PbsToken letToken) {
        final boolean isConst = cursor.match(PbsTokenKind.CONST);
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected variable name");

        PbsAst.TypeRef explicitType = null;
        if (cursor.match(PbsTokenKind.COLON)) {
            explicitType = typeParser.parseTypeRef();
        }

        final var equal = consume(PbsTokenKind.EQUAL, "Expected '=' in let statement");
        if (equal.kind() == PbsTokenKind.EQUAL) context.presentName(name, PbsSemanticKind.LOCAL);
        final var initializer = exprParser.parseExpression();
        final var semicolon = consumeExpressionTerminator("Expected ';' after let statement");

        return new PbsAst.LetStatement(
                isConst,
                name.lexeme(),
                context.span(name.start(), name.end()),
                explicitType,
                initializer,
                context.span(letToken.start(), semicolon.end()));
    }

    private PbsAst.Statement parseAssignStatement() {
        final var lValue = parseLValue();
        final var operator = parseAssignOperator(consumeAssignOperator());
        final var value = exprParser.parseExpression();
        final var semicolon = consumeExpressionTerminator("Expected ';' after assignment");
        return new PbsAst.AssignStatement(
                lValue, operator, value, context.span(lValue.span().getStart(), semicolon.end()));
    }

    private PbsAst.LValue parseLValue() {
        final PbsToken root;
        if (cursor.match(PbsTokenKind.IDENTIFIER, PbsTokenKind.THIS)) {
            root = cursor.previous();
        } else {
            root = consume(PbsTokenKind.IDENTIFIER, "Expected assignment target identifier");
        }
        final var segments = new ArrayList<String>();
        var end = root.end();
        while (cursor.match(PbsTokenKind.DOT)) {
            final var segment =
                    consume(
                            PbsTokenKind.IDENTIFIER,
                            "Expected member name after '.' in assignment target");
            segments.add(segment.lexeme());
            end = segment.end();
        }
        return new PbsAst.LValue(
                root.lexeme(), ReadOnlyList.wrap(segments), context.span(root.start(), end));
    }

    private PbsToken consumeAssignOperator() {
        if (cursor.match(
                PbsTokenKind.EQUAL,
                PbsTokenKind.PLUS_EQUAL,
                PbsTokenKind.MINUS_EQUAL,
                PbsTokenKind.STAR_EQUAL,
                PbsTokenKind.SLASH_EQUAL,
                PbsTokenKind.PERCENT_EQUAL)) {
            return cursor.previous();
        }
        final var token = cursor.peek();
        context.report(
                token,
                ParseErrors.E_PARSE_INVALID_ASSIGN_TARGET,
                "Expected assignment operator after assignment target");
        if (!cursor.isAtEnd()) {
            return cursor.advance();
        }
        return token;
    }

    private PbsAst.AssignOperator parseAssignOperator(final PbsToken token) {
        return switch (token.kind()) {
            case EQUAL -> PbsAst.AssignOperator.ASSIGN;
            case PLUS_EQUAL -> PbsAst.AssignOperator.ADD_ASSIGN;
            case MINUS_EQUAL -> PbsAst.AssignOperator.SUB_ASSIGN;
            case STAR_EQUAL -> PbsAst.AssignOperator.MUL_ASSIGN;
            case SLASH_EQUAL -> PbsAst.AssignOperator.DIV_ASSIGN;
            case PERCENT_EQUAL -> PbsAst.AssignOperator.MOD_ASSIGN;
            default -> PbsAst.AssignOperator.ASSIGN;
        };
    }

    private PbsAst.IfStatement parseIfStatement(final PbsToken ifToken) {
        PbsToken binding = null;
        if (cursor.match(PbsTokenKind.LET)) {
            binding = consume(PbsTokenKind.IDENTIFIER, "Expected binding name after 'if let'");
            final var equal =
                    consume(PbsTokenKind.EQUAL, "Expected '=' after optional binding name");
            if (equal.kind() == PbsTokenKind.EQUAL)
                context.presentName(binding, PbsSemanticKind.LOCAL);
        }
        final var condition = exprParser.parseExpression();
        final var thenBlock = parseBlock();

        PbsAst.IfStatement elseIf = null;
        PbsAst.Block elseBlock = null;
        if (cursor.match(PbsTokenKind.ELSE)) {
            if (cursor.match(PbsTokenKind.IF)) {
                elseIf = parseIfStatement(cursor.previous());
            } else {
                elseBlock = parseBlock();
            }
        }

        final var end =
                elseIf != null
                        ? elseIf.span().getEnd()
                        : (elseBlock != null
                                ? elseBlock.span().getEnd()
                                : thenBlock.span().getEnd());

        return new PbsAst.IfStatement(
                condition,
                thenBlock,
                elseIf,
                elseBlock,
                context.span(ifToken.start(), end),
                binding == null ? null : binding.lexeme(),
                binding == null ? null : context.span(binding.start(), binding.end()));
    }

    private PbsAst.Statement parseForStatement(final PbsToken forToken) {
        final var iterator =
                consume(PbsTokenKind.IDENTIFIER, "Expected loop iterator name in 'for'");
        context.presentName(iterator, PbsSemanticKind.LOCAL);
        consumeForToken(PbsTokenKind.COLON, "Expected ':' after iterator name in 'for'");
        final var iteratorType = typeParser.parseTypeRef();
        consumeForToken(PbsTokenKind.FROM, "Expected 'from' in 'for' statement");
        final var fromExpression = exprParser.parseExpression();
        consumeForToken(PbsTokenKind.UNTIL, "Expected 'until' in 'for' statement");
        final var untilExpression = exprParser.parseExpression();

        PbsAst.Expression stepExpression = null;
        if (cursor.match(PbsTokenKind.STEP)) {
            stepExpression = exprParser.parseExpression();
        }

        context.enterLoop();
        final var body = parseBlock();
        context.exitLoop();

        return new PbsAst.ForStatement(
                iterator.lexeme(),
                iteratorType,
                fromExpression,
                untilExpression,
                stepExpression,
                body,
                context.span(forToken.start(), body.span().getEnd()));
    }

    private PbsToken consumeForToken(final PbsTokenKind kind, final String message) {
        if (cursor.check(kind)) {
            return cursor.advance();
        }
        final var token = cursor.peek();
        context.report(
                token,
                ParseErrors.E_PARSE_INVALID_FOR_FORM,
                message
                        + ", found "
                        + token.kind()
                        + ". Use 'for i: int from start until end { ... }'; the end is exclusive.");
        if (!cursor.isAtEnd()) {
            return cursor.advance();
        }
        return token;
    }

    private PbsAst.Statement parseWhileStatement(final PbsToken whileToken) {
        final var condition = exprParser.parseExpression();
        context.enterLoop();
        final var body = parseBlock();
        context.exitLoop();
        return new PbsAst.WhileStatement(
                condition, body, context.span(whileToken.start(), body.span().getEnd()));
    }

    private PbsAst.Statement parseBreakStatement(final PbsToken breakToken) {
        final var semicolon = consume(PbsTokenKind.SEMICOLON, "Expected ';' after 'break'");
        if (!context.isInsideLoop()) {
            context.report(
                    breakToken,
                    ParseErrors.E_PARSE_LOOP_CONTROL_OUTSIDE_LOOP,
                    "'break' is only valid inside loop contexts");
        }
        return new PbsAst.BreakStatement(context.span(breakToken.start(), semicolon.end()));
    }

    private PbsAst.Statement parseContinueStatement(final PbsToken continueToken) {
        final var semicolon = consume(PbsTokenKind.SEMICOLON, "Expected ';' after 'continue'");
        if (!context.isInsideLoop()) {
            context.report(
                    continueToken,
                    ParseErrors.E_PARSE_LOOP_CONTROL_OUTSIDE_LOOP,
                    "'continue' is only valid inside loop contexts");
        }
        return new PbsAst.ContinueStatement(context.span(continueToken.start(), semicolon.end()));
    }

    private PbsAst.Statement parseReturnStatement(final PbsToken returnToken) {
        PbsAst.Expression value = null;
        if (!cursor.check(PbsTokenKind.SEMICOLON)) {
            value = exprParser.parseExpression();
        }
        final var semicolon = consumeExpressionTerminator("Expected ';' after return");
        return new PbsAst.ReturnStatement(
                value, context.span(returnToken.start(), semicolon.end()));
    }

    private PbsAst.Statement parseExpressionStatement() {
        final var expression = exprParser.parseExpression();
        final var semicolon = consumeExpressionTerminator("Expected ';' after expression");
        return new PbsAst.ExpressionStatement(
                expression, context.span(expression.span().getStart(), semicolon.end()));
    }

    private boolean isAssignmentStatementStart() {
        return isAssignmentStatementStart(0);
    }

    private boolean isAssignmentStatementStart(int start) {
        var root = cursor.peek(start).kind();
        if (root != PbsTokenKind.IDENTIFIER && root != PbsTokenKind.THIS) {
            return false;
        }

        int offset = start + 1;
        while (cursor.peek(offset).kind() == PbsTokenKind.DOT) {
            if (cursor.peek(offset + 1).kind() != PbsTokenKind.IDENTIFIER) {
                return false;
            }
            if (cursor.peek(offset + 2).kind() == PbsTokenKind.LEFT_PAREN) {
                return false;
            }
            offset += 2;
        }

        return switch (cursor.peek(offset).kind()) {
            case EQUAL, PLUS_EQUAL, MINUS_EQUAL, STAR_EQUAL, SLASH_EQUAL, PERCENT_EQUAL -> true;
            default -> false;
        };
    }

    private PbsToken consumeExpressionTerminator(final String message) {
        recoverExtraClosingParens(message + ", found " + PbsTokenKind.RIGHT_PAREN);
        if (startsStatement() || cursor.check(PbsTokenKind.RIGHT_BRACE)) {
            final var token = cursor.peek();
            context.reportRecoveredExpressionError(
                    token, ParseErrors.E_PARSE_EXPECTED_TOKEN, message + ", found " + token.kind());
            return cursor.previous();
        }
        return consume(PbsTokenKind.SEMICOLON, message);
    }

    private void recoverExtraClosingParens(String message) {
        if (!cursor.check(PbsTokenKind.RIGHT_PAREN)) return;
        int offset = 1;
        while (cursor.peek(offset).kind() == PbsTokenKind.RIGHT_PAREN) offset++;
        var boundary = cursor.peek(offset).kind();
        if (boundary != PbsTokenKind.SEMICOLON
                && boundary != PbsTokenKind.RIGHT_BRACE
                && !startsStructuredStatement(boundary)
                && !isAssignmentStatementStart(offset)) return;

        context.reportRecoveredExpressionError(
                cursor.peek(), ParseErrors.E_PARSE_EXPECTED_TOKEN, message);
        while (cursor.match(PbsTokenKind.RIGHT_PAREN)) {
            // Resume at the confirmed boundary without losing the next statement.
        }
    }

    private PbsToken consume(final PbsTokenKind kind, final String message) {
        if (cursor.check(kind)) {
            return cursor.advance();
        }
        final var token = cursor.peek();
        context.report(
                token, ParseErrors.E_PARSE_EXPECTED_TOKEN, message + ", found " + token.kind());
        if (!cursor.isAtEnd()) {
            return cursor.advance();
        }
        return token;
    }
}
