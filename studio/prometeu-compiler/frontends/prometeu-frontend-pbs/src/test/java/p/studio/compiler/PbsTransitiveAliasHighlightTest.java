package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsTransitiveAliasHighlightTest {
    @Test
    void importedOverloadsPreserveBothCandidatesThroughAlias() {
        var text =
                "import { make as makeIt } from @core:factory; fn run() -> int { return makeIt(1.0).second; }";
        var sources =
                List.of(
                        source(
                                "factory",
                                "declare struct A(pub first: int) {} declare struct B(pub second: int) {} fn make(x: int) -> A { return new A(1); } fn make(x: float) -> B { return new B(2); }",
                                FrontendSourceRole.SOURCE),
                        source(
                                "factory",
                                "pub struct A; pub struct B; pub fn make(x: int) -> A; pub fn make(x: float) -> B;",
                                FrontendSourceRole.MODULE_SURFACE));
        var spans = analyze(text, sources);
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("second")
                                        && s.kind().equals("pbs-field")),
                () -> spans.toString());
    }

    @Test
    void localOverloadsKeepTheirReturnTypeWhenImportsArePresent() {
        var text =
                "import { RED } from @core:color; declare struct A(pub first: int) {} declare struct B(pub second: int) {} fn pick(x: int) -> A { return new A(1); } fn pick(x: float) -> B { return new B(2); } fn run() -> int { return pick(1.0).second; }";
        var sources =
                List.of(
                        source(
                                "color",
                                "declare builtin type Color() {} declare const RED: Color;",
                                FrontendSourceRole.SOURCE),
                        source(
                                "color",
                                "pub struct Color; pub const RED;",
                                FrontendSourceRole.MODULE_SURFACE));
        var spans = analyze(text, sources);
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("second")
                                        && s.kind().equals("pbs-field")));
    }

    private static FrontendSourceDocument source(
            String module, String text, FrontendSourceRole role) {
        var name = role == FrontendSourceRole.SOURCE ? "main.pbs" : "mod.barrel";
        return new FrontendSourceDocument(
                Path.of(module, name),
                text,
                "CORE",
                name,
                "pbs",
                true,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                "core",
                List.of(module),
                role);
    }

    private static List<FrontendSourceDocument> modules(
            String exportedColor, String wrapperImport) {
        return List.of(
                source(
                        "color",
                        "declare builtin type Color() { fn rgb() -> Color; }",
                        FrontendSourceRole.SOURCE),
                source("color", exportedColor, FrontendSourceRole.MODULE_SURFACE),
                source(
                        "wrapper",
                        wrapperImport
                                + " declare struct Wrapper(pub color: Tint) {} declare const ITEM: Wrapper;",
                        FrontendSourceRole.SOURCE),
                source(
                        "wrapper",
                        "pub struct Wrapper; pub const ITEM;",
                        FrontendSourceRole.MODULE_SURFACE));
    }

    private static List<FrontendHighlightSpan> analyze(
            String text, List<FrontendSourceDocument> sources) {
        var target =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "project",
                        "main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null));
        var all = new ArrayList<>(sources);
        all.add(target);
        return new PbsFrontendHighlightProvider()
                .analyze(new FrontendHighlightSnapshot(target, all, "v1"), () -> false)
                .spans();
    }

    @Test
    void doesNotExposeTypeThroughIndirectBuiltinDependency() {
        var text = "import { ITEM } from @core:wrapper; fn f() -> Color { return Color.rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void aliasDoesNotExposeOriginalName() {
        var text =
                "import { Color as Tint } from @core:color; fn f() -> Tint { return Color.rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void importedValueAliasDoesNotBecomeAType() {
        var text =
                "import { RED as Color } from @core:color; fn f() -> void { let x: Color = new Color(); }";
        var spans =
                analyze(
                        text,
                        List.of(
                                source(
                                        "color",
                                        "declare builtin type Color() {} declare const RED: Color;",
                                        FrontendSourceRole.SOURCE),
                                source(
                                        "color",
                                        "pub struct Color; pub const RED;",
                                        FrontendSourceRole.MODULE_SURFACE)));
        int annotation = text.indexOf(": Color") + 2;
        int allocation = text.indexOf("new Color") + 4;
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == annotation
                                        && s.kind().equals("pbs-builtin-type")));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == allocation
                                        && s.kind().equals("pbs-builtin-type")));
    }

    @Test
    void unimportedConstructorDoesNotExposeMembers() {
        var text = "import { ITEM } from @core:wrapper; fn f() -> void { new Color().rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void localDerivedFromUnimportedConstructorDoesNotExposeMembers() {
        var text =
                "import { ITEM } from @core:wrapper; fn f() -> void { let value = new Color(); value.rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void inferredValueKeepsMembersOfItsTransitiveType() {
        var text = "import { RED } from @core:color; fn f() -> void { RED.rgb(); }";
        var spans =
                analyze(
                        text,
                        List.of(
                                source(
                                        "color",
                                        "declare builtin type Color() { fn rgb() -> Color; } declare const RED: Color;",
                                        FrontendSourceRole.SOURCE),
                                source(
                                        "color",
                                        "pub struct Color; pub const RED;",
                                        FrontendSourceRole.MODULE_SURFACE)));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void inferredValueKeepsMembersThroughTransitiveAlias() {
        var text = "import { ITEM } from @core:wrapper; fn f() -> void { ITEM.color.rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void doesNotInferPrivateTypeThroughAlias() {
        var text = "import { ITEM } from @core:wrapper; fn f() -> Color { return Color.rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("mod struct Color;", "import { Color as Tint } from @core:color;"));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void doesNotChooseBetweenTwoBuiltinDependenciesWithSameName() {
        var text =
                "import { ITEM, OTHER } from @core:wrapper; fn f() -> Color { return Color.rgb(); }";
        var sources =
                new ArrayList<>(
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        sources.add(
                source(
                        "other",
                        "declare builtin type Color() { fn rgb() -> Color; }",
                        FrontendSourceRole.SOURCE));
        sources.add(source("other", "pub struct Color;", FrontendSourceRole.MODULE_SURFACE));
        sources.remove(2);
        sources.remove(2);
        sources.add(
                source(
                        "wrapper",
                        "import { Color as Tint } from @core:color; import { Color as Shade } from @core:other; declare struct Wrapper(pub color: Tint) {} declare struct Other(pub color: Shade) {} declare const ITEM: Wrapper; declare const OTHER: Other;",
                        FrontendSourceRole.SOURCE));
        sources.add(
                source(
                        "wrapper",
                        "pub struct Wrapper; pub struct Other; pub const ITEM; pub const OTHER;",
                        FrontendSourceRole.MODULE_SURFACE));
        var spans = analyze(text, sources);
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void followsAliasThroughReexportToItsDefiningModule() {
        var text =
                "import { ITEM } from @core:wrapper; import { Color } from @core:color; fn f() -> Color { return Color.rgb(); }";
        var sources =
                new ArrayList<>(
                        modules(
                                "pub struct Color;",
                                "import { Color as Tint } from @core:facade;"));
        sources.add(
                source("facade", "import { Color } from @core:color;", FrontendSourceRole.SOURCE));
        sources.add(source("facade", "pub struct Color;", FrontendSourceRole.MODULE_SURFACE));
        var spans = analyze(text, sources);
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void localShadowDoesNotAcquireBuiltinMethodHighlight() {
        var text = "import { ITEM } from @core:wrapper; fn f(Color: int) { Color.rgb(); }";
        var spans =
                analyze(
                        text,
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void cyclicReexportsWithoutDeclarationDoNotProduceMethodHighlight() {
        var text = "import { ITEM } from @core:wrapper; fn f() -> Color { return Color.rgb(); }";
        var sources =
                List.of(
                        source(
                                "facade",
                                "import { Color } from @core:loop;",
                                FrontendSourceRole.SOURCE),
                        source("facade", "pub struct Color;", FrontendSourceRole.MODULE_SURFACE),
                        source(
                                "loop",
                                "import { Color } from @core:facade;",
                                FrontendSourceRole.SOURCE),
                        source("loop", "pub struct Color;", FrontendSourceRole.MODULE_SURFACE),
                        source(
                                "wrapper",
                                "import { Color as Tint } from @core:facade; declare struct Wrapper(pub color: Tint) {} declare const ITEM: Wrapper;",
                                FrontendSourceRole.SOURCE),
                        source(
                                "wrapper",
                                "pub struct Wrapper; pub const ITEM;",
                                FrontendSourceRole.MODULE_SURFACE));
        var spans = analyze(text, sources);
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void followsAliasesThroughMultipleDefiningModules() {
        var text =
                "import { ROOT } from @core:entry; import { Color } from @core:color; fn f() -> Color { return Color.rgb(); }";
        var sources =
                new ArrayList<>(
                        modules("pub struct Color;", "import { Color as Tint } from @core:color;"));
        sources.add(
                source(
                        "entry",
                        "import { Wrapper as Box } from @core:wrapper; declare const ROOT: Box;",
                        FrontendSourceRole.SOURCE));
        sources.add(source("entry", "pub const ROOT;", FrontendSourceRole.MODULE_SURFACE));
        var spans = analyze(text, sources);
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void cancelsAnalysisWhileTraversingDependencies() {
        var text = "import { ITEM } from @core:wrapper; fn f() -> Color { return Color.rgb(); }";
        var target =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "project",
                        "main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null));
        var checks = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        new PbsFrontendHighlightProvider()
                                .analyze(
                                        new FrontendHighlightSnapshot(
                                                target,
                                                modules(
                                                        "pub struct Color;",
                                                        "import { Color as Tint } from @core:color;"),
                                                "v1"),
                                        () -> checks.incrementAndGet() > 25));
        assertTrue(checks.get() > 25);
    }
}
