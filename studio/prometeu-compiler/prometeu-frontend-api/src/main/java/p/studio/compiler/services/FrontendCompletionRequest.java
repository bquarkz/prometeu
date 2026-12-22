package p.studio.compiler.services;

import java.util.Objects;

public record FrontendCompletionRequest(
        FrontendHighlightSnapshot sources,
        int caretUtf16,
        int anchorUtf16,
        FrontendCompletionTrigger trigger,
        boolean contextComplete) {
    public FrontendCompletionRequest {
        Objects.requireNonNull(sources);
        Objects.requireNonNull(trigger);
        int length = sources.document().text().length();
        if (caretUtf16 < 0 || caretUtf16 > length || anchorUtf16 < 0 || anchorUtf16 > length)
            throw new IllegalArgumentException("offset outside document");
        String text = sources.document().text();
        if (splitsSurrogate(text, caretUtf16) || splitsSurrogate(text, anchorUtf16))
            throw new IllegalArgumentException("offset splits surrogate pair");
    }

    private static boolean splitsSurrogate(String text, int offset) {
        return offset > 0
                && offset < text.length()
                && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset));
    }
}
