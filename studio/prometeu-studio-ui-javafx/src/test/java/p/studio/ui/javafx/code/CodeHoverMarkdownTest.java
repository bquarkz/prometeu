package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.language.api.HoverCandidate;
import p.studio.language.api.HoverResult;

class CodeHoverMarkdownTest {
    @Test
    void avoidsRepeatingSignatureAndKeepsMarkdownDocumentation() {
        var signature = "fill_rect(x: int) -> void";
        var item =
                new HoverCandidate(
                        "fill_rect",
                        "METHOD",
                        signature,
                        "Gfx",
                        List.of(signature, signature),
                        "Draws a **rectangle**.",
                        "");
        var result =
                CodeHoverMarkdown.render(
                        new HoverResult(List.of(item), true, true),
                        "Alias",
                        "Module",
                        "No documentation",
                        "Unverified documentation");
        assertEquals(result.indexOf(signature), result.lastIndexOf(signature));
        assertTrue(result.contains("## `" + signature + "`"));
        assertTrue(result.contains("# Module: Gfx"));
        assertFalse(result.contains("METHOD"));
        assertTrue(result.contains("**rectangle**"));
        assertFalse(result.contains("No documentation"));
    }

    @Test
    void showsConfirmedOverloadsAndDistinguishesUnverifiedDocumentation() {
        var item =
                new HoverCandidate(
                        "f", "METHOD", "", "", List.of("f(x: int)", "f(x: float)"), "", "");
        var result =
                CodeHoverMarkdown.render(
                        new HoverResult(List.of(item), true, true),
                        "Alias",
                        "Module",
                        "No documentation",
                        "Unverified documentation");
        assertTrue(result.contains("f(x: int)"));
        assertTrue(result.contains("f(x: float)"));
        assertTrue(result.contains("No documentation"));
        var partial =
                CodeHoverMarkdown.render(
                        new HoverResult(List.of(item), false, true),
                        "Alias",
                        "Module",
                        "No documentation",
                        "Unverified documentation");
        assertTrue(partial.contains("f(x: int)"));
        assertTrue(partial.contains("f(x: float)"));
        assertFalse(partial.contains("No documentation"));
        assertTrue(partial.contains("Unverified documentation"));
    }
}
