package p.studio.compiler.pbs.parser;

import java.util.ArrayList;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.utilities.structures.ReadOnlyList;

/**
 * Lightweight cursor used by the manual parser to navigate the token stream.
 *
 * <p>This type keeps token access logic out of the higher-level parser so the declaration parser
 * can read more like grammar and less like array plumbing.
 */
final class PbsTokenCursor {
    private final ArrayList<PbsToken> tokens = new ArrayList<>();
    private int current;
    private final Runnable checkCancelled;

    PbsTokenCursor(final ReadOnlyList<PbsToken> tokens) {
        this(tokens, () -> {});
    }

    PbsTokenCursor(final ReadOnlyList<PbsToken> tokens, Runnable checkCancelled) {
        this.checkCancelled = checkCancelled;
        for (final var token : tokens) {
            checkCancelled.run();
            if (token.kind() == PbsTokenKind.COMMENT) {
                continue;
            }
            this.tokens.add(token);
        }
    }

    PbsTokenCursor fork() {
        var copy = new PbsTokenCursor(ReadOnlyList.wrap(tokens), checkCancelled);
        copy.current = current;
        return copy;
    }

    void commit(PbsTokenCursor copy) {
        tokens.clear();
        tokens.addAll(copy.tokens);
        current = copy.current;
    }

    /** Peel one type closer without changing expression tokenization. */
    PbsToken consumeTypeClose() {
        var token = peek();
        if (!token.lexeme().startsWith(">")) return null;
        if (token.lexeme().equals(">")) return advance();
        var rest = token.lexeme().substring(1);
        var kind =
                switch (rest) {
                    case "=" -> PbsTokenKind.EQUAL;
                    case ">" -> PbsTokenKind.GREATER;
                    case ">=" -> PbsTokenKind.GREATER_EQUAL;
                    default -> null;
                };
        if (kind == null) return null;
        var close = new PbsToken(PbsTokenKind.GREATER, ">", token.start(), token.start() + 1);
        tokens.set(current, close);
        tokens.add(current + 1, new PbsToken(kind, rest, token.start() + 1, token.end()));
        return advance();
    }

    /** Consumes the next token if it matches any provided kind. */
    boolean matchWord(String word) {
        if (!check(PbsTokenKind.IDENTIFIER) || !word.equals(peek().lexeme())) return false;
        advance();
        return true;
    }

    boolean match(final PbsTokenKind... kinds) {
        for (final var kind : kinds) {
            if (check(kind)) {
                advance();
                return true;
            }
        }
        return false;
    }

    /** Returns whether the current token matches the expected kind. */
    boolean check(final PbsTokenKind kind) {
        if (isAtEnd()) return kind == PbsTokenKind.EOF;
        return peek().kind() == kind;
    }

    /** Advances to the next token and returns the previously current token. */
    PbsToken advance() {
        checkCancelled.run();
        if (!isAtEnd()) current++;
        return previous();
    }

    /** Returns whether the cursor reached the synthetic EOF token. */
    boolean isAtEnd() {
        return peek().kind() == PbsTokenKind.EOF;
    }

    /** Returns the current token without consuming it. */
    PbsToken peek() {
        return tokens.get(current);
    }

    /** Returns the most recently consumed token. */
    PbsToken previous() {
        return tokens.get(Math.max(current - 1, 0));
    }

    /** Returns the token at a positive lookahead offset from current token. */
    PbsToken peek(final int offset) {
        final var index = Math.min(current + Math.max(offset, 0), tokens.size() - 1);
        return tokens.get(index);
    }

    /** Returns whether the token at lookahead offset 1 matches the expected kind. */
    boolean checkNext(final PbsTokenKind kind) {
        return peek(1).kind() == kind;
    }
}
