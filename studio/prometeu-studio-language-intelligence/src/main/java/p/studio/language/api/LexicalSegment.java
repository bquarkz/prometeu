package p.studio.language.api;

public record LexicalSegment(int start, int end, String category, String styleKey) {
    public LexicalSegment(int start, int end, String category) {
        this(start, end, category, null);
    }
}
