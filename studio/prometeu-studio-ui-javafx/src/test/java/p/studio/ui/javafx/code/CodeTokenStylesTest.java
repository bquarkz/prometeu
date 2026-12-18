package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectLanguageService.EditorPalette;
import p.studio.api.session.ProjectLanguageService.ThemeTone;
import p.studio.api.session.ProjectLanguageService.TokenStyle;
import p.studio.api.session.ProjectLanguageService.ViewTheme;
import p.studio.ui.javafx.appearance.Theme;

class CodeTokenStylesTest {
    @Test
    void declaredRolesUseTheSameStylesheetAndClassesAcrossTokenSets() {
        var type = new TokenStyle("#56d4dd", false, false, false);
        var identifier = new TokenStyle("#d4d4d4", false, false, false);
        var theme =
                new ViewTheme(
                        "dark",
                        ThemeTone.DARK,
                        new EditorPalette("#ffffff", "#123456", "#abcdef"),
                        Map.of("type", type, "identifier", identifier));
        var first = new CodeTokenStyles(List.of(theme), "dark");
        var second = new CodeTokenStyles(List.of(theme), "dark");
        var firstIdentifier = first.register("identifier", identifier);
        var secondType = second.register("type", type);
        assertEquals(first.stylesheet(Theme.DARK), second.stylesheet(Theme.DARK));
        assertEquals(firstIdentifier, second.register("identifier", identifier));
        assertEquals(secondType, first.register("type", type));
        assertNotEquals(firstIdentifier, secondType);
    }

    @Test
    void legacyStylesKeepExactRgbInBothSkins() {
        var styles = new CodeTokenStyles(List.of(), "");
        var cssClass = styles.register("", new TokenStyle("#8b949e", true, false, false));
        var dark = stylesheet(styles, Theme.DARK);
        assertEquals(dark, stylesheet(styles, Theme.LIGHT));
        assertTrue(dark.contains(cssClass + " { -fx-fill: #8b949e; -fx-font-style: italic;"));
    }

    @Test
    void missingToneUsesOnlyDeclaredTypographyAndHostPalette() {
        var fallback = new TokenStyle("#8b949e", true, false, true);
        var palette = new EditorPalette("#ffffff", "#123456", "#abcdef");
        var styles =
                new CodeTokenStyles(
                        List.of(
                                new ViewTheme(
                                        "legacy",
                                        ThemeTone.UNSPECIFIED,
                                        palette,
                                        Map.of("comment", fallback))),
                        "legacy");
        var cssClass = styles.register("comment", fallback);
        var css = stylesheet(styles, Theme.DARK);
        assertEquals(css, stylesheet(styles, Theme.LIGHT));
        assertTrue(css.contains(cssClass + " { -fx-font-style: italic; -fx-underline: true;"));
        assertFalse(css.contains("#"));
    }

    @Test
    void rejectsUntrustedColorValuesAndKeepsOpaqueKeysOutOfCss() {
        var unsafe = "#fff; -fx-font-size: 99px";
        var fallback = new TokenStyle(unsafe, false, true, false);
        var key = "comment{ .caret";
        var palette = new EditorPalette(unsafe, "#123456", "#12345g");
        var styles =
                new CodeTokenStyles(
                        List.of(
                                new ViewTheme(
                                        "dark", ThemeTone.DARK, palette, Map.of(key, fallback))),
                        "dark");
        styles.register(key, fallback);
        var css = stylesheet(styles, Theme.DARK);
        assertFalse(css.contains(unsafe));
        assertFalse(css.contains(key));
        assertFalse(css.contains(".lineno"));
        assertFalse(css.contains(".caret"));
        assertTrue(css.contains(".selection { -fx-fill: #123456;"));
        assertTrue(css.contains("-fx-font-weight: bold;"));
    }

    private static String stylesheet(CodeTokenStyles styles, Theme theme) {
        var uri = styles.stylesheet(theme);
        return new String(
                Base64.getDecoder().decode(uri.substring(uri.indexOf(',') + 1)),
                StandardCharsets.UTF_8);
    }
}
