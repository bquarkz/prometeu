package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendCallHierarchyProvider;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendDeclarationStatus;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;

class PbsFrontendCallHierarchyProviderTest {
    @Test
    void confirmsOverloadsAndRecursionWithUtf16Sites() {
        var text =
                """
                // 🧭
                fn choice(value: int) -> int { return value; }
                fn choice(value: bool) -> bool { return value; }
                fn other() -> bool { return choice(true); }
                fn recur() { recur(); }
                """;
        var result = resolve(text, "choice(true)");
        assertEquals(FrontendDeclarationStatus.FOUND, result.status(), result.toString());
        assertEquals(text.indexOf("choice(value: bool)"), result.roots().getFirst().startUtf16());
        assertEquals(2, result.edges().size());
        var edge = result.edges().getFirst();
        assertEquals("other()", edge.caller().label());
        assertEquals("choice(bool)", edge.callee().label());
        assertEquals(text.indexOf("choice(true)"), edge.site().startUtf16());
        assertEquals(result.edges().getLast().caller(), result.edges().getLast().callee());
    }

    @Test
    void keepsLocalCallsInProjectsNamedLikeInstalledNamespaces() {
        for (var name : List.of("core", "sdk")) {
            var installedOrigin = name.toUpperCase(Locale.ROOT);
            var text =
                    "import { installed } from @"
                            + name
                            + ":math;\n"
                            + "fn local() {} fn run() { local(); sibling(); installed(); }";
            var module = List.of("math");
            var focus =
                    source("main.pbs", text, "PROJECT", name, module, FrontendSourceRole.SOURCE);
            var sibling =
                    source(
                            "sibling.pbs",
                            "fn sibling() {}",
                            "PROJECT",
                            name,
                            module,
                            FrontendSourceRole.SOURCE);
            var ownSurface =
                    source(
                            "mod.barrel",
                            "pub fn sibling();",
                            "PROJECT",
                            name,
                            module,
                            FrontendSourceRole.MODULE_SURFACE);
            var installed =
                    source(
                            "installed/math.pbs",
                            "fn installed() {}",
                            installedOrigin,
                            name,
                            module,
                            FrontendSourceRole.SOURCE);
            var installedSurface =
                    source(
                            "installed/mod.barrel",
                            "pub fn installed();",
                            installedOrigin,
                            name,
                            module,
                            FrontendSourceRole.MODULE_SURFACE);
            var result =
                    new PbsFrontendCallHierarchyProvider()
                            .resolve(
                                    new FrontendDeclarationSnapshot(
                                            new FrontendHighlightSnapshot(
                                                    focus,
                                                    List.of(
                                                            focus,
                                                            sibling,
                                                            ownSurface,
                                                            installed,
                                                            installedSurface),
                                                    "v1"),
                                            text.indexOf("run"),
                                            true),
                                    () -> false);
            assertEquals(FrontendDeclarationStatus.FOUND, result.status(), result.toString());
            assertEquals(
                    List.of(focus.path(), sibling.path(), installed.path()),
                    result.edges().stream().map(edge -> edge.callee().sourceKey()).toList());
        }
    }

    @Test
    void ignoresOtherLanguagesInTheModuleInventory() {
        var pbs =
                source(
                        "main.pbs",
                        "fn local() {} fn run() { local(); }",
                        "PROJECT",
                        "Editor",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var other =
                new FrontendSourceDocument(
                        Path.of("main.other"),
                        "!! this is not PBS",
                        "PROJECT",
                        "main.other",
                        "other",
                        false,
                        pbs.context(),
                        List.of(),
                        "",
                        "Editor",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(pbs, List.of(pbs, other), "v1");
        var result =
                new PbsFrontendHoverProvider()
                        .hover(
                                new FrontendDeclarationSnapshot(
                                        snapshot, pbs.text().lastIndexOf("local"), true),
                                () -> false);
        assertTrue(result.complete());
        assertFalse(result.candidates().isEmpty());
    }

    @Test
    void barrelHoverUsesItsOwnOriginAndLanguage() {
        var coordinates = List.of("color");
        var source =
                source(
                        "game/color.pbs",
                        "fn tint() {}",
                        "PROJECT",
                        "core",
                        coordinates,
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "game/mod.barrel",
                        "pub fn tint();",
                        "PROJECT",
                        "core",
                        coordinates,
                        FrontendSourceRole.MODULE_SURFACE);
        var installed =
                source(
                        "installed/color.pbs",
                        "fn tint() {}",
                        "CORE",
                        "core",
                        coordinates,
                        FrontendSourceRole.SOURCE);
        var installedBarrel =
                source(
                        "installed/mod.barrel",
                        "pub fn tint();",
                        "CORE",
                        "core",
                        coordinates,
                        FrontendSourceRole.MODULE_SURFACE);
        var foreign =
                new FrontendSourceDocument(
                        Path.of("game/foreign"),
                        "!! this is not PBS",
                        "PROJECT",
                        "foreign",
                        "other",
                        false,
                        source.context(),
                        List.of(),
                        "",
                        "core",
                        coordinates,
                        FrontendSourceRole.SOURCE);
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                barrel,
                                List.of(source, barrel, installed, installedBarrel, foreign),
                                "v1"),
                        barrel.text().indexOf("tint"),
                        true);
        var declaration = new PbsFrontendDeclarationProvider().resolve(request, () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, declaration.status());
        assertEquals(
                List.of(source.path()),
                declaration.targets().stream().map(t -> t.sourceKey()).toList());
        assertFalse(
                new PbsFrontendHoverProvider().hover(request, () -> false).candidates().isEmpty());
    }

    @Test
    void doesNotAttributeAnAmbiguousCall() {
        var result =
                resolve(
                        """
                        fn val() -> int { return 1; }
                        fn val() -> bool { return true; }
                        fn test() { let x = val(); }
                        """,
                        "val();");
        assertEquals(FrontendDeclarationStatus.PARTIAL, result.status());
        assertTrue(result.roots().isEmpty());
        assertTrue(result.edges().isEmpty());
    }

    @Test
    void followsClosedProjectModulesAndInstalledDeclarations() {
        var text =
                """
                import { target as call } from @Editor:math;
                import { clamp } from @core:math;
                fn current() -> int { return call() + clamp(1, 0, 2); }
                """;
        var result =
                resolve(
                        text,
                        "current",
                        source(
                                "math/main.pbs",
                                "fn target() -> int { return 1; }",
                                "PROJECT",
                                "Editor",
                                List.of("math"),
                                FrontendSourceRole.SOURCE),
                        source(
                                "math/mod.barrel",
                                "pub fn target() -> int;",
                                "PROJECT",
                                "Editor",
                                List.of("math"),
                                FrontendSourceRole.MODULE_SURFACE),
                        source(
                                "core/math/main.pbs",
                                "fn clamp(x: int, low: int, high: int) -> int { return x; }",
                                "CORE",
                                "core",
                                List.of("math"),
                                FrontendSourceRole.SOURCE),
                        source(
                                "core/math/mod.barrel",
                                "pub fn clamp(x: int, low: int, high: int) -> int;",
                                "CORE",
                                "core",
                                List.of("math"),
                                FrontendSourceRole.MODULE_SURFACE));
        assertEquals(FrontendDeclarationStatus.FOUND, result.status(), result.toString());
        assertEquals(
                List.of(
                        Path.of("math/main.pbs").toAbsolutePath(),
                        Path.of("core/math/main.pbs").toAbsolutePath()),
                result.edges().stream().map(edge -> edge.callee().sourceKey()).toList());
    }

    @Test
    void incompleteInventoryDoesNotConfirmCrossSourceCalls() {
        var text =
                """
                import { target } from @Editor:math;
                fn local() {}
                fn current() { local(); target(); }
                """;
        var focus =
                source("main.pbs", text, "PROJECT", "Editor", List.of(), FrontendSourceRole.SOURCE);
        var target =
                source(
                        "math/main.pbs",
                        "fn target() {}",
                        "PROJECT",
                        "Editor",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "math/mod.barrel",
                        "pub fn target();",
                        "PROJECT",
                        "Editor",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot = new FrontendHighlightSnapshot(focus, List.of(target, barrel, focus), "v1");
        var result =
                new PbsFrontendCallHierarchyProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        snapshot, text.indexOf("current"), false),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.PARTIAL, result.status(), result.toString());
        assertEquals(
                List.of("local()"),
                result.edges().stream().map(edge -> edge.callee().label()).toList());
    }

    @Test
    void resolvesNamedConstructorOverloadsAndCallsFromTheirBodies() {
        var text =
                """
                fn target() {}
                declare struct S() {
                    ctor make(a: int) {}
                    ctor make(a: bool) { target(); }
                }
                fn test() { new S.make(true); }
                """;
        var result = resolve(text, "make(true)");
        assertEquals(FrontendDeclarationStatus.FOUND, result.status(), result.toString());
        assertEquals(text.indexOf("make(a: bool)"), result.roots().getFirst().startUtf16());
        assertEquals(text.indexOf("make(true)"), result.edges().getLast().site().startUtf16());
        assertEquals(
                List.of("target()", "S.make(bool)"),
                result.edges().stream().map(edge -> edge.callee().label()).toList());
    }

    @Test
    void attributesMemberCallsToTheReceiverAndIncludesImplementations() {
        var text =
                """
                declare struct A() { fn run() -> int { return 1; } }
                declare struct B() { fn run() -> int { return 2; } }
                declare contract C { fn go() -> int; }
                implements C for B using value { fn go() -> int { return value.run(); } }
                """;
        var result = resolve(text, "run();");
        assertEquals(FrontendDeclarationStatus.FOUND, result.status(), result.toString());
        var edge = result.edges().getFirst();
        assertEquals("B.go()", edge.caller().label());
        assertEquals("B.run()", edge.callee().label());
        assertEquals(text.indexOf("run()", text.indexOf("struct B")), edge.callee().startUtf16());
    }

    @Test
    void resolvesGenericCallsToTheAuthoredDeclaration() {
        var call = "identity<int>(1)";
        var text =
                """
                fn identity<T>(value: T) -> T { return value; }
                fn test() -> int { return %s; }
                """
                        .formatted(call);
        var result = resolve(text, call);
        assertEquals(FrontendDeclarationStatus.FOUND, result.status(), result.toString());
        assertEquals(text.indexOf("identity<T>"), result.roots().getFirst().startUtf16());
        assertEquals(1, result.edges().size());
        assertEquals(text.indexOf(call), result.edges().getFirst().site().startUtf16());
    }

    @Test
    void rejectsRawGenericFunctionCalls() {
        var result =
                resolve(
                        """
                        fn identity<T>(value: T) -> T { return value; }
                        fn test() -> int { return identity(1); }
                        """,
                        "identity(1)");
        assertEquals(FrontendDeclarationStatus.PARTIAL, result.status());
        assertTrue(result.roots().isEmpty());
        assertTrue(result.edges().isEmpty());
    }

    @Test
    void importedGenericBodyCannotReplaceCallAtMatchingLocalOffset() {
        var text =
                """
                import { generic } from @Editor:foreign;
                fn alpha() {}
                fn local() { alpha(); }
                fn use() -> int { return generic<int>(1); }
                """;
        var body = "fn beta() {} fn generic<T>(value: T) -> T { beta(); return value; }";
        int align =
                text.indexOf("alpha();")
                        + "alpha".length()
                        - body.indexOf("beta();")
                        - "beta".length();
        assertTrue(align >= 0);
        var result =
                resolve(
                        text,
                        "alpha();",
                        source(
                                "foreign/main.pbs",
                                " ".repeat(align) + body,
                                "PROJECT",
                                "Editor",
                                List.of("foreign"),
                                FrontendSourceRole.SOURCE),
                        source(
                                "foreign/mod.barrel",
                                "pub fn generic<T>(value: T) -> T;",
                                "PROJECT",
                                "Editor",
                                List.of("foreign"),
                                FrontendSourceRole.MODULE_SURFACE));
        assertEquals(
                text.indexOf("alpha()"), result.roots().getFirst().startUtf16(), result.toString());
        assertTrue(
                result.edges().stream()
                        .anyMatch(edge ->
                                edge.caller().label().equals("local()")
                                        && edge.callee().label().equals("alpha()")));
        assertTrue(
                result.edges().stream()
                        .anyMatch(edge ->
                                edge.caller().label().equals("use()")
                                        && edge.callee().label().equals("generic(T)")));
    }

    @Test
    void honoursCancellation() {
        var source =
                source(
                        "main.pbs",
                        "fn current() {}",
                        "PROJECT",
                        "Editor",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(source, List.of(source), "v1"), 3, true);
        assertThrows(
                CancellationException.class,
                () -> new PbsFrontendCallHierarchyProvider().resolve(request, () -> true));
    }

    private static FrontendCallHierarchyProvider.Result resolve(
            String text, String caret, FrontendSourceDocument... captured) {
        var source =
                source("main.pbs", text, "PROJECT", "Editor", List.of(), FrontendSourceRole.SOURCE);
        var sources = new ArrayList<>(List.of(captured));
        sources.add(source);
        return new PbsFrontendCallHierarchyProvider()
                .resolve(
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(source, sources, "v1"),
                                text.indexOf(caret),
                                true),
                        () -> false);
    }

    private static FrontendSourceDocument source(
            String path,
            String text,
            String origin,
            String project,
            List<String> module,
            FrontendSourceRole role) {
        return new FrontendSourceDocument(
                Path.of(path),
                text,
                origin,
                path,
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                project,
                module,
                role);
    }
}
