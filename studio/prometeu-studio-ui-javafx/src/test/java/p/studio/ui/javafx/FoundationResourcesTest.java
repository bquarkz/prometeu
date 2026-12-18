package p.studio.ui.javafx;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.junit.jupiter.api.Test;
import p.studio.ui.javafx.appearance.*;

class FoundationResourcesTest {
    @Test
    void fontsAndFullNoticesAreAvailableWithoutNetwork() throws Exception {
        for (Typeface face : List.of(Typeface.DEPARTURE, Typeface.ROBOTO, Typeface.COZETTE))
            try (var input = getClass().getResourceAsStream(face.resource())) {
                assertNotNull(input, face.resource());
                byte[] signature = input.readNBytes(4);
                if (face.resource().endsWith(".ttf"))
                    assertArrayEquals(new byte[] {0, 1, 0, 0}, signature);
                else assertEquals("OTTO", new String(signature, StandardCharsets.US_ASCII));
            }
        for (String license : List.of("departure-mono-LICENSE.txt", "roboto-mono-LICENSE.txt"))
            try (var input =
                    getClass().getResourceAsStream("/p/studio/ui/javafx/fonts/" + license)) {
                assertNotNull(input);
                String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(text.contains("Copyright"));
                assertTrue(text.contains("SIL OPEN FONT LICENSE Version 1.1"));
            }
        for (String license :
                List.of(
                        "Cozette-LICENSE.txt",
                        "PixelOperator-LICENSE.txt",
                        "PIXELARTICONS-LICENSE.txt")) {
            try (var input =
                    getClass().getResourceAsStream("/p/studio/ui/javafx/fonts/" + license)) {
                assertNotNull(input, license);
                assertTrue(input.readAllBytes().length > 500, license);
            }
        }
    }

    @Test
    void bothThemeTokenSetsMatchAndMeetRequiredContrastPairs() throws Exception {
        Map<String, String> dark = tokens(Theme.DARK), light = tokens(Theme.LIGHT);
        assertEquals(dark.keySet(), light.keySet());
        for (Map<String, String> theme : List.of(dark, light)) {
            for (String background : List.of("background", "workspace", "surface", "field")) {
                assertTrue(
                        contrast(theme.get("text"), theme.get(background)) >= 4.5,
                        background + " text contrast");
                assertTrue(
                        contrast(theme.get("focus"), theme.get(background)) >= 3,
                        background + " focus contrast");
                assertTrue(
                        contrast(theme.get("border"), theme.get(background)) >= 3,
                        background + " border contrast");
            }
            assertTrue(contrast(theme.get("on-accent"), theme.get("accent")) >= 4.5);
            assertTrue(contrast(theme.get("error"), theme.get("surface")) >= 4.5);
            assertTrue(contrast(theme.get("heading"), theme.get("surface")) >= 4.5);
            assertTrue(contrast(theme.get("progress"), theme.get("field")) >= 3);
        }
    }

    private Map<String, String> tokens(Theme theme) throws Exception {
        try (var stream = getClass().getResourceAsStream(theme.stylesheet())) {
            assertNotNull(stream);
            String css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            Matcher matcher =
                    Pattern.compile("-studio-([a-z-]+):\\s*(#[0-9a-fA-F]{6})").matcher(css);
            Map<String, String> values = new HashMap<>();
            while (matcher.find()) values.put(matcher.group(1), matcher.group(2));
            return values;
        }
    }

    private double contrast(String first, String second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private double luminance(String hex) {
        int color = Integer.parseInt(hex.substring(1), 16);
        double result = 0;
        double[] weights = {.2126, .7152, .0722};
        for (int i = 0; i < 3; i++) {
            double channel = ((color >> (16 - 8 * i)) & 255) / 255.;
            result +=
                    weights[i]
                            * (channel <= .04045
                                    ? channel / 12.92
                                    : Math.pow((channel + .055) / 1.055, 2.4));
        }
        return result;
    }
}
