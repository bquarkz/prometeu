package p.studio.compiler.services;

public record FrontendFoldingRange(
        int startOffset,
        int endOffset) {

    public FrontendFoldingRange {
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
        }
    }
}
