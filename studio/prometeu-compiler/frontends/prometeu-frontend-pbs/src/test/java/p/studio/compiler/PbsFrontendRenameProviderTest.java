package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.FrontendSemanticPresentationSpec;
import p.studio.compiler.services.*;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.HighlightSourceRole;
import p.studio.language.api.RenameSnapshot;
import p.studio.language.api.RenameStatus;
import p.studio.language.composition.FrontendLanguages;

class PbsFrontendRenameProviderTest {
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

    @Test
    void identifiesCrossFileTargetButDoesNotOfferUnverifiedEdits() {
        var sdk =
                source(
                        "core/color/main.pbs",
                        "declare builtin type Color() {}",
                        "CORE",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "core/color/mod.barrel",
                        "pub struct Color;",
                        "CORE",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color as Tint } from @core:color; fn f(x: Tint) {}";
        var live =
                source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(live, List.of(live, sdk, barrel), "v1"),
                        text.indexOf("Color"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var result = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status());
        assertEquals(sdk.path(), result.candidates().getFirst().sourceKey());
        var analysis =
                provider.analyze(snapshot, result.candidates().getFirst(), "Shade", () -> false);
        assertEquals(FrontendRenameStatus.READ_ONLY, analysis.status());
        assertTrue(analysis.edits().isEmpty());
    }

    @Test
    void bindingVerifierRejectsCaptureByRenamingParameter() {
        var beforeText = "fn f(x: int) { let y = 0; let z = x; }";
        var afterText = "fn f(y: int) { let y = 0; let z = y; }";
        var before =
                source(
                        "main.pbs",
                        beforeText,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var after =
                source(
                        "main.pbs",
                        afterText,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var edits =
                List.of(
                        new FrontendCapturedRenameEdit(
                                before.path(),
                                beforeText.indexOf("x:"),
                                beforeText.indexOf("x:") + 1,
                                "x",
                                "y"),
                        new FrontendCapturedRenameEdit(
                                before.path(),
                                beforeText.lastIndexOf("x"),
                                beforeText.lastIndexOf("x") + 1,
                                "x",
                                "y"));
        assertFalse(
                PbsRenameBindingVerifier.verify(
                        new FrontendHighlightSnapshot(before, List.of(before), "v1"),
                        new FrontendHighlightSnapshot(after, List.of(after), "v1"),
                        edits,
                        () -> {}));
    }

    @Test
    void proposesLocalRenameAndRejectsCapture() {
        var text = "fn f(x: int) { let y = 0; let z = x; }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("x:"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status());
        var target = identified.candidates().getFirst();
        var safe = provider.analyze(snapshot, target, "input", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, safe.status());
        assertEquals(2, safe.edits().size());
        var unsafe = provider.analyze(snapshot, target, "y", () -> false);
        assertEquals(FrontendRenameStatus.CONFLICT, unsafe.status());
        assertTrue(unsafe.edits().isEmpty());
    }

    @Test
    void bindingVerifierRejectsReplacingOneDuplicateWithAnother() {
        var beforeText = "fn f() { let x = 1; let x = 2; let y = 3; }";
        var afterText = "fn f() { let y = 1; let x = 2; let y = 3; }";
        var before =
                source(
                        "main.pbs",
                        beforeText,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var after =
                source(
                        "main.pbs",
                        afterText,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        int offset = beforeText.indexOf("x");
        var edits =
                List.of(
                        new FrontendCapturedRenameEdit(
                                before.path(), offset, offset + 1, "x", "y"));
        assertFalse(
                PbsRenameBindingVerifier.verify(
                        new FrontendHighlightSnapshot(before, List.of(before), "v1"),
                        new FrontendHighlightSnapshot(after, List.of(after), "v1"),
                        edits,
                        () -> {}));
    }

    @Test
    void rejectsUnusedDeclarationsCollidingInSameScope() {
        for (var text :
                List.of(
                        "declare struct Point(pub x: int, pub y: int) {}",
                        "fn f() { let x = 1; let y = 2; }",
                        "fn f(x: int, y: int) {}",
                        "fn f(x: int) { let y = 2; }")) {
            var doc =
                    source(
                            "main.pbs",
                            text,
                            "PROJECT",
                            "demo",
                            List.of(),
                            FrontendSourceRole.SOURCE);
            var snapshot =
                    new FrontendDeclarationSnapshot(
                            new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                            text.indexOf("x"),
                            true);
            var provider = new PbsFrontendRenameProvider();
            var identified = provider.identify(snapshot, () -> false);
            assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), text);
            var result =
                    provider.analyze(
                            snapshot, identified.candidates().getFirst(), "y", () -> false);
            assertEquals(FrontendRenameStatus.CONFLICT, result.status(), text + ": " + result);
        }
    }

    @Test
    void allowsUnusedLocalRenameAcrossSeparateBlocks() {
        var text = "fn f() { if true { let x = 1; } if true { let y = 2; } }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("x"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status());
        var result =
                provider.analyze(snapshot, identified.candidates().getFirst(), "y", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
    }

    @Test
    void identifiesExplicitImportAliasAsItsOwnTarget() {
        var sdk =
                source(
                        "core/color/main.pbs",
                        "declare builtin type Color() {}",
                        "CORE",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "core/color/mod.barrel",
                        "pub struct Color;",
                        "CORE",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color as Tint } from @core:color; fn f(x: Tint) {}";
        var live =
                source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(live, List.of(live, sdk, barrel), "v1"),
                        text.indexOf("Tint"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false).candidates().getFirst();
        assertEquals(FrontendDeclarationTargetKind.IMPORT, target.kind());
        assertEquals(live.path(), target.sourceKey());
        assertEquals(text.indexOf("Tint"), target.startUtf16());
        var useSnapshot =
                new FrontendDeclarationSnapshot(snapshot.sources(), text.lastIndexOf("Tint"), true);
        var use = provider.identify(useSnapshot, () -> false);
        assertEquals(target, use.candidates().getFirst());
        assertEquals(text.lastIndexOf("Tint"), use.occurrenceStart());
        assertEquals(text.lastIndexOf("Tint") + 4, use.occurrenceEnd());
        var analysis = provider.analyze(snapshot, target, "Shade", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, analysis.status());
        assertEquals(2, analysis.edits().size());
        assertTrue(analysis.edits().stream().allMatch(e -> e.expectedText().equals("Tint")));
        assertTrue(analysis.edits().stream().allMatch(e -> e.sourceKey().equals(live.path())));
    }

    @Test
    void renamesExportedDeclarationAndPreservesExplicitAlias() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Point as Alias } from @demo:base; fn f(x: Alias) {}";
        var client =
                source(
                        "client/main.pbs",
                        text,
                        "PROJECT",
                        "demo",
                        List.of("client"),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(base, List.of(base, barrel, client), "v1"),
                        base.text().indexOf("Point"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false).candidates().getFirst();
        var analysis = provider.analyze(snapshot, target, "Location", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, analysis.status(), analysis.toString());
        assertEquals(3, analysis.edits().size());
        assertTrue(analysis.edits().stream().allMatch(e -> e.expectedText().equals("Point")));
        assertTrue(
                analysis.edits().stream()
                        .anyMatch(e ->
                                e.sourceKey().equals(client.path())
                                        && e.startUtf16() == text.indexOf("Point")));
    }

    @Test
    void preservesChainedReexportAliasesWhenRenamingOriginal() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var first =
                source(
                        "first/main.pbs",
                        "import { Point as Alias } from @demo:base;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.SOURCE);
        var firstBarrel =
                source(
                        "first/mod.barrel",
                        "pub struct Alias;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.MODULE_SURFACE);
        var second =
                source(
                        "second/main.pbs",
                        "import { Alias as Final } from @demo:first;",
                        "PROJECT",
                        "demo",
                        List.of("second"),
                        FrontendSourceRole.SOURCE);
        var secondBarrel =
                source(
                        "second/mod.barrel",
                        "pub struct Final;",
                        "PROJECT",
                        "demo",
                        List.of("second"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                base,
                                List.of(base, baseBarrel, first, firstBarrel, second, secondBarrel),
                                "v1"),
                        base.text().indexOf("Point"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false).candidates().getFirst();
        var analysis = provider.analyze(snapshot, target, "Location", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, analysis.status(), analysis.toString());
        assertEquals(3, analysis.edits().size());
        assertTrue(analysis.edits().stream().allMatch(e -> e.expectedText().equals("Point")));
    }

    @Test
    void contractMethodRenamesImplementationsTogether() {
        var text =
                "declare contract Reader { fn read() -> int; } declare service S {} implements Reader for S using s { fn read() -> int { return 1; } }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("read"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
        var analysis =
                provider.analyze(
                        snapshot, identified.candidates().getFirst(), "fetch", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, analysis.status(), analysis.toString());
        assertEquals(2, analysis.edits().size());
        var implementationSnapshot =
                new FrontendDeclarationSnapshot(snapshot.sources(), text.lastIndexOf("read"), true);
        var implementation = provider.identify(implementationSnapshot, () -> false);
        assertEquals(
                FrontendRenameStatus.COMPLETE, implementation.status(), implementation.toString());
        var fromImplementation =
                provider.analyze(
                        implementationSnapshot,
                        implementation.candidates().getFirst(),
                        "fetch",
                        () -> false);
        assertEquals(
                FrontendRenameStatus.COMPLETE,
                fromImplementation.status(),
                fromImplementation.toString());
        assertEquals(2, fromImplementation.edits().size());
    }

    @Test
    void contractMethodRenamesCrossFileImplementation() {
        var contract =
                source(
                        "base/main.pbs",
                        "declare contract Reader { fn read() -> int; }",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "base/mod.barrel",
                        "pub contract Reader;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text =
                "import { Reader } from @demo:base; declare service S {} implements Reader for S using s { fn read() -> int { return 1; } }";
        var impl =
                source(
                        "impl/main.pbs",
                        text,
                        "PROJECT",
                        "demo",
                        List.of("impl"),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                contract, List.of(contract, barrel, impl), "v1"),
                        contract.text().indexOf("read"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var result = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        var analysis =
                provider.analyze(snapshot, result.candidates().getFirst(), "fetch", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, analysis.status(), analysis.toString());
        assertEquals(2, analysis.edits().size());
        assertTrue(analysis.edits().stream().anyMatch(e -> e.sourceKey().equals(impl.path())));
    }

    @Test
    void detectsCallableCollisionButAllowsDistinctOverload() {
        var provider = new PbsFrontendRenameProvider();
        for (var existing :
                List.of("fn g() -> int { return 2; }", "fn g(x: int) -> int { return x; }")) {
            var text = "fn f() -> int { return 1; } " + existing;
            var doc =
                    source(
                            "main.pbs",
                            text,
                            "PROJECT",
                            "demo",
                            List.of(),
                            FrontendSourceRole.SOURCE);
            var snapshot =
                    new FrontendDeclarationSnapshot(
                            new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                            text.indexOf("f()"),
                            true);
            var identified = provider.identify(snapshot, () -> false);
            assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
            var result =
                    provider.analyze(
                            snapshot, identified.candidates().getFirst(), "g", () -> false);
            assertEquals(
                    existing.startsWith("fn g()")
                            ? FrontendRenameStatus.CONFLICT
                            : FrontendRenameStatus.COMPLETE,
                    result.status(),
                    result.toString());
        }
    }

    @Test
    void detectsCallableCollisionAcrossFilesAndInMethods() {
        var first =
                source(
                        "a.pbs",
                        "fn f() -> int { return 1; }",
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var second =
                source(
                        "b.pbs",
                        "fn g() -> int { return 2; }",
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(first, List.of(first, second), "v1"),
                        first.text().indexOf("f()"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, target.status(), target.toString());
        assertEquals(
                FrontendRenameStatus.CONFLICT,
                provider.analyze(snapshot, target.candidates().getFirst(), "g", () -> false)
                        .status());
        var text =
                "declare struct Cube() { fn f() -> int { return 1; } fn g() -> int { return 2; } }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var methods =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("f()"),
                        true);
        var method = provider.identify(methods, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, method.status(), method.toString());
        assertEquals(
                FrontendRenameStatus.CONFLICT,
                provider.analyze(methods, method.candidates().getFirst(), "g", () -> false)
                        .status());
    }

    @Test
    void adapterPreservesOverloadChoice() {
        var text =
                "fn f() -> int { return 1; } fn f(x: int) -> int { return x; } fn test() { let x = f; }";
        var doc =
                new HighlightSource(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        "demo",
                        List.of(),
                        HighlightSourceRole.SOURCE);
        var highlight = new HighlightSnapshot(doc, List.of(doc), "v1");
        var snapshot =
                new RenameSnapshot(
                        new DeclarationSnapshot(highlight, text.lastIndexOf("f;"), true),
                        Optional.empty());
        var language =
                FrontendLanguages.provider(
                                "pbs",
                                Optional.empty(),
                                Optional.empty(),
                                FrontendSemanticPresentationSpec.empty(),
                                Optional.empty(),
                                (provider, input, diagnosticSnapshot, cancelled) -> {
                                    throw new AssertionError("Unexpected diagnostics");
                                },
                                Optional.empty(),
                                Optional.empty(),
                                Optional.empty(),
                                Optional.of(new PbsFrontendRenameProvider()))
                        .rename()
                        .orElseThrow();
        var result = language.identify(snapshot, () -> false);
        assertEquals(RenameStatus.CHOICE_REQUIRED, result.status(), result.toString());
        assertEquals(2, result.candidates().size());
    }

    @Test
    void overloadedReferenceRequiresChoice() {
        var text =
                "fn f() -> int { return 1; } fn f(x: int) -> int { return x; } fn test() { let x = f; }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.lastIndexOf("f;"),
                        true);
        var result = new PbsFrontendRenameProvider().identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.CHOICE_REQUIRED, result.status(), result.toString());
    }

    @Test
    void renamesFunctionAndItsCall() {
        var text = "fn helper() -> int { return 1; } fn f() -> int { return helper(); }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("helper"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
        var analysis =
                provider.analyze(
                        snapshot, identified.candidates().getFirst(), "compute", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, analysis.status(), analysis.toString());
        assertEquals(2, analysis.edits().size());
    }

    @Test
    void renamesStandaloneStructMethodAndCall() {
        var text =
                "declare struct Cube() { fn project() -> int { return 1; } fn draw() -> int { return this.project(); } }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("project"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, target.status());
        var result =
                provider.analyze(snapshot, target.candidates().getFirst(), "render", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertEquals(2, result.edits().size());
    }

    @Test
    void cancellationAndReadOnlyAreReported() {
        var text = "\ufeff// 😀\r\nfn helper() -> int { return 1; }\r\n";
        var doc = source("main.pbs", text, "CORE", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                        text.indexOf("helper"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        assertEquals(
                FrontendRenameStatus.CANCELLED, provider.identify(snapshot, () -> true).status());
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
        assertEquals(
                FrontendRenameStatus.CANCELLED,
                provider.analyze(snapshot, identified.candidates().getFirst(), "other", () -> true)
                        .status());
        assertEquals(
                FrontendRenameStatus.READ_ONLY,
                provider.analyze(snapshot, identified.candidates().getFirst(), "other", () -> false)
                        .status());
    }

    @Test
    void renamesOtherDeclarationKinds() {
        var examples =
                List.of(
                        "declare struct Point(pub field: int) {} fn f(p: Point) -> int { return p.field; }",
                        "declare global value: int = 1; fn f() -> int { return value; }",
                        "declare const VALUE: int; fn f() -> int { return VALUE; }",
                        "declare enum Mode(Idle = 0); fn f(x: Mode) {}",
                        "declare contract Reader {} fn f(x: Reader) {}");
        var names = List.of("field", "value", "VALUE", "Mode", "Reader");
        for (int i = 0; i < examples.size(); i++) {
            var text = examples.get(i);
            var name = names.get(i);
            var doc =
                    source(
                            "main.pbs",
                            text,
                            "PROJECT",
                            "demo",
                            List.of(),
                            FrontendSourceRole.SOURCE);
            var snapshot =
                    new FrontendDeclarationSnapshot(
                            new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                            text.indexOf(name),
                            true);
            var provider = new PbsFrontendRenameProvider();
            var identified = provider.identify(snapshot, () -> false);
            assertEquals(
                    FrontendRenameStatus.COMPLETE, identified.status(), name + ": " + identified);
            var result =
                    provider.analyze(
                            snapshot,
                            identified.candidates().getFirst(),
                            "Replacement",
                            () -> false);
            assertEquals(FrontendRenameStatus.COMPLETE, result.status(), name + ": " + result);
            assertEquals(2, result.edits().size(), name);
        }
    }

    @Test
    void renamesExportedAliasAndDownstreamUses() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Point as Alias } from @demo:base;";
        var first =
                source(
                        "first/main.pbs",
                        text,
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.SOURCE);
        var firstBarrel =
                source(
                        "first/mod.barrel",
                        "pub struct Alias;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.MODULE_SURFACE);
        var second =
                source(
                        "second/main.pbs",
                        "import { Alias } from @demo:first; fn f(x: Alias) {}",
                        "PROJECT",
                        "demo",
                        List.of("second"),
                        FrontendSourceRole.SOURCE);
        var secondBarrel =
                source(
                        "second/mod.barrel",
                        "pub struct Alias;",
                        "PROJECT",
                        "demo",
                        List.of("second"),
                        FrontendSourceRole.MODULE_SURFACE);
        var third =
                source(
                        "third/main.pbs",
                        "import { Alias as Final } from @demo:second; fn f(x: Final) {}",
                        "PROJECT",
                        "demo",
                        List.of("third"),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                first,
                                List.of(
                                        base,
                                        baseBarrel,
                                        first,
                                        firstBarrel,
                                        second,
                                        secondBarrel,
                                        third),
                                "v1"),
                        text.indexOf("Alias"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, target.status());
        var result =
                provider.analyze(snapshot, target.candidates().getFirst(), "Renamed", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertEquals(6, result.edits().size());
        assertTrue(result.edits().stream().allMatch(e -> e.expectedText().equals("Alias")));
    }

    @Test
    void identifiesAliasFromSurface() {
        identifiesAliasFromSurfaceOrImport(true);
    }

    @Test
    void identifiesAliasFromAliasedImport() {
        identifiesAliasFromSurfaceOrImport(false);
    }

    private void identifiesAliasFromSurfaceOrImport(boolean surface) {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var mid =
                source(
                        "mid/main.pbs",
                        "import { Point as Alias } from @demo:base;",
                        "PROJECT",
                        "demo",
                        List.of("mid"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "mid/mod.barrel",
                        "pub struct Alias;",
                        "PROJECT",
                        "demo",
                        List.of("mid"),
                        FrontendSourceRole.MODULE_SURFACE);
        var client =
                source(
                        "client/main.pbs",
                        "import { Alias as Other } from @demo:mid; fn f(x: Other) {}",
                        "PROJECT",
                        "demo",
                        List.of("client"),
                        FrontendSourceRole.SOURCE);
        var active = surface ? barrel : client;
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                active, List.of(base, baseBarrel, mid, barrel, client), "v1"),
                        active.text().indexOf("Alias"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
        var target = identified.candidates().getFirst();
        assertEquals(mid.path(), target.sourceKey());
        assertEquals(18, target.startUtf16());
        assertEquals(FrontendDeclarationTargetKind.IMPORT, target.kind());
        var result = provider.analyze(snapshot, target, "Renamed", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertEquals(3, result.edits().size(), result.toString());
        assertEquals(
                Set.of(mid.path(), barrel.path(), client.path()),
                result.edits().stream()
                        .map(FrontendCapturedRenameEdit::sourceKey)
                        .collect(Collectors.toSet()));
        assertTrue(result.edits().stream().allMatch(e -> e.expectedText().equals("Alias")));
    }

    @Test
    void doesNotIdentifyBarrelParameterAsExportedAlias() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var mid =
                source(
                        "mid/main.pbs",
                        "import { Point as Alias } from @demo:base; fn show(Alias: int) {}",
                        "PROJECT",
                        "demo",
                        List.of("mid"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "mid/mod.barrel",
                        "pub struct Alias; pub fn show(Alias: int);",
                        "PROJECT",
                        "demo",
                        List.of("mid"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                barrel, List.of(base, baseBarrel, mid, barrel), "v1"),
                        barrel.text().lastIndexOf("Alias"),
                        true);
        var identified = new PbsFrontendRenameProvider().identify(snapshot, () -> false);
        assertTrue(
                identified.candidates().stream()
                        .noneMatch(t -> t.sourceKey().equals(mid.path()) && t.startUtf16() == 18),
                identified.toString());
        assertNotEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
    }

    @Test
    void renamesTypeInBarrelFunctionSignature() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point(); fn show(p: Point) {}",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point; pub fn show(p: Point);",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(base, List.of(base, barrel), "v1"),
                        base.text().indexOf("Point"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, target.status());
        var result =
                provider.analyze(snapshot, target.candidates().getFirst(), "Location", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertEquals(4, result.edits().size());
        assertTrue(
                result.edits().stream()
                        .anyMatch(e ->
                                e.sourceKey().equals(barrel.path())
                                        && e.startUtf16() == barrel.text().lastIndexOf("Point")));
    }

    @Test
    void identifiesReexportedAliasFromDownstreamUse() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var first =
                source(
                        "first/main.pbs",
                        "import { Point as Alias } from @demo:base;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.SOURCE);
        var firstBarrel =
                source(
                        "first/mod.barrel",
                        "pub struct Alias;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.MODULE_SURFACE);
        var client =
                source(
                        "client/main.pbs",
                        "import { Alias } from @demo:first; fn f(x: Alias) {}",
                        "PROJECT",
                        "demo",
                        List.of("client"),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                client,
                                List.of(base, baseBarrel, first, firstBarrel, client),
                                "v1"),
                        client.text().lastIndexOf("Alias"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var identified = provider.identify(snapshot, () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, identified.status(), identified.toString());
        var target = identified.candidates().getFirst();
        assertEquals(first.path(), target.sourceKey());
        assertEquals(FrontendDeclarationTargetKind.IMPORT, target.kind());
        var result = provider.analyze(snapshot, target, "Renamed", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertTrue(
                result.edits().stream()
                        .anyMatch(e ->
                                e.sourceKey().equals(client.path())
                                        && e.startUtf16() == client.text().lastIndexOf("Alias")));
    }

    @Test
    void renamesPrivateTypeInExportedFunctionSignature() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point(); fn show(p: Point) {}",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "base/mod.barrel",
                        "pub fn show(p: Point);",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(base, List.of(base, barrel), "v1"),
                        base.text().indexOf("Point"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false);
        var result =
                provider.analyze(snapshot, target.candidates().getFirst(), "Location", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertEquals(3, result.edits().size());
        assertTrue(result.edits().stream().anyMatch(e -> e.sourceKey().equals(barrel.path())));
    }

    @Test
    void renamesImportedTypeInBarrelFunctionSignature() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var client =
                source(
                        "client/main.pbs",
                        "import { Point } from @demo:base; fn show(p: Point) {}",
                        "PROJECT",
                        "demo",
                        List.of("client"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "client/mod.barrel",
                        "pub fn show(p: Point);",
                        "PROJECT",
                        "demo",
                        List.of("client"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                base, List.of(base, baseBarrel, client, barrel), "v1"),
                        base.text().indexOf("Point"),
                        true);
        var provider = new PbsFrontendRenameProvider();
        var target = provider.identify(snapshot, () -> false);
        var result =
                provider.analyze(snapshot, target.candidates().getFirst(), "Location", () -> false);
        assertEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
        assertEquals(5, result.edits().size());
        assertTrue(result.edits().stream().anyMatch(e -> e.sourceKey().equals(barrel.path())));
    }

    @Test
    void refusesAmbiguousPhysicalAlias() {
        var base =
                source(
                        "base/main.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub struct Point;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var first =
                source(
                        "first/a.pbs",
                        "import { Point as Alias } from @demo:base;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.SOURCE);
        var other =
                source(
                        "first/b.pbs",
                        "import { Point as Alias } from @demo:base;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "first/mod.barrel",
                        "pub struct Alias;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.MODULE_SURFACE);
        var client =
                source(
                        "client/main.pbs",
                        "import { Alias } from @demo:first; fn f(x: Alias) {}",
                        "PROJECT",
                        "demo",
                        List.of("client"),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(
                                client,
                                List.of(base, baseBarrel, first, other, barrel, client),
                                "v1"),
                        client.text().lastIndexOf("Alias"),
                        true);
        var result = new PbsFrontendRenameProvider().identify(snapshot, () -> false);
        assertNotEquals(FrontendRenameStatus.COMPLETE, result.status(), result.toString());
    }
}
