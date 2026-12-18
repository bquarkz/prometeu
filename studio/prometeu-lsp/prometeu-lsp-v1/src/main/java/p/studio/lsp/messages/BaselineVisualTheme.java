package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineVisualTheme(
        String themeId,
        String displayName,
        BaselineEditorPalette editorPalette,
        List<BaselineTokenStyle> tokenStyles,
        ThemeTone tone) {

    public enum ThemeTone {
        DARK,
        LIGHT,
        UNSPECIFIED
    }

    public BaselineVisualTheme(
            String themeId,
            String displayName,
            BaselineEditorPalette editorPalette,
            List<BaselineTokenStyle> tokenStyles) {
        this(themeId, displayName, editorPalette, tokenStyles, ThemeTone.UNSPECIFIED);
    }

    public BaselineVisualTheme {
        themeId = requireText(themeId, "themeId");
        displayName = requireText(displayName, "displayName");
        editorPalette = Objects.requireNonNull(editorPalette, "editorPalette");
        tone = Objects.requireNonNull(tone, "tone");
        tokenStyles = List.copyOf(Objects.requireNonNull(tokenStyles, "tokenStyles"));
        if (tokenStyles.isEmpty()) {
            throw new IllegalArgumentException("tokenStyles must not be empty");
        }
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
