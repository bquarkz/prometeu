package p.studio.compiler.pbs.parser;

import java.util.HashMap;
import java.util.Map;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** High-level manual parser facade for PBS source files. */
public final class PbsParser {
    public record PresentedSource(PbsAst.File file, Map<Integer, PbsSemanticKind> names) {}

    public record HighlightSource(PbsAst.File file, boolean declarationsAreIntact) {}

    public enum ParseMode {
        ORDINARY,
        INTERFACE_MODULE
    }

    private final PbsParserContext context;
    private final PbsTokenCursor cursor;
    private final PbsTopLevelParser topLevelParser;
    private final PbsBlockParser blockParser;
    private final PbsExprParser expressionParser;

    private PbsParser(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final ParseMode parseMode,
            final Map<Integer, PbsSemanticKind> presentation) {
        this(tokens, fileId, diagnostics, parseMode, presentation, () -> {});
    }

    private PbsParser(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final ParseMode parseMode,
            final Map<Integer, PbsSemanticKind> presentation,
            final Runnable checkCancelled) {
        this.context =
                new PbsParserContext(
                        new PbsTokenCursor(tokens, checkCancelled),
                        fileId,
                        diagnostics,
                        parseMode,
                        presentation);
        this.cursor = context.cursor();

        final var exprParser = new PbsExprParser(context, this::parseExpressionSurfaceBlock);
        this.expressionParser = exprParser;
        final var attributeParser = new PbsAttributeParser(context, this::isTopLevelRestartToken);
        final var typeParser = new PbsTypeParser(context);

        this.blockParser = new PbsBlockParser(context, exprParser, typeParser);

        final var declarationParser =
                new PbsDeclarationParser(
                        context,
                        exprParser,
                        attributeParser,
                        typeParser,
                        blockParser::parseBlock,
                        this::consumeDeclarationTerminator,
                        this::synchronizeTopLevel);
        this.topLevelParser = new PbsTopLevelParser(context, attributeParser, declarationParser);
    }

    public static PbsAst.File parse(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics) {
        return parse(tokens, fileId, diagnostics, ParseMode.ORDINARY);
    }

    public static PbsAst.File parse(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final ParseMode parseMode) {
        return new PbsParser(tokens, fileId, diagnostics, parseMode, null).parseFile();
    }

    public static PbsAst.File parse(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final ParseMode parseMode,
            final Runnable checkCancelled) {
        return new PbsParser(tokens, fileId, diagnostics, parseMode, null, checkCancelled)
                .parseFile();
    }

    public static PresentedSource parseForPresentation(
            ReadOnlyList<PbsToken> tokens, ParseMode parseMode) {
        return parseForPresentation(tokens, parseMode, () -> {});
    }

    public static HighlightSource parseForHighlightDependencies(
            ReadOnlyList<PbsToken> tokens,
            FileId fileId,
            DiagnosticSink diagnostics,
            ParseMode parseMode,
            Runnable checkCancelled) {
        final var parser =
                new PbsParser(tokens, fileId, diagnostics, parseMode, null, checkCancelled);
        final var file = parser.parseFile();
        return new HighlightSource(file, parser.context.declarationsAreIntact());
    }

    public static PresentedSource parseForPresentation(
            ReadOnlyList<PbsToken> tokens, ParseMode parseMode, Runnable checkCancelled) {
        return parseForPresentation(tokens, FileId.none(), parseMode, checkCancelled);
    }

    public static PresentedSource parseForPresentation(
            ReadOnlyList<PbsToken> tokens,
            FileId fileId,
            ParseMode parseMode,
            Runnable checkCancelled) {
        final var names = new HashMap<Integer, PbsSemanticKind>();
        final var file =
                new PbsParser(
                                tokens,
                                fileId,
                                DiagnosticSink.empty(),
                                parseMode,
                                names,
                                checkCancelled)
                        .parseFile();
        return new PresentedSource(file, Map.copyOf(names));
    }

    private PbsAst.File parseFile() {
        return topLevelParser.parseFile();
    }

    /** Parses a complete expression fragment using the same grammar as a source file. */
    public static PbsAst.Expression parseExpression(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics) {
        return parseExpression(tokens, fileId, diagnostics, false);
    }

    /** Keeps expression fragments with confirmed parser recoveries for editor presentation. */
    public static PbsAst.Expression parseExpressionForPresentation(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics) {
        return parseExpression(tokens, fileId, diagnostics, true);
    }

    private static PbsAst.Expression parseExpression(
            final ReadOnlyList<PbsToken> tokens,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            boolean allowRecovery) {
        final var parser = new PbsParser(tokens, fileId, diagnostics, ParseMode.ORDINARY, null);
        final var expression = parser.expressionParser.parseExpression();
        var usable =
                allowRecovery ? parser.context.declarationsAreIntact() : !diagnostics.hasErrors();
        return parser.cursor.isAtEnd() && usable ? expression : null;
    }

    private PbsAst.Block parseExpressionSurfaceBlock(final String message) {
        return blockParser.parseBlock(message);
    }

    private long consumeDeclarationTerminator() {
        var end = cursor.previous().end();
        var parenDepth = 0;
        while (!cursor.isAtEnd()) {
            final var token = cursor.peek();
            if (parenDepth == 0 && token.kind() == PbsTokenKind.SEMICOLON) {
                return cursor.advance().end();
            }
            if (parenDepth == 0 && token.kind() == PbsTokenKind.LEFT_BRACE) {
                return consumeBalancedBraces(cursor.advance());
            }

            final var consumed = cursor.advance();
            end = consumed.end();
            if (consumed.kind() == PbsTokenKind.LEFT_PAREN) {
                parenDepth++;
            } else if (consumed.kind() == PbsTokenKind.RIGHT_PAREN) {
                parenDepth = Math.max(0, parenDepth - 1);
            }
        }
        return end;
    }

    private long consumeBalancedBraces(final PbsToken leftBrace) {
        var depth = 1;
        var end = leftBrace.end();
        while (!cursor.isAtEnd() && depth > 0) {
            final var token = cursor.advance();
            end = token.end();
            if (token.kind() == PbsTokenKind.LEFT_BRACE) {
                depth++;
            } else if (token.kind() == PbsTokenKind.RIGHT_BRACE) {
                depth--;
            }
        }
        if (depth > 0) {
            context.report(
                    cursor.peek(),
                    ParseErrors.E_PARSE_EXPECTED_TOKEN,
                    "Expected '}' to close declaration body");
        }
        return end;
    }

    private void synchronizeTopLevel() {
        while (!cursor.isAtEnd()) {
            if (isTopLevelRestartToken(cursor.peek().kind())) {
                return;
            }
            if (cursor.match(PbsTokenKind.SEMICOLON)) {
                return;
            }
            cursor.advance();
        }
    }

    private boolean isTopLevelRestartToken(final PbsTokenKind kind) {
        return kind == PbsTokenKind.FN
                || kind == PbsTokenKind.IMPORT
                || kind == PbsTokenKind.DECLARE
                || kind == PbsTokenKind.IMPLEMENTS
                || kind == PbsTokenKind.LEFT_BRACKET;
    }
}
