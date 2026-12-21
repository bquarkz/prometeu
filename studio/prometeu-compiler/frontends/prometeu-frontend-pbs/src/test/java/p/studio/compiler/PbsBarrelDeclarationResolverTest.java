package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsBarrelDeclarationResolverTest {
    @Test
    void declarationNameDoesNotConflictWithParameter() {
        var source =
                doc(
                        "math/main.pbs",
                        "fn f(f: int) -> int { return f; }",
                        "math",
                        FrontendSourceRole.SOURCE);
        var barrel =
                doc(
                        "math/mod.barrel",
                        "pub fn f(f: int) -> int;",
                        "math",
                        FrontendSourceRole.MODULE_SURFACE);
        var result = resolve(barrel, List.of(source, barrel), "f(");
        assertEquals(FrontendDeclarationStatus.FOUND, result.status());
        assertEquals(source.text().indexOf("f("), result.targets().getFirst().startUtf16());
    }

    private FrontendSourceDocument doc(
            String path, String text, String module, FrontendSourceRole role) {
        return new FrontendSourceDocument(
                Path.of(path),
                text,
                "PROJECT",
                path,
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                "demo",
                List.of(module),
                role);
    }

    private FrontendDeclarationResult resolve(
            FrontendSourceDocument barrel, List<FrontendSourceDocument> docs, String name) {
        return new PbsFrontendDeclarationProvider()
                .resolve(
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(barrel, docs, "v1"),
                                barrel.text().indexOf(name),
                                true),
                        () -> false);
    }

    @Test
    void goesFromBarrelToBoundDeclaration() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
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
                        "demo",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var text = "pub fn target() -> int;";
        var barrel =
                new FrontendSourceDocument(
                        Path.of("math/mod.barrel"),
                        text,
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot = new FrontendHighlightSnapshot(barrel, List.of(source, barrel), "v1");
        var result =
                PbsBarrelDeclarationResolver.resolve(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("target"), true),
                        () -> {});
        assertEquals(FrontendDeclarationStatus.FOUND, result.status());
        assertEquals(source.path(), result.targets().getFirst().sourceKey());
        assertEquals(source.text().indexOf("target"), result.targets().getFirst().startUtf16());
    }

    @Test
    void reexportResolvesOriginalThroughAlias() {
        var source =
                doc("base/main.pbs", "declare struct Point();", "base", FrontendSourceRole.SOURCE);
        var base =
                doc(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "base",
                        FrontendSourceRole.MODULE_SURFACE);
        var facade =
                doc(
                        "facade/main.pbs",
                        "import { Point as Alias } from @demo:base;",
                        "facade",
                        FrontendSourceRole.SOURCE);
        var barrel =
                doc(
                        "facade/mod.barrel",
                        "pub struct Alias;",
                        "facade",
                        FrontendSourceRole.MODULE_SURFACE);
        var result = resolve(barrel, List.of(source, base, facade, barrel), "Alias");
        assertEquals(FrontendDeclarationStatus.FOUND, result.status());
        assertEquals(source.path(), result.targets().getFirst().sourceKey());
        assertEquals(source.text().indexOf("Point"), result.targets().getFirst().startUtf16());
    }

    @Test
    void unboundPrivateDeclarationDoesNotProduceTarget() {
        var source =
                doc(
                        "base/main.pbs",
                        "fn hidden() -> int { return 1; }",
                        "base",
                        FrontendSourceRole.SOURCE);
        var base =
                doc(
                        "base/mod.barrel",
                        "mod fn hidden() -> int;",
                        "base",
                        FrontendSourceRole.MODULE_SURFACE);
        var facade =
                doc(
                        "facade/main.pbs",
                        "import { hidden } from @demo:base;",
                        "facade",
                        FrontendSourceRole.SOURCE);
        var barrel =
                doc(
                        "facade/mod.barrel",
                        "pub fn hidden() -> int;",
                        "facade",
                        FrontendSourceRole.MODULE_SURFACE);
        var result = resolve(barrel, List.of(source, base, facade, barrel), "hidden");
        assertNotEquals(FrontendDeclarationStatus.FOUND, result.status());
    }

    @Test
    void selectsMatchingBarrelOverload() {
        var source =
                doc(
                        "math/main.pbs",
                        "fn pick(v: int) -> int { return v; } fn pick(v: str) -> str { return v; }",
                        "math",
                        FrontendSourceRole.SOURCE);
        var barrel =
                doc(
                        "math/mod.barrel",
                        "pub fn pick(v: int) -> int; pub fn pick(v: str) -> str;",
                        "math",
                        FrontendSourceRole.MODULE_SURFACE);
        var result =
                new PbsFrontendDeclarationProvider()
                        .resolve(
                                new FrontendDeclarationSnapshot(
                                        new FrontendHighlightSnapshot(
                                                barrel, List.of(source, barrel), "v1"),
                                        barrel.text().lastIndexOf("pick"),
                                        true),
                                () -> false);
        assertEquals(FrontendDeclarationStatus.FOUND, result.status());
        assertEquals(source.text().lastIndexOf("pick"), result.targets().getFirst().startUtf16());
    }
}
