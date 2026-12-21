package p.studio.compiler.pbs.parser;

import java.util.ArrayList;
import p.studio.compiler.pbs.PbsPrimitiveTypes;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsTypeParser {
    private static final int MAX_NAMED_TUPLE_ARITY = 6;
    private static final int MAX_TYPE_DEPTH = 256;
    private int typeDepth;

    private final PbsParserContext context;
    private final PbsTokenCursor cursor;

    PbsTypeParser(final PbsParserContext context) {
        this.context = context;
        this.cursor = context.cursor();
    }

    ArrayList<PbsAst.Parameter> parseParametersUntilRightParen() {
        final var parameters = new ArrayList<PbsAst.Parameter>();
        if (cursor.check(PbsTokenKind.RIGHT_PAREN)) {
            return parameters;
        }

        do {
            final var parameterStart = cursor.peek();
            final var parameterName = consume(PbsTokenKind.IDENTIFIER, "Expected parameter name");
            final var colon = consume(PbsTokenKind.COLON, "Expected ':' after parameter name");
            if (colon.kind() == PbsTokenKind.COLON)
                context.presentName(parameterName, PbsSemanticKind.PARAMETER);
            final var typeRef = parseTypeRef();
            parameters.add(
                    new PbsAst.Parameter(
                            parameterName.lexeme(),
                            typeRef,
                            context.span(parameterStart.start(), typeRef.span().getEnd())));
        } while (cursor.match(PbsTokenKind.COMMA));

        return parameters;
    }

    ParsedReturnSpec parseCallableReturnSpec(final PbsToken anchorToken) {
        if (cursor.match(PbsTokenKind.ARROW)) {
            return parseReturnSpecFromMarker();
        }

        if (cursor.match(PbsTokenKind.COLON)) {
            context.report(
                    cursor.previous(),
                    ParseErrors.E_PARSE_INVALID_RETURN_ANNOTATION,
                    "Return annotations must use '->' syntax");
            return parseReturnSpecFromMarker();
        }

        final var inferredSpan = context.span(anchorToken.end(), anchorToken.end());
        return new ParsedReturnSpec(
                PbsAst.ReturnKind.INFERRED_UNIT, PbsAst.TypeRef.unit(inferredSpan), null);
    }

    PbsAst.TypeRef parseTypeRef() {
        if (typeDepth >= MAX_TYPE_DEPTH) {
            var token = cursor.peek();
            context.report(
                    token,
                    ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                    "Type nesting exceeds compiler limit of " + MAX_TYPE_DEPTH);
            if (!cursor.isAtEnd()) cursor.advance();
            return PbsAst.TypeRef.error(context.span(token.start(), token.end()));
        }
        typeDepth++;
        try {
            return parseTypeRefBody();
        } finally {
            typeDepth--;
        }
    }

    private PbsAst.TypeRef parseTypeRefBody() {
        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.peek().lexeme().equals("Fn")) {
            var start = cursor.advance();
            consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after Fn");
            var inputs = new ArrayList<PbsAst.NamedTypeField>();
            if (!cursor.check(PbsTokenKind.RIGHT_PAREN))
                do {
                    var type = parseTypeRef();
                    inputs.add(new PbsAst.NamedTypeField(null, type, type.span()));
                } while (cursor.match(PbsTokenKind.COMMA));
            consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after Fn parameter types");
            consume(PbsTokenKind.ARROW, "Fn requires an explicit result type");
            var output = parseTypeRef();
            return PbsAst.TypeRef.function(
                    ReadOnlyList.wrap(inputs),
                    output,
                    context.span(start.start(), output.span().getEnd()));
        }
        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.peek().lexeme().equals("rom_array")) {
            var start = cursor.advance();
            consume(PbsTokenKind.LESS, "Expected rom_array<T>");
            var element = parseTypeRef();
            var close = consumeTypeClose();
            return PbsAst.TypeRef.romArray(element, context.span(start.start(), close.end()));
        }
        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.peek().lexeme().equals("rom_table")) {
            var token = cursor.advance();
            return PbsAst.TypeRef.romTable(context.span(token.start(), token.end()));
        }
        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.peek().lexeme().equals("rom_map")) {
            var start = cursor.advance();
            consume(PbsTokenKind.LESS, "Expected rom_map<str, T>");
            var key = parseTypeRef();
            consume(PbsTokenKind.COMMA, "Expected comma between ROM map key and value types");
            var element = parseTypeRef();
            var close = consumeTypeClose();
            if (!"str".equals(key.surface())) {
                context.report(
                        start,
                        ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                        "ROM maps require str keys");
            }
            return PbsAst.TypeRef.romMap(element, context.span(start.start(), close.end()));
        }
        if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.peek().lexeme().equals("array")) {
            final var start = cursor.advance();
            if (!cursor.match(PbsTokenKind.LESS)) {
                context.report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                        "Array types use array<T>; legacy array T and array[N] T are not supported");
                return PbsAst.TypeRef.error(context.span(start.start(), start.end()));
            }
            var inner = parseTypeRef();
            var close = consumeTypeClose();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                context.report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                        "Nested arrays use array<array<T>>, not array<T>[N]");
            }
            return PbsAst.TypeRef.array(inner, context.span(start.start(), close.end()));
        }

        if (cursor.match(PbsTokenKind.OPTIONAL)) {
            final var optionalToken = cursor.previous();
            final var inner = parseTypeRef();
            if (inner.kind() == PbsAst.TypeRefKind.UNIT) {
                context.report(
                        optionalToken,
                        ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                        "'optional void' is not a valid type surface");
            }
            return PbsAst.TypeRef.optional(
                    inner, context.span(optionalToken.start(), inner.span().getEnd()));
        }

        if (cursor.match(PbsTokenKind.VOID)) {
            final var token = cursor.previous();
            return PbsAst.TypeRef.unit(context.span(token.start(), token.end()));
        }

        if (cursor.match(PbsTokenKind.SELF)) {
            final var token = cursor.previous();
            return PbsAst.TypeRef.self(context.span(token.start(), token.end()));
        }

        if (cursor.match(PbsTokenKind.IDENTIFIER)) {
            final var token = cursor.previous();
            if (PbsPrimitiveTypes.contains(token.lexeme()))
                context.presentName(token, PbsSemanticKind.BUILTIN_TYPE);
            if (cursor.match(PbsTokenKind.LESS)) {
                var arguments = new ArrayList<PbsAst.TypeRef>();
                if (!cursor.check(PbsTokenKind.GREATER)
                        && !cursor.check(PbsTokenKind.GREATER_EQUAL)) {
                    do {
                        arguments.add(parseTypeRef());
                    } while (cursor.match(PbsTokenKind.COMMA));
                } else
                    context.report(
                            cursor.peek(),
                            ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                            "Contract type arguments must be explicit and nonempty");
                var close = consumeTypeClose();
                return PbsAst.TypeRef.applied(
                        token.lexeme(),
                        ReadOnlyList.wrap(arguments),
                        context.span(token.start(), close.end()));
            }
            return PbsAst.TypeRef.simple(token.lexeme(), context.span(token.start(), token.end()));
        }

        if (cursor.match(PbsTokenKind.LEFT_PAREN)) {
            final var open = cursor.previous();
            if (cursor.match(PbsTokenKind.RIGHT_PAREN)) {
                return PbsAst.TypeRef.unit(context.span(open.start(), cursor.previous().end()));
            }

            if (cursor.check(PbsTokenKind.IDENTIFIER) && cursor.checkNext(PbsTokenKind.COLON)) {
                final var fields = parseNamedTupleTypeFields();
                final var close =
                        consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after named tuple type");
                return PbsAst.TypeRef.namedTuple(
                        ReadOnlyList.wrap(fields), context.span(open.start(), close.end()));
            }

            final var inner = parseTypeRef();
            final var close = consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after grouped type");
            return PbsAst.TypeRef.group(inner, context.span(open.start(), close.end()));
        }

        final var token = cursor.peek();
        context.report(token, ParseErrors.E_PARSE_EXPECTED_TOKEN, "Expected type surface");
        if (!cursor.isAtEnd()) {
            cursor.advance();
        }
        return PbsAst.TypeRef.error(context.span(token.start(), token.end()));
    }

    private ParsedReturnSpec parseReturnSpecFromMarker() {
        if (cursor.match(PbsTokenKind.RESULT)) {
            final var resultToken = cursor.previous();
            consume(PbsTokenKind.LESS, "Expected '<' after 'result'");
            final var errorType = parseTypeRef();
            consumeTypeClose();

            final PbsAst.TypeRef payloadType;
            if (isTypeStart(cursor.peek().kind())) {
                payloadType = parseTypeRef();
            } else {
                payloadType =
                        PbsAst.TypeRef.unit(context.span(resultToken.end(), resultToken.end()));
            }

            return new ParsedReturnSpec(PbsAst.ReturnKind.RESULT, payloadType, errorType);
        }

        final var typeRef = parseTypeRef();
        if (typeRef.kind() == PbsAst.TypeRefKind.UNIT) {
            return new ParsedReturnSpec(PbsAst.ReturnKind.EXPLICIT_UNIT, typeRef, null);
        }
        return new ParsedReturnSpec(PbsAst.ReturnKind.PLAIN, typeRef, null);
    }

    private ArrayList<PbsAst.NamedTypeField> parseNamedTupleTypeFields() {
        final var fields = new ArrayList<PbsAst.NamedTypeField>();
        do {
            final var label = consume(PbsTokenKind.IDENTIFIER, "Expected tuple field label");
            consume(PbsTokenKind.COLON, "Expected ':' after tuple field label");
            final var typeRef = parseTypeRef();
            fields.add(
                    new PbsAst.NamedTypeField(
                            label.lexeme(),
                            typeRef,
                            context.span(label.start(), typeRef.span().getEnd())));
            if (fields.size() == MAX_NAMED_TUPLE_ARITY + 1) {
                context.report(
                        label,
                        ParseErrors.E_PARSE_INVALID_TYPE_SURFACE,
                        "Named tuple type arity must be between 1 and 6 fields");
            }
        } while (cursor.match(PbsTokenKind.COMMA) && !cursor.check(PbsTokenKind.RIGHT_PAREN));
        return fields;
    }

    private boolean isTypeStart(final PbsTokenKind kind) {
        return kind == PbsTokenKind.IDENTIFIER
                || kind == PbsTokenKind.SELF
                || kind == PbsTokenKind.OPTIONAL
                || kind == PbsTokenKind.VOID
                || kind == PbsTokenKind.LEFT_PAREN;
    }

    PbsAst.TypeRef parseArrayElementType() {
        // Count the constructor's outer array just as an annotated array type.
        typeDepth++;
        try {
            return parseTypeRef();
        } finally {
            typeDepth--;
        }
    }

    PbsToken consumeTypeClose() {
        var close = cursor.consumeTypeClose();
        if (close != null) return close;
        var token = cursor.peek();
        context.report(
                token, ParseErrors.E_PARSE_EXPECTED_TOKEN, "Expected '>' after type argument");
        return new PbsToken(PbsTokenKind.GREATER, "", token.start(), token.start());
    }

    ReadOnlyList<PbsAst.TypeParameter> parseTypeParameters() {
        var parameters = new ArrayList<PbsAst.TypeParameter>();
        if (!cursor.match(PbsTokenKind.LESS)) return ReadOnlyList.empty();
        do {
            var token = consume(PbsTokenKind.IDENTIFIER, "Expected type parameter name");
            parameters.add(
                    new PbsAst.TypeParameter(
                            token.lexeme(), context.span(token.start(), token.end())));
        } while (cursor.match(PbsTokenKind.COMMA));
        consumeTypeClose();
        return ReadOnlyList.wrap(parameters);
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

    record ParsedReturnSpec(
            PbsAst.ReturnKind kind, PbsAst.TypeRef returnType, PbsAst.TypeRef resultErrorType) {}
}
