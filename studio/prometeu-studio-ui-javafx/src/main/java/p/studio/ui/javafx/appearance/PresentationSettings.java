package p.studio.ui.javafx.appearance;

import java.util.Locale;
import java.util.Objects;
import p.studio.ui.javafx.i18n.StudioLanguage;

public record PresentationSettings(
        Theme theme,
        StudioLanguage language,
        Typeface typeface,
        double scale,
        EditorTypeface editorTypeface,
        Typeface terminalTypeface,
        Typeface debuggerTypeface,
        IconSet iconSet,
        String sceneSelectionColor) {
    public PresentationSettings(
            Theme theme,
            StudioLanguage language,
            Typeface typeface,
            double scale,
            EditorTypeface editorTypeface,
            Typeface terminalTypeface,
            Typeface debuggerTypeface,
            IconSet iconSet) {
        this(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                "#FFD700");
    }

    public PresentationSettings(
            Theme theme, StudioLanguage language, Typeface typeface, double scale) {
        this(
                theme,
                language,
                typeface,
                scale,
                EditorTypeface.PIXEL_OPERATOR,
                Typeface.COZETTE,
                Typeface.COZETTE,
                IconSet.PIXELARTICONS);
    }

    public PresentationSettings(
            Theme theme,
            StudioLanguage language,
            Typeface typeface,
            double scale,
            EditorTypeface editorTypeface) {
        this(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                Typeface.COZETTE,
                Typeface.COZETTE,
                IconSet.PIXELARTICONS);
    }

    public PresentationSettings(
            Theme theme,
            StudioLanguage language,
            Typeface typeface,
            double scale,
            EditorTypeface editorTypeface,
            Typeface terminalTypeface,
            Typeface debuggerTypeface) {
        this(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                IconSet.PIXELARTICONS);
    }

    public PresentationSettings {
        Objects.requireNonNull(theme);
        Objects.requireNonNull(language);
        Objects.requireNonNull(typeface);
        Objects.requireNonNull(editorTypeface);
        Objects.requireNonNull(terminalTypeface);
        Objects.requireNonNull(debuggerTypeface);
        Objects.requireNonNull(iconSet);
        if (sceneSelectionColor == null || !sceneSelectionColor.matches("#[0-9a-fA-F]{6}"))
            throw new IllegalArgumentException("Invalid Scene selection color");
        if (!Double.isFinite(scale) || scale < 0.75 || scale > 2.0)
            throw new IllegalArgumentException("Scale must be between 0.75 and 2.0");
    }

    public static PresentationSettings defaults(Locale locale) {
        return new PresentationSettings(
                Theme.DARK, StudioLanguage.system(locale), Typeface.DEPARTURE, 1.0);
    }

    public PresentationSettings withTheme(Theme v) {
        return new PresentationSettings(
                v,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withLanguage(StudioLanguage v) {
        return new PresentationSettings(
                theme,
                v,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withTypeface(Typeface v) {
        return new PresentationSettings(
                theme,
                language,
                v,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withScale(double v) {
        return new PresentationSettings(
                theme,
                language,
                typeface,
                v,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withEditorTypeface(EditorTypeface v) {
        return new PresentationSettings(
                theme,
                language,
                typeface,
                scale,
                v,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withTerminalTypeface(Typeface v) {
        return new PresentationSettings(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                v,
                debuggerTypeface,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withDebuggerTypeface(Typeface v) {
        return new PresentationSettings(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                v,
                iconSet,
                sceneSelectionColor);
    }

    public PresentationSettings withIconSet(IconSet v) {
        return new PresentationSettings(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                v,
                sceneSelectionColor);
    }

    public PresentationSettings withSceneSelectionColor(String color) {
        return new PresentationSettings(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                color);
    }
}
