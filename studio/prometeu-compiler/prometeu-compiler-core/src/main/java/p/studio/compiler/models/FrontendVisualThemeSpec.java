package p.studio.compiler.models;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record FrontendVisualThemeSpec(
        String themeId,
        String displayName,
        FrontendEditorPaletteSpec editorPalette,
        List<FrontendTokenStyleSpec> tokenStyles,
        ThemeTone tone) {

    public enum ThemeTone {
        DARK,
        LIGHT,
        UNSPECIFIED
    }

    public FrontendVisualThemeSpec(
            String themeId,
            String displayName,
            FrontendEditorPaletteSpec editorPalette,
            List<FrontendTokenStyleSpec> tokenStyles) {
        this(themeId, displayName, editorPalette, tokenStyles, ThemeTone.UNSPECIFIED);
    }

    public FrontendVisualThemeSpec {
        themeId = requireText(themeId, "themeId");
        displayName = requireText(displayName, "displayName");
        editorPalette = Objects.requireNonNull(editorPalette, "editorPalette");
        tone = Objects.requireNonNull(tone, "tone");
        tokenStyles = List.copyOf(Objects.requireNonNull(tokenStyles, "tokenStyles"));
        if (tokenStyles.isEmpty()) {
            throw new IllegalArgumentException("tokenStyles must not be empty");
        }
        final Map<String, FrontendTokenStyleSpec> bySemanticKey = new LinkedHashMap<>();
        for (final FrontendTokenStyleSpec tokenStyle : tokenStyles) {
            final FrontendTokenStyleSpec previous =
                    bySemanticKey.put(tokenStyle.semanticKey(), tokenStyle);
            if (previous != null) {
                throw new IllegalArgumentException(
                        "duplicate token style for semantic key: " + tokenStyle.semanticKey());
            }
        }
    }

    public FrontendTokenStyleSpec requireTokenStyle(final String semanticKey) {
        return tokenStyles.stream()
                .filter(tokenStyle -> tokenStyle.semanticKey().equals(semanticKey))
                .findFirst()
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "missing token style for semantic key: " + semanticKey));
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
