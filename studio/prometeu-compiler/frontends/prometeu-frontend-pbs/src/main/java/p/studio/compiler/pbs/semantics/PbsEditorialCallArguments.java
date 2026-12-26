package p.studio.compiler.pbs.semantics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialCallArguments {
    private final PbsEditorialTokens lexical;
    private final ReadOnlyList<PbsToken> tokens;
    private final FileId fileId;
    private final Runnable check;

    PbsEditorialCallArguments(PbsEditorialTokens lexical, FileId fileId, Runnable check) {
        this.lexical = lexical;
        this.tokens = lexical.all();
        this.fileId = fileId;
        this.check = check;
    }

    ArgumentSite siteAt(
            int offset,
            IntFunction<String> suppressedGenericFunction,
            IntPredicate explicitGenericCall) {
        var closing = new ArrayDeque<PbsTokenKind>();
        boolean nested = false;
        int parameter = 0;
        for (int i = tokens.size() - 1; i >= 0; i--) {
            check.run();
            var token = lexical.token(i);
            if (token.start() >= offset) continue;
            switch (token.kind()) {
                case RIGHT_PAREN, RIGHT_BRACKET, RIGHT_BRACE -> closing.push(token.kind());
                case LEFT_PAREN, LEFT_BRACKET, LEFT_BRACE -> {
                    if (!closing.isEmpty()) {
                        var expectedClose = matchingClose(token.kind());
                        if (closing.pop() != expectedClose) return null;
                    } else {
                        if (token.kind() == PbsTokenKind.LEFT_BRACE) return null;
                        if (isLambdaHeader(i)) return null;
                        if (token.kind() == PbsTokenKind.LEFT_PAREN) {
                            var suppressed = suppressedGenericFunction.apply(i);
                            if (suppressed != null || opensArgumentList(i, explicitGenericCall))
                                return new ArgumentSite(i, parameter, nested, suppressed);
                        }
                        nested = true;
                    }
                }
                case COMMA -> {
                    if (closing.isEmpty() && !nested) parameter++;
                }
                case SEMICOLON, LET, RETURN, BREAK, CONTINUE -> {
                    if (closing.isEmpty()) return null;
                }
                default -> {}
            }
        }
        return null;
    }

    private boolean isLambdaHeader(int open) {
        var before = lexical.previousSignificantTokenIndex(open);
        if (before == null) return false;
        if (lexical.token(open).kind() == PbsTokenKind.LEFT_BRACKET)
            return lexical.token(before).kind() == PbsTokenKind.FN;
        if (lexical.token(before).kind() != PbsTokenKind.RIGHT_BRACKET) return false;
        for (var index = lexical.previousSignificantTokenIndex(before);
                index != null;
                index = lexical.previousSignificantTokenIndex(index)) {
            var kind = lexical.token(index).kind();
            if (kind == PbsTokenKind.LEFT_BRACKET) {
                var introducer = lexical.previousSignificantTokenIndex(index);
                return introducer != null && lexical.token(introducer).kind() == PbsTokenKind.FN;
            }
            if (kind != PbsTokenKind.IDENTIFIER && kind != PbsTokenKind.COMMA) return false;
        }
        return false;
    }

    private boolean opensArgumentList(int open, IntPredicate explicitGenericCall) {
        var callee = lexical.previousSignificantTokenIndex(open);
        if (callee == null) return false;
        return switch (lexical.token(callee).kind()) {
            case RIGHT_PAREN, RIGHT_BRACKET, SOME, OK, ERR -> true;
            case BANG -> {
                var operand = lexical.previousSignificantTokenIndex(callee);
                yield operand != null
                        && switch (lexical.token(operand).kind()) {
                            case IDENTIFIER, RIGHT_PAREN, RIGHT_BRACKET, BANG -> true;
                            default -> false;
                        };
            }
            case IDENTIFIER -> {
                var preceding = lexical.previousSignificantTokenIndex(callee);
                yield preceding == null
                        || switch (lexical.token(preceding).kind()) {
                            case FN, CTOR, STRUCT, BUILTIN, CONTRACT, CALLBACK, ENUM, ERROR ->
                                    false;
                            default -> true;
                        };
            }
            case GREATER, GREATER_EQUAL -> explicitGenericCall.test(callee);
            default -> false;
        };
    }

    int endOfCall(int callOpen) {
        var closing = new ArrayDeque<PbsTokenKind>();
        for (var token : tokens) {
            check.run();
            if (token.start() < callOpen) continue;
            switch (token.kind()) {
                case LEFT_PAREN, LEFT_BRACKET, LEFT_BRACE ->
                        closing.push(matchingClose(token.kind()));
                case RIGHT_PAREN, RIGHT_BRACKET, RIGHT_BRACE -> {
                    if (closing.isEmpty() || closing.pop() != token.kind() || closing.isEmpty())
                        return token.start();
                }
                case SEMICOLON, LET, RETURN, BREAK, CONTINUE -> {
                    if (!closing.contains(PbsTokenKind.RIGHT_BRACE)) return token.start();
                }
                default -> {}
            }
        }
        return tokens.getLast().start();
    }

    private PbsTokenKind matchingClose(PbsTokenKind open) {
        return switch (open) {
            case LEFT_PAREN -> PbsTokenKind.RIGHT_PAREN;
            case LEFT_BRACKET -> PbsTokenKind.RIGHT_BRACKET;
            case LEFT_BRACE -> PbsTokenKind.RIGHT_BRACE;
            default -> throw new IllegalArgumentException("Expected an opening delimiter");
        };
    }

    record CompletedInvocation(PbsToken open, PbsToken close) {}

    CompletedInvocation completedInvocation(int nameEnd) {
        PbsToken open = null;
        int parentheses = 0;
        for (var token : tokens) {
            check.run();
            if (token.start() < nameEnd || token.kind() == PbsTokenKind.COMMENT) continue;
            if (token.kind() == PbsTokenKind.LEFT_PAREN) {
                if (open == null) open = token;
                parentheses++;
            } else if (parentheses == 0) {
                return null;
            } else if (token.kind() == PbsTokenKind.RIGHT_PAREN && --parentheses == 0) {
                return new CompletedInvocation(open, token);
            }
        }
        return null;
    }

    SignatureArguments readCompleted(CompletedInvocation invocation) {
        var close = invocation.close().start();
        var arguments = read(invocation.open().start(), close, close, -1, false);
        return arguments.closed() ? arguments : null;
    }

    SignatureArguments read(
            int callOpen, int offset, int end, int ignoredEnd, boolean allowRecovery) {
        var fragment = new ArrayList<PbsToken>();
        fragment.add(new PbsToken(PbsTokenKind.IDENTIFIER, "signature", callOpen, callOpen));
        var commas = new ArrayList<Integer>();
        boolean pendingArgument = ignoredEnd >= offset;
        int prefixSize = 1;
        boolean closed = false;
        boolean canClose = end < tokens.get(tokens.size() - 1).start();
        boolean intersectedToken = false;
        for (var token : tokens) {
            check.run();
            if (token.start() < callOpen || token.kind() == PbsTokenKind.COMMENT) continue;
            if (pendingArgument && token.start() >= offset) {
                fragment.add(new PbsToken(PbsTokenKind.IDENTIFIER, "", offset, ignoredEnd));
                pendingArgument = false;
            }
            if (token.start() >= offset && token.start() < ignoredEnd) continue;
            if (token.start() >= end) {
                closed = token.start() == end && token.kind() == PbsTokenKind.RIGHT_PAREN;
                break;
            }
            if (token.kind() == PbsTokenKind.EOF || !canClose && token.start() >= offset) break;
            if (token.start() < offset && token.end() > offset) intersectedToken = true;
            if (token.kind() == PbsTokenKind.COMMA) commas.add(fragment.size());
            fragment.add(token);
            if (token.end() <= offset) prefixSize++;
        }
        var arguments = closed ? parseSignatureArguments(fragment, end, allowRecovery) : null;
        if (arguments != null) {
            int activeParameter = 0;
            for (int i = 1; i < arguments.size(); i++) {
                var previousEnd = arguments.get(i - 1).span().getEnd();
                var nextStart = arguments.get(i).span().getStart();
                boolean passedComma =
                        commas.stream()
                                .map(fragment::get)
                                .anyMatch(comma ->
                                        comma.start() >= previousEnd
                                                && comma.end() <= nextStart
                                                && comma.end() <= offset);
                if (passedComma) activeParameter = i;
            }
            return new SignatureArguments(arguments, true, false, false, activeParameter);
        }

        var prefix = fragment.subList(0, prefixSize);
        arguments =
                intersectedToken
                        ? null
                        : parseSignatureArguments(prefix, offset, allowRecovery);
        boolean nextArgument = arguments == null;
        boolean unknownArgument = arguments == null;
        // Keep the earlier arguments even when the argument at the caret has no valid
        // expression yet. The parser decides which commas actually delimit arguments.
        for (int i = commas.size() - 1; arguments == null && i >= 0; i--) {
            check.run();
            int comma = commas.get(i);
            if (comma >= prefixSize) continue;
            arguments =
                    parseSignatureArguments(prefix.subList(0, comma), offset, allowRecovery);
            if (arguments != null) unknownArgument = intersectedToken || comma + 1 < prefixSize;
        }
        if (arguments == null)
            return new SignatureArguments(ReadOnlyList.empty(), false, false, true, -1);
        return new SignatureArguments(
                arguments,
                false,
                nextArgument,
                unknownArgument,
                Math.max(0, arguments.size() - (nextArgument ? 0 : 1)));
    }

    private ReadOnlyList<PbsAst.Expression> parseSignatureArguments(
            List<PbsToken> prefix, int offset, boolean allowRecovery) {
        if (prefix.size() < 2) return null;
        var fragment = new ArrayList<>(prefix);
        fragment.add(new PbsToken(PbsTokenKind.RIGHT_PAREN, ")", offset, offset));
        fragment.add(new PbsToken(PbsTokenKind.EOF, "", offset, offset));
        var tokens = ReadOnlyList.wrap(fragment);
        var diagnostics = DiagnosticSink.empty();
        var expression =
                allowRecovery
                        ? PbsParser.parseExpressionForPresentation(tokens, fileId, diagnostics)
                        : PbsParser.parseExpression(tokens, fileId, diagnostics);
        return expression instanceof PbsAst.CallExpr call ? call.arguments() : null;
    }

    record ArgumentSite(int openToken, int parameter, boolean nested, String suppressedGenericFunction) {}

    record SignatureArguments(
            ReadOnlyList<PbsAst.Expression> expressions,
            boolean closed,
            boolean nextArgument,
            boolean unknownArgument,
            int parameterIndex) {
        SignatureArguments enteredArguments() {
            if (expressions.isEmpty()
                    || !(expressions.get(expressions.size() - 1)
                            instanceof PbsAst.IdentifierExpr id)
                    || !id.name().isEmpty()) return this;

            // The parser preserves an empty trailing slot for positioning the caret.
            // Only completed arguments contribute type evidence to signature compatibility.
            return new SignatureArguments(
                    ReadOnlyList.wrap(expressions.asList().subList(0, expressions.size() - 1)),
                    false,
                    true,
                    unknownArgument,
                    parameterIndex);
        }

        int activeParameter(int fallback) {
            return parameterIndex < 0 ? fallback : parameterIndex;
        }
    }
}
