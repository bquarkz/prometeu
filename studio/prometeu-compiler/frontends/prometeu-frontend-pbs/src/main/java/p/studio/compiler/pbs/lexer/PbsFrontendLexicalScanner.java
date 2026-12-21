package p.studio.compiler.pbs.lexer;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendLexicalToken;

public final class PbsFrontendLexicalScanner implements FrontendLexicalScanner {
    @Override
    public boolean supportsLineBasedRestart() {
        return true;
    }

    public List<FrontendLexicalToken> scan(
            String text,
            int offset,
            Runnable checkCancelled,
            Predicate<FrontendLexicalToken> stopAfterToken) {
        var result = new ArrayList<FrontendLexicalToken>();
        PbsLexer.layoutTokensUntil(
                text,
                offset,
                checkCancelled,
                token -> {
                    var lexical =
                            new FrontendLexicalToken(
                                    token.start(),
                                    token.end(),
                                    category(
                                            token.kind(),
                                            text.substring(token.start(), token.end())),
                                    styleKey(token, text));
                    result.add(lexical);
                    return stopAfterToken.test(lexical);
                });
        return List.copyOf(result);
    }

    private static String styleKey(PbsLexer.LayoutToken token, String text) {
        var kind =
                PbsSemanticKind.forToken(
                        new PbsToken(
                                token.kind(),
                                text.substring(token.start(), token.end()),
                                token.start(),
                                token.end()));
        return kind == null ? null : kind.semanticKey();
    }

    private static String category(PbsTokenKind kind, String lexeme) {
        if (PbsLexer.isKeyword(lexeme)) return "keyword";
        return switch (kind) {
            case COMMENT -> "comment";
            case STRING_LITERAL, DOC_TEXT_BLOCK -> "string";
            case INT_LITERAL, FLOAT_LITERAL, BOUNDED_LITERAL -> "number";
            case IDENTIFIER -> "identifier";
            case ASSET_ROUTE -> "asset";
            default -> "punctuation";
        };
    }
}
