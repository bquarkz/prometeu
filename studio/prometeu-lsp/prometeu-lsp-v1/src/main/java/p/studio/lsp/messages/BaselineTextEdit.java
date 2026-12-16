package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineTextEdit(
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter,
        String newText) {

    public BaselineTextEdit {
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("text edit coordinates must not be negative");
        }
        newText = Objects.requireNonNull(newText, "newText");
    }
}
