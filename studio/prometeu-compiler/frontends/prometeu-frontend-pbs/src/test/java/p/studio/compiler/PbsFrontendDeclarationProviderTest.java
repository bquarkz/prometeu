package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsFrontendDeclarationProviderTest {
    private FrontendDeclarationResult resolve(String text, int offset) {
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
        return new PbsFrontendDeclarationProvider()
                .resolve(
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                offset,
                                true),
                        () -> false);
    }

    @Test
    void localParameterAndPrimitive() {
        var text = "fn f(value: int) -> int { return value; }";
        var use = resolve(text, text.lastIndexOf("value"));
        assertEquals(FrontendDeclarationStatus.FOUND, use.status());
        assertEquals(text.indexOf("value"), use.targets().getFirst().startUtf16());
        assertEquals(
                FrontendDeclarationStatus.PRIMITIVE, resolve(text, text.indexOf("int")).status());
    }

    @Test
    void unknownIsNotAnInventedTarget() {
        var text = "fn f() { missing(); }";
        assertEquals(
                FrontendDeclarationStatus.NO_RESULT,
                resolve(text, text.indexOf("missing")).status());
    }

    @Test
    void importedTypeAliasOffersImportAndDeclaration() {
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
        var text = "import { Color as Tint } from @core:color; fn f(x: Tint) {}";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.lastIndexOf("Tint"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(2, r.targets().size());
    }

    @Test
    void sameSpellingAliasPointsToSecondImportName() {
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
        var text =
                "// 😀\nimport { Missing as Other, Color as Color } from @core:color; fn f(x: Color) {}";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.lastIndexOf("Color"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(2, r.targets().size());
        assertEquals(
                text.indexOf("Color", text.indexOf("Color as ") + "Color as ".length()),
                r.targets().getFirst().startUtf16());
    }

    @Test
    void builtinMethodResolvesToSdkSource() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { fn rgb() -> Color; }",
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
        var text = "import { Color } from @core:color; fn f() -> Color { return Color.rgb(); }";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.lastIndexOf("rgb"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(src.path(), r.targets().getFirst().sourceKey());
    }

    @Test
    void declarationPositionIsReported() {
        var text = "fn f(value: int) -> int { return value; }";
        assertEquals(
                FrontendDeclarationStatus.ALREADY_DECLARATION,
                resolve(text, text.indexOf("value")).status());
    }

    @Test
    void builtinTypeWithoutImportIsNotNavigable() {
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
        var text = "fn f(x: Color) {}";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.indexOf("Color"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.NO_RESULT, r.status());
    }

    @Test
    void declarationPositionOfMethod() {
        var text = "declare struct A() { fn work() -> void {} }";
        assertEquals(
                FrontendDeclarationStatus.ALREADY_DECLARATION,
                resolve(text, text.indexOf("work")).status());
    }

    @Test
    void importedFunctionNavigatesToDefinition() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("math/main.pbs"),
                        "fn target() -> int { return 1; }",
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "Editor",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("math/mod.barrel"),
                        "pub fn target() -> int;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "Editor",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { target } from @Editor:math; fn f() -> int { return target(); }";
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
                        "Editor",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.lastIndexOf("target"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(src.path(), r.targets().getFirst().sourceKey());
    }

    @Test
    void selectingImportAliasOffersBothDestinations() {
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
        var text = "import { Color as Tint } from @core:color; fn f(x: Tint) {}";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.indexOf("Tint"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(2, r.targets().size());
    }

    @Test
    void localShadowsImportedAlias() {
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
        var text =
                "import { Color as Tint } from @core:color; fn f(Tint: int) -> int { return Tint; }";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.lastIndexOf("Tint"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(1, r.targets().size());
        assertEquals(text.indexOf("Tint: int"), r.targets().getFirst().startUtf16());
    }

    @Test
    void selectsMatchingOverloadUsingCompilerRules() {
        var text =
                "fn pick(value: int) -> int { return value; } fn pick(value: str) -> str { return value; } fn f() -> str { return pick(\"x\"); }";
        var r = resolve(text, text.lastIndexOf("pick"));
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(
                text.indexOf("pick", text.indexOf("pick") + 1),
                r.targets().getFirst().startUtf16());
    }

    @Test
    void unknownArgumentDoesNotInventOverload() {
        var text =
                "fn pick(value: int) -> int { return value; } fn pick(value: str) -> str { return value; } fn f() { pick(missing); }";
        var r = resolve(text, text.lastIndexOf("pick"));
        assertEquals(FrontendDeclarationStatus.NO_RESULT, r.status());
    }

    @Test
    void recursiveCallNavigatesToItsDeclaration() {
        var text = "fn repeat(value: int) -> int { return repeat(value); }";
        var r = resolve(text, text.lastIndexOf("repeat"));
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(text.indexOf("repeat"), r.targets().getFirst().startUtf16());
    }

    @Test
    void unavailableContextIsReportedForUnresolvedName() {
        var text = "fn f() { missing(); }";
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
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                        text.indexOf("missing"),
                                        false),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.PARTIAL, r.status());
    }

    @Test
    void expectedReturnTypeSelectsOverload() {
        var text =
                "fn pick(value: int) -> int { return value; } fn pick(value: int) -> str { return \"x\"; } fn f() -> str { return pick(1); }";
        var r = resolve(text, text.lastIndexOf("pick"));
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(
                text.indexOf("pick", text.indexOf("pick") + 1),
                r.targets().getFirst().startUtf16());
    }

    @Test
    void declarationNameMayMatchParameterName() {
        var text = "fn f(f: int) -> int { return f; } fn caller() -> int { return f(1); }";
        var r = resolve(text, text.lastIndexOf("f(1)"));
        assertEquals(FrontendDeclarationStatus.FOUND, r.status());
        assertEquals(text.indexOf("f("), r.targets().getFirst().startUtf16());
    }

    @Test
    void primitiveInsideBuiltinBodyIsNotItsDeclaration() {
        var text = "declare builtin type int() { fn f(x: int) -> int; }";
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "core",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                        text.lastIndexOf("int"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.PRIMITIVE, r.status());
    }

    @Test
    void brokenImportedModuleMakesUnresolvedResultPartial() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("math/main.pbs"),
                        "fn target( {",
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "Editor",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("math/mod.barrel"),
                        "pub fn target() -> int;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "Editor",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { target } from @Editor:math; fn f() -> int { return target(); }";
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
                        "Editor",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var r =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        text.lastIndexOf("target"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.PARTIAL, r.status());
    }

    @Test
    void primitiveNameShadowedByParameterResolvesToParameter() {
        var text = "fn f(int: int) -> int { return int; }";
        assertEquals(
                FrontendDeclarationStatus.ALREADY_DECLARATION,
                resolve(text, text.indexOf("int")).status());
        var use = resolve(text, text.lastIndexOf("int"));
        assertEquals(FrontendDeclarationStatus.FOUND, use.status());
        assertEquals(text.indexOf("int"), use.targets().getFirst().startUtf16());
    }
}
