package p.studio.lsp.messages;

public record BaselineSelectionRange(
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter,
        BaselineSelectionRange parent) {

    public BaselineSelectionRange {
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("selection range coordinates must not be negative");
        }
    }
}
