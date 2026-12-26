package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import p.studio.compiler.pbs.lexer.LexErrors;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** Lexical information used by editorial queries on the authored document. */
final class PbsEditorialTokens {
    private final ReadOnlyList<PbsToken> tokens;
    private final List<Span> unterminatedLiterals;
    private final Runnable check;

    PbsEditorialTokens(String sourceText, Runnable check) {
        this.check = check;
        var lexicalIssues = DiagnosticSink.empty();
        tokens = PbsLexer.lex(sourceText, FileId.none(), lexicalIssues, Integer.MAX_VALUE, check);
        unterminatedLiterals =
                lexicalIssues.stream()
                        .filter(issue ->
                                LexErrors.E_LEX_UNTERMINATED_STRING.name().equals(issue.getCode())
                                        || LexErrors.E_LEX_UNTERMINATED_DOC_TEXT_BLOCK
                                                .name()
                                                .equals(issue.getCode()))
                        .map(issue -> issue.getSpan())
                        .toList();
    }

    ReadOnlyList<PbsToken> all() {
        return tokens;
    }

    PbsToken token(int index) {
        return tokens.get(index);
    }

    boolean inSignatureLiteralOrComment(int offset) {
        for (var token : tokens) {
            check.run();
            if (token.start() >= offset) break;
            if ((token.kind() == PbsTokenKind.STRING_LITERAL
                            || token.kind() == PbsTokenKind.DOC_TEXT_BLOCK
                            || token.kind() == PbsTokenKind.COMMENT)
                    && offset < token.end()) return true;
        }
        return unterminatedLiterals.stream()
                .anyMatch(span -> span.getStart() < offset && offset <= span.getEnd());
    }

    Integer identifierTokenIndexAt(final int offset) {
        for (int index = 0; index < tokens.size(); index += 1) {
            final PbsToken token = tokens.get(index);
            if (token.kind() == PbsTokenKind.IDENTIFIER
                    && token.start() <= offset
                    && token.end() > offset) {
                return index;
            }
        }
        return null;
    }

    PbsToken completionWord(int offset) {
        for (var token : tokens) {
            if (token.start() > offset) break;
            if (token.end() >= offset
                    && (token.kind() == PbsTokenKind.IDENTIFIER
                            || PbsLexer.isKeyword(token.lexeme()))) {
                return token;
            }
        }
        return null;
    }

    boolean inCompletionLiteralOrComment(int offset) {
        for (var token : tokens) {
            if (token.start() > offset) break;
            if (token.start() < offset
                    && (token.kind() == PbsTokenKind.COMMENT && token.end() >= offset
                            || (token.kind() == PbsTokenKind.STRING_LITERAL
                                            || token.kind() == PbsTokenKind.DOC_TEXT_BLOCK
                                            || token.kind() == PbsTokenKind.INT_LITERAL
                                            || token.kind() == PbsTokenKind.FLOAT_LITERAL
                                            || token.kind() == PbsTokenKind.BOUNDED_LITERAL)
                                    && token.end() > offset)) {
                return true;
            }
        }
        return unterminatedLiterals.stream()
                .anyMatch(span -> span.getStart() < offset && offset <= span.getEnd());
    }

    Integer previousSignificantTokenIndexAt(final int offset) {
        for (int index = tokens.size() - 1; index >= 0; index -= 1) {
            final PbsToken token = tokens.get(index);
            if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                continue;
            }
            if (token.end() <= offset) {
                return index;
            }
        }
        return null;
    }

    Integer previousSignificantTokenIndex(final int index) {
        for (int cursor = index - 1; cursor >= 0; cursor -= 1) {
            final PbsToken token = tokens.get(cursor);
            if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                continue;
            }
            return cursor;
        }
        return null;
    }

    List<String> resolveChainSegmentsEndingAt(final int endTokenIndex) {
        final ArrayList<String> reversedSegments = new ArrayList<>();
        int cursor = endTokenIndex;
        boolean expectIdentifier = true;
        while (cursor >= 0) {
            final PbsToken token = tokens.get(cursor);
            if (token.kind() == PbsTokenKind.COMMENT || token.kind() == PbsTokenKind.EOF) {
                cursor -= 1;
                continue;
            }
            if (expectIdentifier) {
                if (token.kind() == PbsTokenKind.IDENTIFIER) {
                    reversedSegments.add(token.lexeme());
                    expectIdentifier = false;
                    cursor -= 1;
                    continue;
                }
                if (token.kind() == PbsTokenKind.THIS) {
                    reversedSegments.add("this");
                }
                break;
            }
            if (token.kind() != PbsTokenKind.DOT) {
                break;
            }
            expectIdentifier = true;
            cursor -= 1;
        }
        Collections.reverse(reversedSegments);
        return List.copyOf(reversedSegments);
    }
}
