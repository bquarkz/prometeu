package p.studio.compiler.services;

import java.util.Objects;

public record FrontendCompletionEdit(
        int startUtf16, int endUtf16, String text, int caretAfterUtf16) {
    public FrontendCompletionEdit {
        Objects.requireNonNull(text);
        if (startUtf16 < 0 || endUtf16 < startUtf16 || caretAfterUtf16 < 0)
            throw new IllegalArgumentException("invalid completion edit");
    }
}
