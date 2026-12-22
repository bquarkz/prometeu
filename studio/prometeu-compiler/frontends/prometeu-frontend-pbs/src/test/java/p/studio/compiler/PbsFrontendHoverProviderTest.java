package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsFrontendHoverProviderTest {
    private static FrontendDeclarationSnapshot snapshot(String text, int offset, boolean complete) {
        var source =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        return new FrontendDeclarationSnapshot(
                new FrontendHighlightSnapshot(source, List.of(source), "test"), offset, complete);
    }

    @Test
    void resolvesLocalFromCapturedText() {
        var text = "fn f(value: int) { let x = value; }";
        var result =
                new PbsFrontendHoverProvider()
                        .hover(snapshot(text, text.lastIndexOf("value"), true), () -> false);
        assertTrue(result.available());
        assertEquals("value", result.candidates().getFirst().displayName());
    }

    @Test
    void resolvesImportedAliasFromCapturedCore() {
        var core =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "core/color/main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color;",
                        "CORE",
                        "core/color/mod.barrel",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color as Tint } from @core:color; fn f(x: Tint) {}";
        var live = snapshot(text, 0, true).sources().document();
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(live, List.of(live, core, barrel), "test"),
                        text.lastIndexOf("Tint"),
                        true);
        var result = new PbsFrontendHoverProvider().hover(request, () -> false);
        assertFalse(result.candidates().isEmpty());
        assertEquals("Tint", result.candidates().getFirst().displayName());
        assertEquals("Color", result.candidates().getFirst().originalName());
    }

    @Test
    void resolvesBarrelItemToDeclaration() {
        var core =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "core/color/main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color;",
                        "CORE",
                        "core/color/mod.barrel",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(barrel, List.of(core, barrel), "test"),
                        barrel.text().indexOf("Color"),
                        true);
        var result = new PbsFrontendHoverProvider().hover(request, () -> false);
        assertEquals("Color", result.candidates().getFirst().displayName());
    }

    @Test
    void showsAllConfirmedOverloadsWithoutDuplicates() {
        var text =
                "fn f() -> int { return 1; } fn f(x: int) -> int { return x; } fn test() { let x = f; }";
        var result =
                new PbsFrontendHoverProvider()
                        .hover(snapshot(text, text.lastIndexOf("f;"), true), () -> false);
        assertEquals(2, result.candidates().size(), result.toString());
        var labels =
                result.candidates().stream()
                        .flatMap(candidate -> candidate.signatures().stream())
                        .map(FrontendSignature::label)
                        .distinct()
                        .toList();
        assertEquals(2, labels.size(), result.toString());
    }

    @Test
    void unresolvedSdkNameIsNotMadeVisibleByItsPresence() {
        var core =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "core/color/main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var text = "fn f(x: Color) {}";
        var live = snapshot(text, 0, true).sources().document();
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(live, List.of(live, core), "test"),
                        text.indexOf("Color"),
                        true);
        assertTrue(
                new PbsFrontendHoverProvider().hover(request, () -> false).candidates().isEmpty());
    }

    @Test
    void partialContextPreservesConfirmedLocal() {
        var text = "fn f(value: int) { let x = value; }";
        var result =
                new PbsFrontendHoverProvider()
                        .hover(snapshot(text, text.lastIndexOf("value"), false), () -> false);
        assertFalse(result.complete());
        assertEquals("value", result.candidates().getFirst().displayName());
    }

    @Test
    void exposesDocumentationFromResolvedDeclaration() {
        var text = "[Doc(markdown = \"\"\"Runs the program.\"\"\")] fn run() -> void { return; }";
        var result =
                new PbsFrontendHoverProvider()
                        .hover(snapshot(text, text.indexOf("run()"), true), () -> false);
        assertEquals("Runs the program.", result.candidates().getFirst().documentation().text());
    }

    @Test
    void marksUncapturedExternalDocumentationIncomplete() {
        var text = "[Doc(code=\"manual.key\")] fn run() -> void { return; }";
        var result =
                new PbsFrontendHoverProvider()
                        .hover(snapshot(text, text.indexOf("run()"), true), () -> false);
        assertFalse(result.complete());
        assertEquals("run", result.candidates().getFirst().displayName());
    }

    @Test
    void builtinScalarIsRecognized() {
        var text = "fn f(value: int) {}";
        var result =
                new PbsFrontendHoverProvider()
                        .hover(snapshot(text, text.indexOf("int"), true), () -> false);
        assertEquals("int", result.candidates().getFirst().displayName());
    }

    @Test
    void rejectsHalfSurrogateAndReportsIncompleteContext() {
        var text = "// 😀\nfn f() {}";
        var provider = new PbsFrontendHoverProvider();
        assertFalse(
                provider.hover(snapshot(text, text.indexOf("😀") + 1, true), () -> false)
                        .available());
        assertFalse(
                provider.hover(snapshot(text, text.indexOf("//"), false), () -> false).complete());
        assertThrows(
                CancellationException.class,
                () -> provider.hover(snapshot(text, 0, true), () -> true));
    }
}
