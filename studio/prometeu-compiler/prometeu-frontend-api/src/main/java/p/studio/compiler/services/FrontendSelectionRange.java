package p.studio.compiler.services;

public record FrontendSelectionRange(
        int startOffset,
        int endOffset,
        FrontendSelectionRange parent) {

    public FrontendSelectionRange {
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
        }
    }
}
