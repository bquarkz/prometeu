package p.studio.compiler.pbs.parser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** Parser for `mod.barrel` files. */
public final class PbsBarrelParser {
    private final PbsTokenCursor cursor;
    private final FileId fileId;
    private final DiagnosticSink diagnostics;
    private final Map<PbsAst.BarrelItem, Span> nameSpans = new LinkedHashMap<>();
    private final ArrayList<Span> parameterNameSpans = new ArrayList<>();

    private PbsBarrelParser(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final Runnable checkCancelled) {
        this.cursor = new PbsTokenCursor(tokens, checkCancelled);
        this.fileId = fileId;
        this.diagnostics = diagnostics;
    }

    public static PbsAst.BarrelFile parse(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics) {
        return parse(tokens, fileId, diagnostics, () -> {});
    }

    public static PbsAst.BarrelFile parse(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final Runnable checkCancelled) {
        return new PbsBarrelParser(tokens, fileId, diagnostics, checkCancelled).parseFile();
    }

    private PbsAst.BarrelFile parseFile() {
        final var items = new ArrayList<PbsAst.BarrelItem>();

        while (!cursor.isAtEnd()) {
            if (cursor.check(PbsTokenKind.EOF)) {
                break;
            }

            final var visibility = parseVisibility();
            if (visibility == null) {
                synchronizeToSemicolon();
                continue;
            }

            final var item = parseItem(visibility, cursor.previous());
            if (item != null) {
                items.add(item);
            }
        }

        final var eof = cursor.peek();
        return new PbsAst.BarrelFile(
                ReadOnlyList.wrap(items),
                span(0, eof.end()),
                nameSpans,
                ReadOnlyList.wrap(parameterNameSpans));
    }

    private PbsAst.Visibility parseVisibility() {
        if (cursor.match(PbsTokenKind.MOD)) {
            return PbsAst.Visibility.MOD;
        }
        if (cursor.match(PbsTokenKind.PUB)) {
            return PbsAst.Visibility.PUB;
        }

        report(
                cursor.peek(),
                ParseErrors.E_PARSE_UNEXPECTED_TOKEN,
                "Expected barrel visibility ('mod' or 'pub')");
        if (!cursor.isAtEnd()) {
            cursor.advance();
        }
        return null;
    }

    private PbsAst.BarrelItem parseItem(
            final PbsAst.Visibility visibility, final PbsToken visibilityToken) {
        if (cursor.match(PbsTokenKind.FN)) {
            return parseFunctionItem(visibility, visibilityToken);
        }
        if (cursor.check(PbsTokenKind.IDENTIFIER) && "rom".equals(cursor.peek().lexeme())) {
            final var rom = cursor.advance();
            var name = consume(PbsTokenKind.IDENTIFIER, "Expected ROM model name");
            var end = consume(PbsTokenKind.SEMICOLON, "Expected ';' after barrel item");
            return named(
                    new PbsAst.BarrelRomItem(
                            visibility,
                            name.lexeme(),
                            span(visibilityToken.start(), end.end()),
                            span(rom.start(), rom.end())),
                    name);
        }
        if (cursor.match(PbsTokenKind.STRUCT) || cursor.matchWord("mixin")) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.STRUCT);
        }
        if (cursor.match(PbsTokenKind.CONTRACT)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.CONTRACT);
        }
        if (cursor.match(PbsTokenKind.HOST)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.HOST);
        }
        if (cursor.match(PbsTokenKind.ERROR)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.ERROR);
        }
        if (cursor.match(PbsTokenKind.ENUM)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.ENUM);
        }
        if (cursor.match(PbsTokenKind.SERVICE)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.SERVICE);
        }
        if (cursor.match(PbsTokenKind.GLOBAL)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.GLOBAL);
        }
        if (cursor.match(PbsTokenKind.CONST)) {
            return parseSimpleItem(visibility, visibilityToken, PbsTokenKind.CONST);
        }

        report(
                cursor.peek(),
                ParseErrors.E_PARSE_UNEXPECTED_TOKEN,
                "Expected barrel declaration kind after visibility");
        synchronizeToSemicolon();
        return null;
    }

    private PbsAst.BarrelItem parseSimpleItem(
            final PbsAst.Visibility visibility,
            final PbsToken visibilityToken,
            final PbsTokenKind kind) {
        boolean mixin = "mixin".equals(cursor.previous().lexeme());
        final var name =
                consume(PbsTokenKind.IDENTIFIER, "Expected declaration name in barrel item");
        final var typeParameters =
                kind == PbsTokenKind.CONTRACT || kind == PbsTokenKind.STRUCT
                        ? new PbsTypeParser(
                                        new PbsParserContext(
                                                cursor,
                                                fileId,
                                                diagnostics,
                                                PbsParser.ParseMode.ORDINARY))
                                .parseTypeParameters()
                        : ReadOnlyList.<PbsAst.TypeParameter>empty();
        final var semicolon = consume(PbsTokenKind.SEMICOLON, "Expected ';' after barrel item");
        final var itemSpan = span(visibilityToken.start(), semicolon.end());

        final PbsAst.BarrelItem item =
                switch (kind) {
                    case STRUCT ->
                            new PbsAst.BarrelStructItem(
                                    visibility, name.lexeme(), typeParameters, mixin, itemSpan);
                    case CONTRACT ->
                            new PbsAst.BarrelContractItem(
                                    visibility, name.lexeme(), typeParameters, itemSpan);
                    case HOST -> new PbsAst.BarrelHostItem(visibility, name.lexeme(), itemSpan);
                    case ERROR -> new PbsAst.BarrelErrorItem(visibility, name.lexeme(), itemSpan);
                    case ENUM -> new PbsAst.BarrelEnumItem(visibility, name.lexeme(), itemSpan);
                    case SERVICE ->
                            new PbsAst.BarrelServiceItem(visibility, name.lexeme(), itemSpan);
                    case GLOBAL -> new PbsAst.BarrelGlobalItem(visibility, name.lexeme(), itemSpan);
                    case CONST -> new PbsAst.BarrelConstItem(visibility, name.lexeme(), itemSpan);

                    default -> null;
                };
        return named(item, name);
    }

    private PbsAst.BarrelFunctionItem parseFunctionItem(
            final PbsAst.Visibility visibility, final PbsToken visibilityToken) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected function name in barrel item");
        final var typeParameters =
                new PbsTypeParser(
                                new PbsParserContext(
                                        cursor, fileId, diagnostics, PbsParser.ParseMode.ORDINARY))
                        .parseTypeParameters();
        consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after function name");

        final var parameterTypes = new ArrayList<PbsAst.TypeRef>();
        if (!cursor.check(PbsTokenKind.RIGHT_PAREN)) {
            do {
                final var parameter =
                        consume(
                                PbsTokenKind.IDENTIFIER,
                                "Expected parameter name in barrel function signature");
                final var colon =
                        consume(
                                PbsTokenKind.COLON,
                                "Expected ':' after parameter name in barrel function signature");
                if (parameter.kind() == PbsTokenKind.IDENTIFIER
                        && colon.kind() == PbsTokenKind.COLON) {
                    parameterNameSpans.add(span(parameter.start(), parameter.end()));
                }
                parameterTypes.add(parseTypeRef());
            } while (cursor.match(PbsTokenKind.COMMA));
        }
        final var rightParen =
                consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after barrel function parameters");
        final var returnSpec = parseCallableReturnSpec(rightParen);

        final var semicolon =
                consume(PbsTokenKind.SEMICOLON, "Expected ';' after barrel function item");
        return named(
                new PbsAst.BarrelFunctionItem(
                        visibility,
                        name.lexeme(),
                        typeParameters,
                        ReadOnlyList.wrap(parameterTypes),
                        returnSpec.kind(),
                        returnSpec.returnType(),
                        returnSpec.resultErrorType(),
                        span(visibilityToken.start(), semicolon.end())),
                name);
    }

    private <T extends PbsAst.BarrelItem> T named(T item, PbsToken name) {
        if (item != null && name.end() > name.start()) {
            nameSpans.put(item, span(name.start(), name.end()));
        }
        return item;
    }

    private ParsedReturnSpec parseCallableReturnSpec(final PbsToken anchorToken) {
        if (cursor.match(PbsTokenKind.ARROW)) {
            return parseReturnSpecFromMarker();
        }

        if (cursor.match(PbsTokenKind.COLON)) {
            report(
                    cursor.previous(),
                    ParseErrors.E_PARSE_INVALID_RETURN_ANNOTATION,
                    "Barrel return annotations must use '->' syntax");
            return parseReturnSpecFromMarker();
        }

        final var inferredSpan = span(anchorToken.end(), anchorToken.end());
        return new ParsedReturnSpec(
                PbsAst.ReturnKind.INFERRED_UNIT, PbsAst.TypeRef.unit(inferredSpan), null);
    }

    private ParsedReturnSpec parseReturnSpecFromMarker() {
        if (cursor.match(PbsTokenKind.RESULT)) {
            final var resultToken = cursor.previous();
            consume(PbsTokenKind.LESS, "Expected '<' after 'result'");
            final var errorType = parseTypeRef();
            new PbsTypeParser(
                            new PbsParserContext(
                                    cursor,
                                    fileId,
                                    diagnostics,
                                    PbsParser.ParseMode.INTERFACE_MODULE))
                    .consumeTypeClose();

            final PbsAst.TypeRef payloadType;
            if (isTypeStart(cursor.peek().kind())) {
                payloadType = parseTypeRef();
            } else {
                payloadType = PbsAst.TypeRef.unit(span(resultToken.end(), resultToken.end()));
            }

            return new ParsedReturnSpec(PbsAst.ReturnKind.RESULT, payloadType, errorType);
        }

        final var typeRef = parseTypeRef();
        if (typeRef.kind() == PbsAst.TypeRefKind.UNIT) {
            return new ParsedReturnSpec(PbsAst.ReturnKind.EXPLICIT_UNIT, typeRef, null);
        }
        return new ParsedReturnSpec(PbsAst.ReturnKind.PLAIN, typeRef, null);
    }

    private PbsAst.TypeRef parseTypeRef() {
        return new PbsTypeParser(
                        new PbsParserContext(
                                cursor, fileId, diagnostics, PbsParser.ParseMode.INTERFACE_MODULE))
                .parseTypeRef();
    }

    private boolean isTypeStart(final PbsTokenKind kind) {
        return switch (kind) {
            case OPTIONAL, VOID, SELF, IDENTIFIER, LEFT_PAREN -> true;
            default -> false;
        };
    }

    private void synchronizeToSemicolon() {
        while (!cursor.isAtEnd()) {
            if (cursor.match(PbsTokenKind.SEMICOLON)) {
                return;
            }
            if (cursor.check(PbsTokenKind.MOD) || cursor.check(PbsTokenKind.PUB)) {
                return;
            }
            cursor.advance();
        }
    }

    private PbsToken consume(final PbsTokenKind kind, final String message) {
        if (cursor.check(kind)) {
            return cursor.advance();
        }
        final var token = cursor.peek();
        report(token, ParseErrors.E_PARSE_EXPECTED_TOKEN, message + ", found " + token.kind());
        if (!cursor.isAtEnd()) {
            return cursor.advance();
        }
        return token;
    }

    private Span span(final long start, final long end) {
        return new Span(fileId, start, end);
    }

    private void report(final PbsToken token, final ParseErrors parseErrors, final String message) {
        Diagnostics.error(
                diagnostics,
                parseErrors.name(),
                message,
                new Span(fileId, token.start(), token.end()));
    }

    private record ParsedReturnSpec(
            PbsAst.ReturnKind kind, PbsAst.TypeRef returnType, PbsAst.TypeRef resultErrorType) {}
}
