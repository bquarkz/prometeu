package p.studio.ui.javafx.appearance;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import javafx.scene.text.Font;
import p.studio.api.appearance.AppearanceLibrary;

/**
 * Load once before composing controls; the standard JavaFX text renderer retains glyph fallback.
 */
public final class FontResources {
    private final Map<String, String> families;

    private FontResources(Map<String, String> families) {
        this.families = Map.copyOf(families);
    }

    public static FontResources load(Consumer<String> diagnostics) {
        return load(AppearanceLibrary.empty(), diagnostics);
    }

    public static FontResources load(AppearanceLibrary library, Consumer<String> diagnostics) {
        var found = new ArrayList<Typeface>();
        var result = new HashMap<String, String>();
        try {
            for (var resource : library.installed(AppearanceLibrary.Kind.FONT)) {
                var font = Font.loadFont(new ByteArrayInputStream(resource.fontBytes()), 16.5);
                if (font == null) {
                    diagnostics.accept("Cannot load installed font " + resource.id());
                    continue;
                }
                found.add(Typeface.installed(resource.id(), font.getFamily(), resource.fontUri()));
                result.put(resource.fontUri(), font.getFamily());
            }
        } catch (IOException ex) {
            diagnostics.accept("Cannot read installed fonts");
        }
        Typeface.setInstalled(found);
        EditorTypeface.setInstalled(found);
        for (var typeface : Typeface.values()) {
            result.computeIfAbsent(
                    typeface.resource(), path -> loadFamily(path, typeface.family(), diagnostics));
        }
        for (var typeface : EditorTypeface.values()) {
            result.computeIfAbsent(
                    typeface.resource(), path -> loadFamily(path, typeface.family(), diagnostics));
        }
        return new FontResources(result);
    }

    private static String loadFamily(String resource, String family, Consumer<String> diagnostics) {
        if (resource.startsWith("file:")) {
            var font = Font.loadFont(resource, 16.5);
            if (font != null) return font.getFamily();
            diagnostics.accept("Cannot load " + family + "; using Monospaced");
        } else {
            try (var stream = FontResources.class.getResourceAsStream(resource)) {
                var font = stream == null ? null : Font.loadFont(stream, 16.5);
                if (font != null) return font.getFamily();
                diagnostics.accept("Cannot load " + family + "; using Monospaced");
            } catch (IOException ex) {
                diagnostics.accept("Font load failed: " + family);
            }
        }
        return "Monospaced";
    }

    public String family(Typeface typeface) {
        return families.get(typeface.resource());
    }

    public String family(EditorTypeface typeface) {
        return families.get(typeface.resource());
    }
}
