package p.studio.api.session;

import java.util.*;

public record ViewTheme(
        String id,
        ThemeTone tone,
        EditorPalette palette,
        Map<String, TokenStyle> stylesBySemanticKey) {
    public ViewTheme {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tone, "tone");
        Objects.requireNonNull(palette, "palette");
        stylesBySemanticKey = Map.copyOf(stylesBySemanticKey);
    }
}
