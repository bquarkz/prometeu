package p.studio.language.api;

import java.util.Map;

public record HighlightTheme(
        String id,
        boolean dark,
        Map<String, HighlightStyle> styles,
        HighlightEditorPalette editorPalette) {
    public HighlightTheme(String id, boolean dark, Map<String, HighlightStyle> styles) {
        this(id, dark, styles, null);
    }

    public HighlightTheme {
        styles = Map.copyOf(styles);
    }
}
