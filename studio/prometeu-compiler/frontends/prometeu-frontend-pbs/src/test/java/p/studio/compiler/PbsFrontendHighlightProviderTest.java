package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsFrontendHighlightProviderTest {
    private FrontendHighlightSnapshot snapshot(String text) {
        var doc =
                new FrontendSourceDocument(
                        Path.of("test.pbs"),
                        text,
                        "project",
                        "test.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null));
        return new FrontendHighlightSnapshot(doc, List.of(), "context");
    }

    @Test
    void contextualRomKeywordIsHighlightedInSourceAndBarrel() {
        var text = "rom Record { value: int; }";
        var result = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false);
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == 0
                                        && s.endUtf16() == 3
                                        && s.kind().equals("pbs-keyword")));
        var context = new FrontendEditorialContext(null, null, null);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        "pub rom Record;",
                        "project",
                        "mod.barrel",
                        "pbs",
                        false,
                        context,
                        List.of(),
                        "",
                        "project",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        var barrelResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(barrel, List.of(), "x"), () -> false);
        assertTrue(
                barrelResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == 4
                                        && s.endUtf16() == 7
                                        && s.kind().equals("pbs-keyword")));
    }

    @Test
    void importedBuiltinMethodIsHighlighted() {
        var context = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { fn rgb() -> Color; }",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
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
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color } from @core:color; fn f() -> Color { return Color.rgb(); }";
        var result =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(text).document(), List.of(source, barrel), "core"),
                                () -> false);
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var aliasText =
                "import { Color as Tint } from @core:color; fn f() -> Tint { return Tint.rgb(); }";
        var aliasResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(aliasText).document(),
                                        List.of(source, barrel),
                                        "core"),
                                () -> false);
        assertTrue(
                aliasResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == aliasText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var unknownText = "import { Color } from @core:color; fn f() { Unknown.rgb(); }";
        var unknownResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(unknownText).document(),
                                        List.of(source, barrel),
                                        "core"),
                                () -> false);
        assertFalse(
                unknownResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == unknownText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var privateSource =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { [SdkPrivate] fn rgb() -> Color; }",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var privateResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(text).document(),
                                        List.of(privateSource, barrel),
                                        "core"),
                                () -> false);
        assertFalse(
                privateResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var coreText = "declare builtin type Color() { fn rgb() -> Color; fn other() -> Color; }";
        var coreSource =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        coreText,
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var coreResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        coreSource, List.of(coreSource, barrel), "core"),
                                () -> false);
        assertTrue(
                coreResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == coreText.indexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertTrue(
                coreResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == coreText.lastIndexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertTrue(
                coreResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == coreText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var implicitSource =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { fn rgb() -> Color; } declare const RED: Color;",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var implicitBarrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color; pub const RED;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var implicitText =
                "import { RED, Color } from @core:color; fn f() -> Color { return Color.rgb(); }";
        var implicitResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(implicitText).document(),
                                        List.of(implicitSource, implicitBarrel),
                                        "core"),
                                () -> false);
        assertTrue(
                implicitResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == implicitText.lastIndexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertTrue(
                implicitResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == implicitText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var otherSource =
                new FrontendSourceDocument(
                        Path.of("core/other/main.pbs"),
                        "declare builtin type Color() { fn rgb() -> Color; } declare const BLUE: Color;",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("other"),
                        FrontendSourceRole.SOURCE);
        var otherBarrel =
                new FrontendSourceDocument(
                        Path.of("core/other/mod.barrel"),
                        "pub struct Color; pub const BLUE;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("other"),
                        FrontendSourceRole.MODULE_SURFACE);
        var ambiguousText =
                "import { RED } from @core:color; import { BLUE } from @core:other; fn f() -> Color { return Color.rgb(); }";
        var ambiguousResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(ambiguousText).document(),
                                        List.of(
                                                implicitSource,
                                                implicitBarrel,
                                                otherSource,
                                                otherBarrel),
                                        "core"),
                                () -> false);
        assertFalse(
                ambiguousResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == ambiguousText.lastIndexOf("Color")
                                        && s.kind().equals("pbs-builtin-type")));
        assertFalse(
                ambiguousResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == ambiguousText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var transitiveSource =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { fn rgb() -> Color; } declare struct Wrapper(pub color: Color) {} declare const RED: Wrapper;",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var transitiveResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(implicitText).document(),
                                        List.of(transitiveSource, implicitBarrel),
                                        "core"),
                                () -> false);
        assertTrue(
                transitiveResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == implicitText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
        var facadeSource =
                new FrontendSourceDocument(
                        Path.of("core/facade/main.pbs"),
                        "import { RED } from @core:color;",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("facade"),
                        FrontendSourceRole.SOURCE);
        var facadeBarrel =
                new FrontendSourceDocument(
                        Path.of("core/facade/mod.barrel"),
                        "pub const RED;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "core",
                        List.of("facade"),
                        FrontendSourceRole.MODULE_SURFACE);
        var facadeText =
                "import { RED } from @core:facade; import { Color } from @core:color; fn f() -> Color { return Color.rgb(); }";
        var facadeResult =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(facadeText).document(),
                                        List.of(
                                                implicitSource,
                                                implicitBarrel,
                                                facadeSource,
                                                facadeBarrel),
                                        "core"),
                                () -> false);
        assertTrue(
                facadeResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == facadeText.indexOf("rgb")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void sdkDeclarationNamesAndSignaturesHaveTheirRoles() {
        var text =
                """
                declare service math { fn add(a: int) -> int { return a; } }
                declare host Gfx { fn draw() -> int; }
                declare contract Reader { fn read() -> int; }
                declare builtin type Color() { fn blend() -> int; }
                declare error Fault { Bad; }
                declare enum Mode(Idle);
                declare const Limit: int = 1;
                declare global Score: int = 0;
                """;
        var document =
                new FrontendSourceDocument(
                        Path.of("sdk/api.pbs"),
                        text,
                        "SDK",
                        "api.pbs",
                        "pbs",
                        true,
                        new FrontendEditorialContext(null, null, null));
        var result =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(document, List.of(), "sdk"),
                                () -> false);
        for (var role :
                List.of(
                        "math:service",
                        "add:method",
                        "Gfx:host",
                        "draw:method",
                        "Reader:contract",
                        "read:method",
                        "Color:builtin-type",
                        "blend:method",
                        "Fault:error",
                        "Mode:enum",
                        "Limit:const",
                        "Score:global")) {
            var parts = role.split(":");
            assertTrue(
                    result.spans().stream()
                            .anyMatch(s ->
                                    s.startUtf16() == text.indexOf(parts[0])
                                            && s.kind().equals("pbs-" + parts[1])),
                    role);
        }
    }

    @Test
    void missingServiceNameDoesNotClassifyKeywordAsService() {
        var text = "declare service valid {} declare service {}";
        var result = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false);
        assertFalse(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("{")
                                        && s.kind().equals("pbs-service")));
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("valid")
                                        && s.kind().equals("pbs-service")));
    }

    @Test
    void missingServiceNameRecoversFollowingFunction() {
        for (var malformed : List.of("declare service {}", "declare service")) {
            var text = "// 😀 café\ndeclare service valid {} " + malformed + " fn after() {}";
            var spans =
                    new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
            assertTrue(
                    spans.stream()
                            .anyMatch(s ->
                                    s.startUtf16() == text.indexOf("valid")
                                            && s.endUtf16() == text.indexOf("valid") + 5
                                            && s.kind().equals("pbs-service")),
                    text);
            assertTrue(
                    spans.stream()
                            .anyMatch(s ->
                                    s.startUtf16() == text.indexOf("after")
                                            && s.endUtf16() == text.indexOf("after") + 5
                                            && s.kind().equals("pbs-function")),
                    text);
            assertEquals(
                    1, spans.stream().filter(s -> s.kind().equals("pbs-service")).count(), text);
        }
    }

    @Test
    void anonymousServiceBodyDoesNotPromoteItsMethods() {
        var text = "declare service { fn hidden() {} } fn after() {}";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertFalse(spans.stream().anyMatch(s -> s.kind().equals("pbs-service")));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("hidden")
                                        && (s.kind().equals("pbs-function")
                                                || s.kind().equals("pbs-method"))));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("after")
                                        && s.kind().equals("pbs-function")));
    }

    @Test
    void resolvesAdmittedSiblingInSameModule() {
        var text = "fn f(p: Point, c: Tick, e: Mode) {}";
        var context = new FrontendEditorialContext(null, null, null);
        var document =
                new FrontendSourceDocument(
                        Path.of("app/main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        context,
                        List.of(),
                        "",
                        "app",
                        List.of("game"),
                        FrontendSourceRole.SOURCE);
        var sibling =
                new FrontendSourceDocument(
                        Path.of("app/point.pbs"),
                        "declare struct Point(); declare contract Tick {} declare enum Mode(Idle = 0);",
                        "PROJECT",
                        "point.pbs",
                        "pbs",
                        false,
                        context,
                        List.of(),
                        "",
                        "app",
                        List.of("game"),
                        FrontendSourceRole.SOURCE);
        var surface =
                new FrontendSourceDocument(
                        Path.of("app/mod.barrel"),
                        "mod struct Point; mod contract Tick; mod enum Mode;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        context,
                        List.of(),
                        "",
                        "app",
                        List.of("game"),
                        FrontendSourceRole.MODULE_SURFACE);
        var result =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        document, List.of(sibling, surface), "project"),
                                () -> false);
        assertTrue(
                result.spans().stream()
                        .anyMatch(span ->
                                span.startUtf16() == text.indexOf("Point")
                                        && span.kind().equals("pbs-struct")));
        assertTrue(
                result.spans().stream()
                        .anyMatch(span ->
                                span.startUtf16() == text.indexOf("Tick")
                                        && span.kind().equals("pbs-contract")));
        assertTrue(
                result.spans().stream()
                        .anyMatch(span ->
                                span.startUtf16() == text.indexOf("Mode")
                                        && span.kind().equals("pbs-enum")));
    }

    @Test
    void missingExpressionSemicolonKeepsConfirmedSiblingAndLocalHighlights() {
        var text =
                """
                fn attach() -> int { return position_x() + position_y() * SCALE; }
                fn color() -> int {
                    clamp(1, 1, 1)
                    let speed = clamp(4, 6, 10);
                    unknown();
                    return speed;
                }
                """;
        var document = moduleSource("ball.pbs", text, FrontendSourceRole.SOURCE);
        var sibling =
                moduleSource(
                        "main.pbs",
                        """
                        declare const SCALE: int = 4;
                        fn clamp(value: int, low: int, high: int) -> int { return value; }
                        fn clamp(value: int) -> int { return value; }
                        fn position_x() -> int { return 1; }
                        fn position_y() -> int { return 2; }
                        """,
                        FrontendSourceRole.SOURCE);
        var barrel =
                moduleSource(
                        "mod.barrel",
                        """
                        mod const SCALE;
                        mod fn clamp(value: int, low: int, high: int) -> int;
                        mod fn clamp(value: int) -> int;
                        mod fn position_x() -> int;
                        mod fn position_y() -> int;
                        """,
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendHighlightSnapshot(
                        document, List.of(document, sibling, barrel), "project");
        var provider = new PbsFrontendHighlightProvider();
        var spans = provider.analyze(snapshot, () -> false).spans();
        for (var name : List.of("position_x", "position_y", "SCALE", "clamp", "speed")) {
            var kind =
                    switch (name) {
                        case "SCALE" -> "pbs-const";
                        case "speed" -> "pbs-local";
                        default -> "pbs-function";
                    };
            assertEquals(
                    name.equals("clamp") || name.equals("speed") ? 2L : 1L,
                    spans.stream()
                            .filter(span ->
                                    span.kind().equals(kind)
                                            && text.substring(span.startUtf16(), span.endUtf16())
                                                    .equals(name))
                            .count(),
                    name);
        }
        assertFalse(spans.stream().anyMatch(span -> span.startUtf16() == text.indexOf("unknown")));

        var diagnostics = DiagnosticSink.empty();
        var tokens = PbsLexer.lex(text, FileId.none(), diagnostics);
        var ast = PbsParser.parse(tokens, FileId.none(), diagnostics);
        assertEquals(1, diagnostics.errorCount());
        var diagnostic = diagnostics.asCollection().iterator().next();
        assertEquals("E_PARSE_EXPECTED_TOKEN", diagnostic.getCode());
        assertEquals("E_PARSE_EXPECTED_TOKEN", diagnostic.getTemplateId());
        assertEquals("Expected ';' after expression", diagnostic.getMessage());
        assertEquals(text.indexOf("let speed"), diagnostic.getSpan().getStart());
        PbsHighlightImports.resolve(
                snapshot,
                ast,
                () -> {},
                context -> {
                    assertTrue(context.incomplete());
                    assertTrue(context.selected().isEmpty());
                });

        var duplicate =
                moduleSource(
                        "duplicate.pbs",
                        "fn clamp(value: int, low: int, high: int) -> int { return value; }",
                        FrontendSourceRole.SOURCE);
        var duplicateBarrelEntry =
                moduleSource(
                        "mod.barrel",
                        barrel.text() + "mod fn clamp(value: int, low: int, high: int) -> int;",
                        FrontendSourceRole.MODULE_SURFACE);
        for (var sources :
                List.of(
                        List.of(document, sibling, duplicate, barrel),
                        List.of(document, sibling, duplicateBarrelEntry))) {
            var ambiguousSpans =
                    provider.analyze(
                                    new FrontendHighlightSnapshot(document, sources, "project"),
                                    () -> false)
                            .spans();
            assertFalse(
                    ambiguousSpans.stream()
                            .anyMatch(span ->
                                    text.substring(span.startUtf16(), span.endUtf16())
                                            .equals("clamp")));
            assertTrue(
                    ambiguousSpans.stream()
                            .anyMatch(span ->
                                    span.startUtf16() == text.indexOf("position_x")
                                            && span.kind().equals("pbs-function")));
        }

        var malformedText = text + "declare struct {}";
        var malformed = moduleSource("ball.pbs", malformedText, FrontendSourceRole.SOURCE);
        var malformedSpans =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        malformed, List.of(malformed, sibling, barrel), "project"),
                                () -> false)
                        .spans();
        assertFalse(
                malformedSpans.stream()
                        .anyMatch(
                                span -> span.startUtf16() == malformedText.indexOf("position_x")));
    }

    private static FrontendSourceDocument moduleSource(
            String name, String text, FrontendSourceRole role) {
        return new FrontendSourceDocument(
                Path.of("app", name),
                text,
                "PROJECT",
                name,
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                "app",
                List.of("game"),
                role);
    }

    @Test
    void incompleteCallArgumentsKeepConfirmedSymbolsWithoutInferringAReturnType() {
        var sibling =
                moduleSource(
                        "main.pbs",
                        """
                        declare const SCALE: int = 4;
                        declare struct Sample(pub value: int);
                        fn clamp(value: int, low: int, high: int) -> Sample {
                            return new Sample(value);
                        }
                        """,
                        FrontendSourceRole.SOURCE);
        var barrel =
                moduleSource(
                        "mod.barrel",
                        """
                        mod const SCALE;
                        mod struct Sample;
                        mod fn clamp(value: int, low: int, high: int) -> Sample;
                        """,
                        FrontendSourceRole.MODULE_SURFACE);
        var provider = new PbsFrontendHighlightProvider();
        for (var call :
                List.of(
                        "clamp(1,)",
                        "clamp(, 6, 10)",
                        "clamp(1,, 10)",
                        "clamp(1, 6 + )",
                        "clamp(1,")) {
            var text =
                    """
                    fn color() -> int {
                        let before = SCALE;
                        let incomplete = %s;
                        clamp(1,))))
                        let after = clamp(1, 6, 10);
                        return before + after.value + incomplete.value;
                    }
                    """
                            .formatted(call);
            var document = moduleSource("ball.pbs", text, FrontendSourceRole.SOURCE);
            var spans =
                    provider.analyze(
                                    new FrontendHighlightSnapshot(
                                            document,
                                            List.of(document, sibling, barrel),
                                            "project"),
                                    () -> false)
                            .spans();
            assertEquals(
                    3,
                    spans.stream()
                            .filter(span ->
                                    span.kind().equals("pbs-function")
                                            && text.substring(span.startUtf16(), span.endUtf16())
                                                    .equals("clamp"))
                            .count(),
                    call);
            assertTrue(
                    spans.stream()
                            .anyMatch(span ->
                                    span.startUtf16() == text.indexOf("SCALE")
                                            && span.kind().equals("pbs-const")),
                    call);
            assertTrue(
                    spans.stream()
                            .anyMatch(span ->
                                    span.startUtf16() == text.indexOf("value")
                                            && span.kind().equals("pbs-field")),
                    call);
            assertFalse(
                    spans.stream().anyMatch(span -> span.startUtf16() == text.lastIndexOf("value")),
                    call);
        }
    }

    @Test
    void importedRomTypeIsHighlighted() {
        var context = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/data/types.pbs"),
                        "rom Record { value: int; }",
                        "SDK",
                        "types.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("data"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/data/mod.barrel"),
                        "pub rom Record;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("data"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Record } from @sdk:data; fn f(p: Record) -> int { return p.value; }";
        var result =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(text).document(), List.of(source, barrel), "sdk"),
                                () -> false);
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("Record")
                                        && s.kind().equals("pbs-struct")));
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("value")
                                        && s.kind().equals("pbs-field")));
        var facadeSource =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/rom.pbs"),
                        "import { Record } from @sdk:data;",
                        "SDK",
                        "rom.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.SOURCE);
        var facadeBarrel =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/mod.barrel"),
                        "pub rom Record;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.MODULE_SURFACE);
        var reexportText =
                "import { Record } from @sdk:facade; fn f(p: Record) -> int { return p.value; }";
        var reexport =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(reexportText).document(),
                                        List.of(source, barrel, facadeSource, facadeBarrel),
                                        "sdk"),
                                () -> false);
        assertTrue(
                reexport.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == reexportText.indexOf("value")
                                        && s.kind().equals("pbs-field")));
    }

    @Test
    void importedHostMethodIsHighlighted() {
        var context = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/io/types.pbs"),
                        "declare host Gfx { fn draw() -> int; }",
                        "SDK",
                        "types.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("io"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/io/mod.barrel"),
                        "pub host Gfx;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("io"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Gfx } from @sdk:io; fn f() -> int { return Gfx.draw(); }";
        var result =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(text).document(), List.of(source, barrel), "sdk"),
                                () -> false);
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("draw")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void importedSdkSymbolRequiresUniquePublicBoundBarrel() {
        var text = "import { Point } from @sdk:math; fn f(p: Point) {}";
        var document = snapshot(text).document();
        var context = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/math/types.pbs"),
                        "declare struct Point(pub x: int, secret: int) { fn value() -> int { return this.x; } }",
                        "SDK",
                        "types.pbs",
                        "pbs",
                        true,
                        context,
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
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var provider = new PbsFrontendHighlightProvider();
        var result =
                provider.analyze(
                        new FrontendHighlightSnapshot(document, List.of(source, barrel), "sdk"),
                        () -> false);
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        var memberText =
                "import { Point } from @sdk:math; fn f(p: Point) -> int { return p.x + p.secret + p.value(); }";
        var memberResult =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(memberText).document(), List.of(source, barrel), "sdk"),
                        () -> false);
        assertTrue(
                memberResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == memberText.indexOf(".x") + 1
                                        && s.kind().equals("pbs-field")));
        assertFalse(
                memberResult.spans().stream()
                        .anyMatch(s -> s.startUtf16() == memberText.indexOf(".secret") + 1));
        assertTrue(
                memberResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == memberText.indexOf(".value") + 1
                                        && s.kind().equals("pbs-method")));
        var shadowText =
                "import { Point } from @sdk:math; fn f(Point: int) -> int { return Point; }";
        var shadow =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(shadowText).document(), List.of(source, barrel), "sdk"),
                        () -> false);
        assertFalse(
                shadow.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == shadowText.lastIndexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        var facadeSource =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/use.pbs"),
                        "import { Point } from @sdk:math;",
                        "SDK",
                        "use.pbs",
                        "pbs",
                        true,
                        context,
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
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.MODULE_SURFACE);
        var reexportText = "import { Point } from @sdk:facade; fn f(p: Point) {}";
        var reexport =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(reexportText).document(),
                                List.of(source, barrel, facadeSource, facadeBarrel),
                                "sdk"),
                        () -> false);
        assertTrue(
                reexport.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == reexportText.lastIndexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        var aliasText = "import { Point as Vec } from @sdk:math; fn f(p: Vec) {}";
        var alias =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(aliasText).document(), List.of(source, barrel), "sdk"),
                        () -> false);
        assertTrue(
                alias.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == aliasText.lastIndexOf("Vec")
                                        && s.kind().equals("pbs-struct")));
        var otherSource =
                new FrontendSourceDocument(
                        Path.of("sdk/other/types.pbs"),
                        "declare struct Point(pub y: int);",
                        "SDK",
                        "types.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("other"),
                        FrontendSourceRole.SOURCE);
        var otherBarrel =
                new FrontendSourceDocument(
                        Path.of("sdk/other/mod.barrel"),
                        "pub struct Point;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("other"),
                        FrontendSourceRole.MODULE_SURFACE);
        var aliasesText =
                "import { Point as A } from @sdk:math; import { Point as B } from @sdk:other; fn f(a: A, b: B) -> int { return a.x + b.y; }";
        var aliases =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(aliasesText).document(),
                                List.of(source, barrel, otherSource, otherBarrel),
                                "sdk"),
                        () -> false);
        assertTrue(
                aliases.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == aliasesText.lastIndexOf("A")
                                        && s.kind().equals("pbs-struct")));
        assertTrue(
                aliases.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == aliasesText.lastIndexOf("B")
                                        && s.kind().equals("pbs-struct")));
        assertTrue(
                aliases.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == aliasesText.indexOf("x +")
                                        && s.kind().equals("pbs-field")));
        assertTrue(
                aliases.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == aliasesText.indexOf("y;")
                                        && s.kind().equals("pbs-field")));
        assertTrue(
                result.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("math")
                                        && s.kind().equals("pbs-module")));
        var repeatedFacade =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/repeated.pbs"),
                        "import { Point } from @sdk:math;",
                        "SDK",
                        "repeated.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.SOURCE);
        var repeated =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(reexportText).document(),
                                List.of(source, barrel, facadeSource, facadeBarrel, repeatedFacade),
                                "sdk"),
                        () -> false);
        assertTrue(
                repeated.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == reexportText.lastIndexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        var barrelResult =
                provider.analyze(
                        new FrontendHighlightSnapshot(barrel, List.of(source), "sdk"), () -> false);
        assertTrue(
                barrelResult.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == barrel.text().indexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        var conflictingFacade =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/other.pbs"),
                        "import { Point } from @sdk:other;",
                        "SDK",
                        "other.pbs",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.SOURCE);
        var conflictingReexport =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(reexportText).document(),
                                List.of(
                                        source,
                                        barrel,
                                        facadeSource,
                                        facadeBarrel,
                                        conflictingFacade),
                                "sdk"),
                        () -> false);
        assertFalse(
                conflictingReexport.spans().stream()
                        .anyMatch(s -> s.startUtf16() == reexportText.lastIndexOf("Point")));
        var independent =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(text).document(),
                                List.of(
                                        source,
                                        barrel,
                                        facadeSource,
                                        facadeBarrel,
                                        conflictingFacade),
                                "sdk"),
                        () -> false);
        assertTrue(
                independent.spans().stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("Point")
                                        && s.kind().equals("pbs-struct")));
        var duplicateImportText =
                "import { Point } from @sdk:math; import { Point } from @sdk:facade; fn f(p: Point) {}";
        var duplicateImport =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                snapshot(duplicateImportText).document(),
                                List.of(source, barrel, facadeSource, facadeBarrel),
                                "sdk"),
                        () -> false);
        assertFalse(
                duplicateImport.spans().stream()
                        .anyMatch(s -> s.startUtf16() == duplicateImportText.lastIndexOf("Point")));
        var duplicate =
                new FrontendSourceDocument(
                        Path.of("sdk/math/other.barrel"),
                        "pub struct Point;",
                        "SDK",
                        "other.barrel",
                        "pbs",
                        true,
                        context,
                        List.of(),
                        "",
                        "sdk",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var ambiguous =
                provider.analyze(
                        new FrontendHighlightSnapshot(
                                document, List.of(source, barrel, duplicate), "sdk"),
                        () -> false);
        assertFalse(
                ambiguous.spans().stream().anyMatch(s -> s.startUtf16() == text.indexOf("Point")));
    }

    @Test
    void parserNamesUseUtf16OffsetsAndUnknownReferencesRemainLexical() {
        var text =
                "// 😀 café\ndeclare struct Point(x: int);\nfn f(p: Point) -> int { return unknown; }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                text.substring(s.startUtf16(), s.endUtf16()).equals("Point")
                                        && s.kind().equals("pbs-struct")));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                text.substring(s.startUtf16(), s.endUtf16()).equals("p")
                                        && s.kind().equals("pbs-parameter")));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                text.substring(s.startUtf16(), s.endUtf16()).equals("unknown")));
    }

    @Test
    void resolvesParametersInSeparateScopes() {
        var text = "fn f(p: int) -> int { return p; }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("p")
                                        && s.kind().equals("pbs-parameter")));
        var duplicate = "fn f(p: int) -> int { return p; } fn g(p: int) -> int { return p; }";
        var ambiguous =
                new PbsFrontendHighlightProvider()
                        .analyze(snapshot(duplicate), () -> false)
                        .spans();
        assertTrue(
                ambiguous.stream()
                        .anyMatch(s ->
                                s.startUtf16() == duplicate.lastIndexOf("p")
                                        && s.kind().equals("pbs-parameter")));
    }

    @Test
    void primitiveTypesAreContextualAndUnresolvedMembersRemainUncolored() {
        var text =
                "fn f(x: float) -> int { let str: int = 0; let v = unknown.x; return x as int; }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("float")
                                        && s.kind().equals("pbs-builtin-type")));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("int")
                                        && s.kind().equals("pbs-builtin-type")));
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("str:")
                                        && s.kind().equals("pbs-builtin-type")));
        assertFalse(spans.stream().anyMatch(s -> s.startUtf16() == text.indexOf("unknown.x") + 8));
    }

    @Test
    void nominalTypeNamedI32IsNotPrimitive() {
        var text = "declare struct i32 {} fn f(x: i32) -> i32 { return x; }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertFalse(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("i32", text.indexOf("fn f"))
                                        && s.kind().equals("pbs-builtin-type")));
    }

    @Test
    void resolvesFunctionReferenceToUniqueCurrentDeclaration() {
        var text = "fn target() -> int { return 1; } fn f() -> int { return target(); }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("target")
                                        && s.kind().equals("pbs-function")));
    }

    @Test
    void highlightsRealCoreAndSdkImports() throws Exception {
        var resource = getClass().getResource("/game/stdlib/1");
        assertNotNull(resource);
        var root = Path.of(resource.toURI());
        var context = new FrontendEditorialContext(null, null, null);
        var docs = new ArrayList<FrontendSourceDocument>();
        for (var family : List.of("core", "sdk")) {
            try (var files = Files.walk(root.resolve(family))) {
                for (var file : files.filter(Files::isRegularFile).toList()) {
                    var name = file.getFileName().toString();
                    if (!name.endsWith(".pbs") && !name.equals("mod.barrel")) continue;
                    var module = root.resolve(family).relativize(file.getParent());
                    var segments = new ArrayList<String>();
                    for (var part : module)
                        if (!part.toString().isEmpty()) segments.add(part.toString());
                    docs.add(
                            new FrontendSourceDocument(
                                    file,
                                    Files.readString(file),
                                    family.toUpperCase(Locale.ROOT),
                                    name,
                                    "pbs",
                                    true,
                                    context,
                                    List.of(),
                                    "",
                                    family,
                                    segments,
                                    name.equals("mod.barrel")
                                            ? FrontendSourceRole.MODULE_SURFACE
                                            : FrontendSourceRole.SOURCE));
                }
            }
        }
        var text =
                "import { Behaviour, GameObject } from @core:scene/arena; import { Updatable } from @core:scene; import { Gfx } from @sdk:gfx; import { mathf } from @sdk:mathf; fn f() -> float { Gfx.draw_line(0,0,0,0,0); return mathf.cos(0.0); }";
        var spans =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(text).document(), docs, "real"),
                                () -> false)
                        .spans();
        var sample =
                "import { GameObject } from @core:scene/arena; import { Vec2 } from @core:math; fn project(x: float, y: float) -> Vec2 { let count: int = 1; let label: str = \"test\"; let ss: Vec2 = new Vec2(x,y); let left = ss.x; let top = ss.y; return ss; }";
        var actual =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(sample).document(), docs, "real"),
                                () -> false)
                        .spans();
        for (var name : List.of("float", "int", "str", "Vec2"))
            assertTrue(
                    actual.stream()
                            .anyMatch(s ->
                                    s.startUtf16() == sample.indexOf(name)
                                            && s.kind().equals("pbs-builtin-type")),
                    name);
        for (var name : List.of("ss.x", "ss.y"))
            assertTrue(
                    actual.stream()
                            .anyMatch(s ->
                                    s.startUtf16() == sample.indexOf(name) + 3
                                            && s.kind().equals("pbs-field")),
                    name);
        assertTrue(
                actual.stream()
                        .anyMatch(s ->
                                s.startUtf16() == sample.indexOf("x,y")
                                        && s.kind().equals("pbs-parameter")));
        for (var name : List.of("Behaviour", "GameObject", "Updatable", "Gfx", "mathf"))
            assertTrue(spans.stream().anyMatch(s -> s.startUtf16() == text.indexOf(name)), name);
        for (var name : List.of("draw_line", "cos"))
            assertTrue(
                    spans.stream()
                            .anyMatch(s ->
                                    s.startUtf16() == text.indexOf(name)
                                            && s.kind().equals("pbs-method")),
                    name);
    }

    @Test
    void highlightsRealCoreColorImport() throws Exception {
        var resource = getClass().getResource("/game/stdlib/1/core/color");
        assertNotNull(resource);
        var root = Path.of(resource.toURI());
        var context = new FrontendEditorialContext(null, null, null);
        var docs = new ArrayList<FrontendSourceDocument>();
        try (var files = Files.list(root)) {
            for (var file : files.toList()) {
                if (!Files.isRegularFile(file)) continue;
                var name = file.getFileName().toString();
                docs.add(
                        new FrontendSourceDocument(
                                file,
                                Files.readString(file),
                                "CORE",
                                name,
                                "pbs",
                                true,
                                context,
                                List.of(),
                                "",
                                "core",
                                List.of("color"),
                                name.equals("mod.barrel")
                                        ? FrontendSourceRole.MODULE_SURFACE
                                        : FrontendSourceRole.SOURCE));
            }
        }
        var text = "import { RED } from @core:color; fn f() -> int { return RED; }";
        var spans =
                new PbsFrontendHighlightProvider()
                        .analyze(
                                new FrontendHighlightSnapshot(
                                        snapshot(text).document(), docs, "real"),
                                () -> false)
                        .spans();
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("RED")
                                        && s.kind().equals("pbs-const")));
    }

    @Test
    void resolvesThisMethodAgainstItsDeclaration() {
        var text =
                "declare struct Cube() { fn project() -> int { return 1; } fn draw() -> int { return this.project(); } }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.indexOf("project")
                                        && s.kind().equals("pbs-method")));
        assertTrue(
                spans.stream()
                        .anyMatch(s ->
                                s.startUtf16() == text.lastIndexOf("project")
                                        && s.kind().equals("pbs-method")));
    }

    @Test
    void doesNotColorUnresolvedReceiverMemberWithKnownName() {
        var text =
                "declare struct Cube() { fn project() -> int { return 1; } fn draw() -> int { return unknown.project(); } }";
        var spans = new PbsFrontendHighlightProvider().analyze(snapshot(text), () -> false).spans();
        assertFalse(spans.stream().anyMatch(s -> s.startUtf16() == text.lastIndexOf("project")));
    }

    @Test
    void cancelledAnalysisDoesNotReturnSuccess() {
        assertThrows(
                CancellationException.class,
                () ->
                        new PbsFrontendHighlightProvider()
                                .analyze(snapshot("fn f() {}"), () -> true));
    }

    @Test
    void invalidSpansAreRejected() {
        var snapshot = snapshot("a");
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new FrontendHighlightResult(
                                snapshot, List.of(new FrontendHighlightSpan(0, 2, "name"))));
    }
}
