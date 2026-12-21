package p.studio.compiler.services;

import java.util.List;
import java.util.function.Predicate;

/** Stateless lexical scanner restarted at an established default-state boundary. */
public interface FrontendLexicalScanner {
    /**
     * Opts into incremental restart. Every emitted token ends in the same default state; rescanning
     * from the start of a token yields the same suffix as a full scan. An edit cannot affect
     * recognition before the start of its previous line, except for a token crossing that boundary.
     * The scanner must not stop before its predicate accepts a token. Open tokens extending to EOF
     * are safe only at their start. Given unchanged remaining text, a token with equal bounds, text
     * and category must establish equivalent state for the remainder. The default is conservative
     * and forces a complete scan after edits.
     */
    default boolean supportsLineBasedRestart() {
        return false;
    }

    List<FrontendLexicalToken> scan(
            String text,
            int offset,
            Runnable checkCancelled,
            Predicate<FrontendLexicalToken> stopAfterToken);
}
