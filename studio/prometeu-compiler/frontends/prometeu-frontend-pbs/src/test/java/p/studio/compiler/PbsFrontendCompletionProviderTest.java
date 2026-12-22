package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.semantics.PbsEditorialCompletionCandidate;
import p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind;
import p.studio.compiler.services.*;

class PbsFrontendCompletionProviderTest {
    private FrontendCompletionResult complete(String marked) {
        int offset = marked.indexOf('|');
        String text = marked.replace("|", "");
        var doc =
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
        return new PbsFrontendCompletionProvider()
                .complete(
                        new FrontendCompletionRequest(
                                new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                offset,
                                offset,
                                FrontendCompletionTrigger.EXPLICIT,
                                true),
                        () -> false);
    }

    @Test
    void localAndReplacementInMiddle() {
        var result = complete("fn f(value: int) { val|ue; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("value"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(item.enter().endUtf16() + 2, item.tab().endUtf16());
        assertEquals("value", item.tab().text());
    }

    @Test
    void literalHasNoCandidates() {
        assertTrue(complete("fn f() { let x = \"abc|\"; }").items().isEmpty());
    }

    @Test
    void importedAliasVisibleButOtherModuleTypesHidden() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {} declare builtin type Hidden() {}",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color; pub struct Hidden;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color as Tint } from @core:color; fn f() { Ti; }";
        int caret = text.indexOf("Ti;") + 2;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("Tint")));
        assertFalse(result.items().stream().anyMatch(item -> item.label().equals("Hidden")));
    }

    @Test
    void localNamedAssetsRemainsVisible() {
        var result = complete("fn f(assets: int) { ass|; }");
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("assets")));
    }

    @Test
    void cancellationIsExplicit() {
        var text = "fn f() {}";
        var doc =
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
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                        0,
                                        0,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> true);
        assertEquals(FrontendCompletionStatus.CANCELLED, result.status());
    }

    @Test
    void functionWithArgumentsPositionsCaretInsideParentheses() {
        var result = complete("fn compute(x: int) {} fn caller() { com|; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("compute()", item.tab().text());
        assertEquals(item.tab().startUtf16() + "compute(".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void existingParenthesesAreNotDuplicated() {
        var result = complete("fn compute(x: int) {} fn caller() { com|(); }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("compute", item.tab().text());
    }

    @Test
    void suggestsExportsInsideImport() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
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
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Col } from @core:color; fn f() {}";
        int caret = text.indexOf("Col") + 3;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("Color")));
    }

    @Test
    void existingParenthesesAfterSpacePositionCaretInside() {
        var result = complete("fn compute(x: int) {} fn caller() { com|pute (); }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("compute", item.tab().text());
        assertEquals(item.tab().startUtf16() + "compute (".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void zeroArgumentFunctionPlacesCaretAfterCall() {
        var result = complete("fn compute() {} fn caller() { com|; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(item.tab().startUtf16() + "compute()".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void supplementaryCharacterDoesNotShiftReplacement() {
        var result = complete("// 😀 café\nfn f(value: int) { val|ue; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("value"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("// 😀 café\nfn f(value: int) { ".length(), item.tab().startUtf16());
    }

    @Test
    void memberCompletionRespectsFieldVisibility() {
        var result =
                complete(
                        "declare struct Point(secret: int, pub x: int) { fn move(n: int) {} } fn f(p: Point) { p.|; }");
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("x")));
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("move")));
        assertFalse(result.items().stream().anyMatch(item -> item.label().equals("secret")));
    }

    @Test
    void suggestsReexportedTypeInsideImport() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/math/main.pbs"),
                        "declare struct Point(pub x: int) {}",
                        "SDK",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/math/mod.barrel"),
                        "pub struct Point;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var facade =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/use.pbs"),
                        "import { Point } from @sdk:math;",
                        "SDK",
                        "use.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.SOURCE);
        var facadeBarrel =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/mod.barrel"),
                        "pub struct Point;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Poi } from @sdk:facade; fn f() {}";
        int caret = text.indexOf("Poi") + 3;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc,
                                                List.of(doc, source, barrel, facade, facadeBarrel),
                                                "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("Point")));
    }

    @Test
    void hidesUnimportedTypeButAllowsMembersOfImportedFunctionResult() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/main.pbs"),
                        "declare struct Hidden(pub x: int) {} fn make() -> Hidden { return new Hidden(1); }",
                        "SDK",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/mod.barrel"),
                        "pub fn make() -> Hidden;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.MODULE_SURFACE);
        for (String receiver : List.of("new Hidden()", "make()")) {
            var text = "import { make } from @sdk:factory; fn f() { " + receiver + ".; }";
            int caret = text.indexOf(".;") + 1;
            var doc =
                    new FrontendSourceDocument(
                            Path.of("main.pbs"),
                            text,
                            "PROJECT",
                            "main.pbs",
                            "pbs",
                            false,
                            c,
                            List.of(),
                            "",
                            "demo",
                            List.of(),
                            FrontendSourceRole.SOURCE);
            var result =
                    new PbsFrontendCompletionProvider()
                            .complete(
                                    new FrontendCompletionRequest(
                                            new FrontendHighlightSnapshot(
                                                    doc, List.of(doc, source, barrel), "v1"),
                                            caret,
                                            caret,
                                            FrontendCompletionTrigger.EXPLICIT,
                                            true),
                                    () -> false);
            assertEquals(
                    receiver.equals("make()"),
                    result.items().stream().anyMatch(item -> item.label().equals("x")),
                    receiver);
        }
    }

    private FrontendCompletionResult colorImport(String marked) {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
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
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        int caret = marked.indexOf('|');
        var text = marked.replace("|", "");
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        return new PbsFrontendCompletionProvider()
                .complete(
                        new FrontendCompletionRequest(
                                new FrontendHighlightSnapshot(
                                        doc, List.of(doc, source, barrel), "v1"),
                                caret,
                                caret,
                                FrontendCompletionTrigger.EXPLICIT,
                                true),
                        () -> false);
    }

    @Test
    void completesEmptyImportItem() {
        assertTrue(
                colorImport("import { | } from @core:color;").items().stream()
                        .anyMatch(i -> i.label().equals("Color")));
    }

    @Test
    void completesModuleReferencePrefix() {
        var result = colorImport("import { Color } from @co|;");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("@core:color"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("@core:color", item.tab().text());
    }

    @Test
    void suggestsSourceNameAtEmptyAliasWithoutSymbolsFromOtherScopes() {
        var result = colorImport("import { Color as | } from @core:color;");
        assertEquals(
                List.of("Color"),
                result.items().stream().map(FrontendCompletionItem::label).toList());
    }

    @Test
    void allowsPrefixOfAlias() {
        var result = colorImport("import { Color as Co| } from @core:color;");
        assertTrue(result.items().stream().anyMatch(i -> i.label().equals("Color")));
    }

    @Test
    void builtinPrivateMethodsAreNotCompleted() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { [SdkPrivate] fn rgb() -> Color; fn visible() -> Color; }",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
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
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color } from @core:color; fn f(c: Color) { c.; }";
        int caret = text.indexOf("c.;") + 2;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, source, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(i -> i.label().equals("visible")));
        assertFalse(result.items().stream().anyMatch(i -> i.label().equals("rgb")));
    }

    @Test
    void unknownArityPlacesCaretInsideCall() {
        var candidate =
                new PbsEditorialCompletionCandidate(
                        "compute", PbsEditorialSymbolKind.FUNCTION, "function", "");
        var item = PbsFrontendCompletionProvider.item(candidate, "com", 0, 3, 3);
        assertEquals("compute()", item.tab().text());
        assertEquals(8, item.tab().caretAfterUtf16());
    }

    @Test
    void localFunctionWinsOverHiddenTypeWithSameName() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/main.pbs"),
                        "declare struct Helper(pub x: int) {} fn make() -> Helper { return new Helper(1); }",
                        "SDK",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/mod.barrel"),
                        "pub fn make() -> Helper;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { make } from @sdk:factory; fn Helper(x: int) {} fn f() { Hel; }";
        int caret = text.lastIndexOf("Hel;") + 3;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, source, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("Helper"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("Helper()", item.tab().text());
        assertEquals(item.tab().startUtf16() + "Helper(".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void completesModuleReferenceWithoutSemicolon() {
        assertTrue(
                colorImport("import { Color } from @co|").items().stream()
                        .anyMatch(i -> i.label().equals("@core:color")));
    }

    @Test
    void incompleteLiveDocumentKeepsConfirmedSiblingSuggestions() {
        var c = new FrontendEditorialContext(null, null, null);
        var text = "fn f() { Poi";
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var sibling =
                new FrontendSourceDocument(
                        Path.of("helper.pbs"),
                        "declare struct Point();",
                        "PROJECT",
                        "helper.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        "mod struct Point;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, sibling, barrel), "v1"),
                                        text.length(),
                                        text.length(),
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertEquals(FrontendCompletionStatus.PARTIAL, result.status());
        assertTrue(result.items().stream().anyMatch(i -> i.label().equals("Point")));
    }

    @Test
    void malformedSiblingDoesNotCreateConfirmedSuggestions() {
        var c = new FrontendEditorialContext(null, null, null);
        var text = "fn f() { hel; }";
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var sibling =
                new FrontendSourceDocument(
                        Path.of("helper.pbs"),
                        "fn helper(",
                        "PROJECT",
                        "helper.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        "pub fn helper() -> void;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        int caret = text.indexOf("hel;") + 3;
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, sibling, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertEquals(FrontendCompletionStatus.PARTIAL, result.status());
        assertFalse(result.items().stream().anyMatch(i -> i.label().equals("helper")));
    }
}
