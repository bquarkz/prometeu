package p.studio.ui.javafx.code;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import p.studio.api.session.ProjectLanguageService.ThemeTone;
import p.studio.api.session.ProjectLanguageService.TokenStyle;
import p.studio.api.session.ProjectLanguageService.ViewTheme;
import p.studio.ui.javafx.appearance.Theme;

/** Converts structured provider styles into scoped CSS without admitting provider-supplied CSS. */
final class CodeTokenStyles {
    private static final int MAX_STYLES = 256;
    private final Map<Identity, String> classes = new LinkedHashMap<>();
    private final Map<String, Entry> entries = new TreeMap<>();
    private final List<ViewTheme> themes;
    private final String defaultThemeId;

    private record Identity(String semanticKey, TokenStyle unkeyedStyle) {}

    private record Entry(String semanticKey, TokenStyle fallback) {}

    CodeTokenStyles(List<ViewTheme> themes, String defaultThemeId) {
        this.themes = themes;
        this.defaultThemeId = defaultThemeId;
        // A provider catalogue supplies the same classes and rules across presentation passes.
        themes.stream()
                .filter(theme -> theme.id().equals(defaultThemeId))
                .findFirst()
                .ifPresent(theme ->
                        theme.stylesBySemanticKey().entrySet().stream()
                                .sorted(Map.Entry.comparingByKey())
                                .limit(MAX_STYLES)
                                .forEach(entry -> {
                                    var style = new Entry(entry.getKey(), entry.getValue());
                                    entries.put(
                                            className(new Identity(entry.getKey(), null)), style);
                                }));
    }

    private CodeTokenStyles(CodeTokenStyles source) {
        themes = source.themes;
        defaultThemeId = source.defaultThemeId;
        entries.putAll(source.entries);
    }

    String register(String semanticKey, TokenStyle style) {
        boolean keyed = semanticKey != null && !semanticKey.isEmpty();
        var key = new Identity(keyed ? semanticKey : "", keyed ? null : style);
        var existing = classes.get(key);
        if (existing != null) {
            return existing;
        }
        if (classes.size() == MAX_STYLES) {
            return null;
        }
        var name = className(key);
        classes.put(key, name);
        entries.putIfAbsent(name, new Entry(key.semanticKey(), style));
        return name;
    }

    private static String className(Identity identity) {
        // Provider keys stay out of CSS selectors.
        var style = identity.unkeyedStyle();
        var value =
                style == null
                        ? "key:" + identity.semanticKey()
                        : "style:"
                                + (isRgb(style.foreground()) ? style.foreground() : "")
                                + style.italic()
                                + style.bold()
                                + style.underline();
        return "code-token-" + UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    boolean compatibleWith(CodeTokenStyles other) {
        return defaultThemeId.equals(other.defaultThemeId) && themes.equals(other.themes);
    }

    CodeTokenStyles copy() {
        return new CodeTokenStyles(this);
    }

    void retain(CodeTokenStyles source, String cssClass) {
        var entry = source.entries.get(cssClass);
        if (entry != null) {
            entries.putIfAbsent(cssClass, entry);
        }
    }

    String stylesheet(Theme theme) {
        var matching = matchingTheme(theme);
        var css = new StringBuilder();
        if (matching != null && matching.palette() != null) {
            var palette = matching.palette();
            appendColor(
                    css,
                    ".code-editor .paragraph-text .text",
                    "-fx-fill",
                    palette.baseForeground());
            appendColor(css, ".code-editor .caret", "-fx-stroke", palette.baseForeground());
            appendColor(css, ".code-editor .selection", "-fx-fill", palette.selectionBackground());
            appendColor(
                    css, ".code-editor .lineno", "-fx-text-fill", palette.lineNumberForeground());
        }
        for (var rule : entries.entrySet()) {
            var entry = rule.getValue();
            var declared =
                    matching == null || entry.semanticKey().isEmpty()
                            ? null
                            : matching.stylesBySemanticKey().get(entry.semanticKey());
            var style = declared == null ? entry.fallback() : declared;
            if (style == null) {
                continue;
            }
            css.append(".code-editor .paragraph-text .text.").append(rule.getKey()).append(" { ");
            if (themes.isEmpty() || declared != null) {
                appendColorValue(css, "-fx-fill", style.foreground());
            }
            if (style.bold()) {
                css.append("-fx-font-weight: bold; ");
            }
            if (style.italic()) {
                css.append("-fx-font-style: italic; ");
            }
            if (style.underline()) {
                css.append("-fx-underline: true; ");
            }
            css.append("}\n");
        }
        return css.isEmpty()
                ? null
                : "data:text/css;base64,"
                        + Base64.getEncoder()
                                .encodeToString(css.toString().getBytes(StandardCharsets.UTF_8));
    }

    private ViewTheme matchingTheme(Theme theme) {
        var tone = theme.dark() ? ThemeTone.DARK : ThemeTone.LIGHT;
        ViewTheme first = null;
        for (var candidate : themes) {
            if (candidate.tone() == tone) {
                if (candidate.id().equals(defaultThemeId)) {
                    return candidate;
                }
                if (first == null) {
                    first = candidate;
                }
            }
        }
        return first;
    }

    private static void appendColor(
            StringBuilder css, String selector, String property, String value) {
        if (isRgb(value)) {
            css.append(selector).append(" { ");
            appendColorValue(css, property, value);
            css.append("}\n");
        }
    }

    private static void appendColorValue(StringBuilder css, String property, String value) {
        if (isRgb(value)) {
            css.append(property).append(": ").append(value).append("; ");
        }
    }

    private static boolean isRgb(String value) {
        if (value == null || value.length() != 7 || value.charAt(0) != '#') {
            return false;
        }
        for (int i = 1; i < value.length(); i++) {
            if ("0123456789abcdefABCDEF".indexOf(value.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }
}
