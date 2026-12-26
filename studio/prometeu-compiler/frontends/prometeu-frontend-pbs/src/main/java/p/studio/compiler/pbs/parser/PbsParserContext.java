package p.studio.compiler.pbs.parser;

import java.util.Map;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;

final class PbsParserContext {
    private final PbsTokenCursor cursor;
    private final FileId fileId;
    private final DiagnosticSink diagnostics;
    private final PbsParser.ParseMode parseMode;
    private final Map<Integer, PbsSemanticKind> presentation;
    private int loopDepth;
    private int recoveredExpressionErrors;

    PbsParserContext(
            final PbsTokenCursor cursor,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            final PbsParser.ParseMode parseMode) {
        this(cursor, fileId, diagnostics, parseMode, null);
    }

    PbsParserContext(
            PbsTokenCursor cursor,
            FileId fileId,
            DiagnosticSink diagnostics,
            PbsParser.ParseMode parseMode,
            Map<Integer, PbsSemanticKind> presentation) {
        this.cursor = cursor;
        this.fileId = fileId;
        this.diagnostics = diagnostics;
        this.parseMode = parseMode;
        this.presentation = presentation;
    }

    /** Records the exact identifier consumed when building a syntax node. */
    void presentName(PbsToken token, PbsSemanticKind kind) {
        if (presentation != null
                && token.kind() == PbsTokenKind.IDENTIFIER
                && token.end() > token.start()) {
            presentation.put(token.start(), kind);
        }
    }

    PbsTokenCursor cursor() {
        return cursor;
    }

    DiagnosticSink diagnostics() {
        return diagnostics;
    }

    PbsParser.ParseMode parseMode() {
        return parseMode;
    }

    void enterLoop() {
        loopDepth++;
    }

    void exitLoop() {
        loopDepth--;
    }

    boolean isInsideLoop() {
        return loopDepth > 0;
    }

    Span span(final long start, final long end) {
        return new Span(fileId, start, end);
    }

    void report(final PbsToken token, final ParseErrors parseErrors, final String message) {
        Diagnostics.error(
                diagnostics, parseErrors.name(), message, span(token.start(), token.end()));
    }

    void reportRecoveredExpressionSemicolon(PbsToken token) {
        reportRecoveredExpressionError(
                token, ParseErrors.E_PARSE_EXPECTED_TOKEN, "Expected ';' after expression");
    }

    void reportRecoveredExpressionError(PbsToken token, ParseErrors error, String message) {
        recoveredExpressionErrors++;
        report(token, error, message);
    }

    int recoveredExpressionErrors() {
        return recoveredExpressionErrors;
    }

    boolean declarationsAreIntact() {
        return diagnostics.errorCount() == recoveredExpressionErrors;
    }
}
