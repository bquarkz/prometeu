package p.studio.lsp.messages;

public record BaselineFoldingRange(
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter) {

    public BaselineFoldingRange {
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("folding range coordinates must not be negative");
        }
    }
}
