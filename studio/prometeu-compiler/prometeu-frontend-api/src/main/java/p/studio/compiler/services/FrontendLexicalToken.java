package p.studio.compiler.services;

/** A lexical token emitted by a frontend scanner. */
public record FrontendLexicalToken(int start, int end, String category, String styleKey) {
    public FrontendLexicalToken(int start, int end, String category) {
        this(start, end, category, null);
    }
}
