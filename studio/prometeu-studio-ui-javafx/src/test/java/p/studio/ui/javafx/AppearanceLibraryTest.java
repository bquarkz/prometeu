package p.studio.ui.javafx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.appearance.AppearanceLibrary;
import p.studio.core.appearance.FileAppearanceLibrary;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class AppearanceLibraryTest {
    @TempDir Path temp;

    @Test void importsEachKindIndependentlyAndDoesNotReplaceExistingIds() throws Exception {
        var library = new FileAppearanceLibrary(temp.resolve("library"));
        var font = archive("font.zip", Map.of("appearance.properties", metadata("font", "small"),
                "LICENSE.txt", "font license", "font.ttf", "font bytes"));
        var theme = archive("theme.zip", Map.of("appearance.properties", metadata("theme", "small"),
                "LICENSE.txt", "theme license", "theme.css", ".studio-root {}"));
        var icons = archive("icons.zip", Map.of("appearance.properties", metadata("icons", "small"),
                "LICENSE.txt", "icon license", "svg/save.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><path d=\"M1 1h2v2z\"/></svg>"));
        assertThrows(IOException.class, () -> library.importArchive(theme, AppearanceLibrary.Kind.FONT));
        assertTrue(library.installed(AppearanceLibrary.Kind.THEME).isEmpty());
        var fontResource = library.importArchive(font);
        library.importArchive(theme);
        library.importArchive(icons);
        for (var kind : AppearanceLibrary.Kind.values()) {
            assertEquals(1, library.installed(kind).size());
            assertEquals("small", library.installed(kind).getFirst().id());
        }
        assertThrows(IOException.class, () -> library.importArchive(font));
        assertTrue(Files.size(fontResource.directory().resolve("font.ttf")) > 1000);
    }

    @Test void rejectsTraversalAndIncompletePackagesWithoutPublishing() throws Exception {
        var library = new FileAppearanceLibrary(temp.resolve("library"));
        var traversal = archive("bad.zip", Map.of("../escaped", "bad"));
        assertThrows(IOException.class, () -> library.importArchive(traversal));
        assertFalse(Files.exists(temp.resolve("escaped")));
        var missing = archive("missing.zip", Map.of("appearance.properties", metadata("font", "bad")));
        assertThrows(IOException.class, () -> library.importArchive(missing));
        assertTrue(library.installed(AppearanceLibrary.Kind.FONT).isEmpty());
    }

    @Test void installedFontChoicesSurviveMissingResourceAndReturnWhenReinstalled() throws Exception {
        var library = new FileAppearanceLibrary(temp.resolve("fonts"));
        Path archive = temp.resolve("real-font.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (var entry : Map.of("appearance.properties", metadata("font", "pixel").getBytes(StandardCharsets.UTF_8),
                    "LICENSE.txt", "license".getBytes(StandardCharsets.UTF_8),
                    "font.ttf", getClass().getResourceAsStream("/p/studio/ui/javafx/fonts/PixelOperatorMono.ttf").readAllBytes()).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue()); zip.closeEntry();
            }
        }
        library.importArchive(archive);
        try {
            var fonts = p.studio.ui.javafx.appearance.FontResources.load(library, message -> fail(message));
            var face = p.studio.ui.javafx.appearance.Typeface.valueOf("installed:pixel");
            var editor = p.studio.ui.javafx.appearance.EditorTypeface.valueOf("installed:pixel");
            assertEquals("Pixel Operator Mono", fonts.family(face));
            assertEquals("Pixel Operator Mono", fonts.family(editor));
            var chosen = p.studio.ui.javafx.appearance.PresentationSettings.defaults(java.util.Locale.ENGLISH)
                    .withTypeface(face).withEditorTypeface(editor);
            var encoded = p.studio.ui.javafx.preferences.UserSettingsStore.encode(chosen);
            var without = p.studio.ui.javafx.appearance.FontResources.load(new FileAppearanceLibrary(temp.resolve("empty")), message -> fail(message));
            var restored = p.studio.ui.javafx.preferences.UserSettingsStore.decode(encoded, java.util.Locale.ENGLISH, message -> fail(message));
            assertEquals("installed:pixel", restored.typeface().name());
            assertEquals("installed:pixel", restored.editorTypeface().name());
            assertEquals("Departure Mono", without.family(restored.typeface()));
            var again = p.studio.ui.javafx.appearance.FontResources.load(library, message -> fail(message));
            restored = p.studio.ui.javafx.preferences.UserSettingsStore.decode(encoded, java.util.Locale.ENGLISH, message -> fail(message));
            assertEquals("Pixel Operator Mono", again.family(restored.typeface()));
        } finally {
            p.studio.ui.javafx.appearance.FontResources.load(new FileAppearanceLibrary(temp.resolve("empty")), message -> fail(message));
        }
    }

    @Test void installedThemeRetainsIdentityAcrossAbsenceAndUsesItsBaseTone() throws Exception {
        var library = new FileAppearanceLibrary(temp.resolve("themes"));
        var archive = archive("light-theme.zip", Map.of("appearance.properties", metadata("theme", "bright") + "tone=light\n",
                "LICENSE.txt", "license", "theme.css", ".studio-root { -studio-text: #123456; }"));
        library.importArchive(archive);
        try {
            p.studio.ui.javafx.appearance.Theme.loadInstalled(library, message -> fail(message));
            var theme = p.studio.ui.javafx.appearance.Theme.valueOf("installed:bright");
            assertFalse(theme.dark());
            assertTrue(theme.stylesheet().startsWith("file:"));
            var settings = p.studio.ui.javafx.appearance.PresentationSettings.defaults(java.util.Locale.ENGLISH).withTheme(theme);
            var encoded = p.studio.ui.javafx.preferences.UserSettingsStore.encode(settings);
            p.studio.ui.javafx.appearance.Theme.loadInstalled(new FileAppearanceLibrary(temp.resolve("empty")), message -> fail(message));
            var restored = p.studio.ui.javafx.preferences.UserSettingsStore.decode(encoded, java.util.Locale.ENGLISH, message -> fail(message));
            assertEquals("installed:bright", restored.theme().name());
            assertEquals(restored.theme().baseStylesheet(), restored.theme().stylesheet());
            p.studio.ui.javafx.appearance.Theme.loadInstalled(library, message -> fail(message));
            restored = p.studio.ui.javafx.preferences.UserSettingsStore.decode(encoded, java.util.Locale.ENGLISH, message -> fail(message));
            assertFalse(restored.theme().dark());
        } finally {
            p.studio.ui.javafx.appearance.Theme.loadInstalled(new FileAppearanceLibrary(temp.resolve("empty")), message -> fail(message));
        }
    }

    @Test void iconSetSelectionRestoresAndMissingGlyphsUseBuiltins() throws Exception {
        var library = new FileAppearanceLibrary(temp.resolve("icons"));
        var archive = archive("icons.zip", Map.of("appearance.properties", metadata("icons", "retro"),
                "LICENSE.txt", "license", "open.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><path d=\"M1 1h2v2z\"/></svg>"));
        library.importArchive(archive);
        try {
            p.studio.ui.javafx.appearance.IconSet.loadInstalled(library, message -> fail(message));
            var set = p.studio.ui.javafx.appearance.IconSet.valueOf("installed:retro");
            assertEquals("M1 1h2v2z", p.studio.ui.javafx.components.PixelIcons.path("OPEN", set));
            assertEquals(p.studio.ui.javafx.components.PixelIcons.path("SAVE", p.studio.ui.javafx.appearance.IconSet.PIXELARTICONS),
                    p.studio.ui.javafx.components.PixelIcons.path("SAVE", set));
            var settings = p.studio.ui.javafx.appearance.PresentationSettings.defaults(java.util.Locale.ENGLISH).withIconSet(set);
            var encoded = p.studio.ui.javafx.preferences.UserSettingsStore.encode(settings);
            p.studio.ui.javafx.appearance.IconSet.loadInstalled(new FileAppearanceLibrary(temp.resolve("empty")), message -> fail(message));
            var restored = p.studio.ui.javafx.preferences.UserSettingsStore.decode(encoded, java.util.Locale.ENGLISH, message -> fail(message));
            assertEquals("installed:retro", restored.iconSet().name());
            assertEquals(p.studio.ui.javafx.components.PixelIcons.path("OPEN", p.studio.ui.javafx.appearance.IconSet.PIXELARTICONS),
                    p.studio.ui.javafx.components.PixelIcons.path("OPEN", restored.iconSet()));
            p.studio.ui.javafx.appearance.IconSet.loadInstalled(library, message -> fail(message));
            restored = p.studio.ui.javafx.preferences.UserSettingsStore.decode(encoded, java.util.Locale.ENGLISH, message -> fail(message));
            assertEquals("M1 1h2v2z", p.studio.ui.javafx.components.PixelIcons.path("OPEN", restored.iconSet()));
        } finally {
            p.studio.ui.javafx.appearance.IconSet.loadInstalled(new FileAppearanceLibrary(temp.resolve("empty")), message -> fail(message));
        }
    }

    @Test void iconPackagesRejectExternalEntitiesAndUnsupportedElements() throws Exception {
        var library = new FileAppearanceLibrary(temp.resolve("icons"));
        var archive = archive("bad-icons.zip", Map.of("appearance.properties", metadata("icons", "bad"),
                "LICENSE.txt", "license", "open.svg", "<!DOCTYPE svg [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><path d=\"&x;\"/></svg>"));
        assertThrows(IOException.class, () -> library.importArchive(archive));
        assertTrue(library.installed(AppearanceLibrary.Kind.ICONS).isEmpty());
    }

    private static String metadata(String kind, String id) {
        return "kind=" + kind + "\nid=" + id + "\nname=Test\nversion=1\n";
    }
    private Path archive(String name, Map<String, String> files) throws IOException {
        Path result = temp.resolve(name);
        try (var zip = new ZipOutputStream(Files.newOutputStream(result))) {
            for (var item : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(item.getKey()));
                zip.write(item.getKey().equals("font.ttf")
                        ? getClass().getResourceAsStream("/p/studio/ui/javafx/fonts/PixelOperatorMono.ttf").readAllBytes()
                        : item.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return result;
    }
}
