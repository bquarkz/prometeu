package p.studio.ui.javafx.preferences;

import java.util.Locale;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.prefs.Preferences;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;

/** The only preferences adapter. Its codec is independent of OS storage and JavaFX. */
public final class UserSettingsStore implements SettingsStore {
    private final Preferences node;
    private final Locale systemLocale;
    private final Consumer<String> diagnostics;

    public UserSettingsStore(Preferences node, Locale systemLocale, Consumer<String> diagnostics) {
        this.node = node;
        this.systemLocale = systemLocale;
        this.diagnostics = diagnostics;
    }

    @Override
    public PresentationSettings load() {
        Properties values = new Properties();
        try {
            for (String key :
                    new String[] {
                        "theme",
                        "language",
                        "typeface",
                        "scale",
                        "editorTypeface",
                        "terminalTypeface",
                        "debuggerTypeface",
                        "iconSet",
                        "sceneSelectionColor"
                    }) {
                String value = node.get(key, null);
                if (value != null) values.setProperty(key, value);
            }
        } catch (RuntimeException ex) {
            diagnostics.accept("Cannot read UI preferences: " + ex.getMessage());
        }
        return decode(values, systemLocale, diagnostics);
    }

    @Override
    public void save(PresentationSettings settings) {
        try {
            Properties values = encode(settings);
            values.forEach((key, value) -> node.put((String) key, (String) value));
            node.flush();
        } catch (Exception ex) {
            diagnostics.accept("Cannot save UI preferences: " + ex.getMessage());
        }
    }

    public static PresentationSettings decode(
            Properties values, Locale locale, Consumer<String> diagnostics) {
        PresentationSettings fallback = PresentationSettings.defaults(locale);
        Theme theme = readTheme(values.getProperty("theme"), fallback.theme(), diagnostics);
        StudioLanguage language =
                read(
                        StudioLanguage.class,
                        values.getProperty("language"),
                        fallback.language(),
                        diagnostics);
        Typeface typeface =
                readFont(values.getProperty("typeface"), fallback.typeface(), diagnostics);
        EditorTypeface editorTypeface =
                readEditorFont(
                        values.getProperty("editorTypeface"),
                        fallback.editorTypeface(),
                        diagnostics);
        Typeface terminalTypeface =
                readFont(
                        values.getProperty("terminalTypeface"),
                        fallback.terminalTypeface(),
                        diagnostics);
        Typeface debuggerTypeface =
                readFont(
                        values.getProperty("debuggerTypeface"),
                        fallback.debuggerTypeface(),
                        diagnostics);
        IconSet iconSet = readIcons(values.getProperty("iconSet"), fallback.iconSet(), diagnostics);
        String selectionColor =
                values.getProperty("sceneSelectionColor", fallback.sceneSelectionColor());
        if (!selectionColor.matches("#[0-9a-fA-F]{6}")) {
            diagnostics.accept("Invalid Scene selection color; using default");
            selectionColor = fallback.sceneSelectionColor();
        }
        double scale = fallback.scale();
        if (values.containsKey("scale"))
            try {
                double value = Double.parseDouble(values.getProperty("scale"));
                if (!Double.isFinite(value) || value < .75 || value > 2)
                    throw new IllegalArgumentException();
                scale = value;
            } catch (RuntimeException ex) {
                diagnostics.accept("Invalid UI scale; using default");
            }
        return new PresentationSettings(
                theme,
                language,
                typeface,
                scale,
                editorTypeface,
                terminalTypeface,
                debuggerTypeface,
                iconSet,
                selectionColor);
    }

    public static Properties encode(PresentationSettings settings) {
        Properties values = new Properties();
        values.setProperty("theme", settings.theme().name());
        values.setProperty("language", settings.language().name());
        values.setProperty("typeface", settings.typeface().name());
        values.setProperty("scale", Double.toString(settings.scale()));
        values.setProperty("editorTypeface", settings.editorTypeface().name());
        values.setProperty("terminalTypeface", settings.terminalTypeface().name());
        values.setProperty("debuggerTypeface", settings.debuggerTypeface().name());
        values.setProperty("iconSet", settings.iconSet().name());
        values.setProperty("sceneSelectionColor", settings.sceneSelectionColor());
        return values;
    }

    private static IconSet readIcons(String value, IconSet fallback, Consumer<String> diagnostics) {
        if (value == null) return fallback;
        try {
            return IconSet.valueOf(value);
        } catch (IllegalArgumentException ex) {
            diagnostics.accept("Invalid icon set preference; using default");
            return fallback;
        }
    }

    private static Theme readTheme(String value, Theme fallback, Consumer<String> diagnostics) {
        if (value == null) return fallback;
        try {
            return Theme.valueOf(value);
        } catch (IllegalArgumentException ex) {
            diagnostics.accept("Invalid theme preference; using default");
            return fallback;
        }
    }

    private static Typeface readFont(
            String value, Typeface fallback, Consumer<String> diagnostics) {
        if (value == null) return fallback;
        try {
            return Typeface.valueOf(value);
        } catch (IllegalArgumentException ex) {
            diagnostics.accept("Invalid font preference; using default");
            return fallback;
        }
    }

    private static EditorTypeface readEditorFont(
            String value, EditorTypeface fallback, Consumer<String> diagnostics) {
        if (value == null) return fallback;
        try {
            return EditorTypeface.valueOf(value);
        } catch (IllegalArgumentException ex) {
            diagnostics.accept("Invalid editor font preference; using default");
            return fallback;
        }
    }

    private static <T extends Enum<T>> T read(
            Class<T> type, String value, T fallback, Consumer<String> diagnostics) {
        if (value == null) return fallback;
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ex) {
            diagnostics.accept("Invalid preference " + type.getSimpleName() + "; using default");
            return fallback;
        }
    }
}
