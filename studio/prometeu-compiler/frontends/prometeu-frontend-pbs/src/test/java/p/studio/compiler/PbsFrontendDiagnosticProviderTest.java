package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.services.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

class PbsFrontendDiagnosticProviderTest {
    private FrontendDiagnosticSnapshot snapshot(String text) {
        var doc =
                new FrontendSourceDocument(
                        Path.of("sample.pbs"),
                        text,
                        "PROJECT",
                        "sample.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        return new FrontendDiagnosticSnapshot(doc, List.of(doc), "identity", false);
    }

    @Test
    void syntaxErrorsAreReportedAsPartial() {
        var result =
                new PbsFrontendDiagnosticProvider().analyze(snapshot("fn broken("), () -> false);
        assertEquals(FrontendDiagnosticStatus.PARTIAL, result.status());
        assertFalse(result.diagnostics().isEmpty());
        assertEquals(List.of("syntax"), result.completedPhases());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.location().isPresent()));
    }

    @Test
    void cancellationDoesNotPublishPartialResults() {
        var result =
                new PbsFrontendDiagnosticProvider().analyze(snapshot("fn broken("), () -> true);
        assertEquals(FrontendDiagnosticStatus.CANCELLED, result.status());
        assertTrue(result.diagnostics().isEmpty());
    }

    @Test
    void completeContextFindsTypeErrorButIncompleteDoesNotClaimSemantics() {
        var original = snapshot("fn wrong() -> int { return true; }");
        var d = original.document();
        var doc =
                new FrontendSourceDocument(
                        d.path(),
                        d.text(),
                        d.origin(),
                        d.name(),
                        d.languageId(),
                        d.readOnly(),
                        d.context(),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var provider = new PbsFrontendDiagnosticProvider();
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        "pub fn wrong() -> int;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        d.context(),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        var full =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                doc,
                                List.of(doc, barrel),
                                "v1",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(
                full.diagnostics().stream()
                        .anyMatch(x -> x.code().equals("E_SEM_RETURN_TYPE_MISMATCH")));
        var partial =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(doc, List.of(doc), "v1", false),
                        () -> false);
        assertFalse(partial.completedPhases().contains("static-semantics"));
    }

    private FrontendSourceDocument source(
            String path,
            String text,
            String project,
            String module,
            FrontendSourceRole role,
            String origin) {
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
                List.of(module),
                role);
    }

    @Test
    void unresolvedConstructionsHaveOneDiagnosticPerOccurrence() {
        var main =
                source(
                        "main.pbs",
                        "fn run() { let a = new Missing(otherMissing); let b = new Missing(); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var barrel =
                source(
                        "main.barrel",
                        "",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, barrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
        assertEquals(
                2,
                result.diagnostics().stream()
                        .filter(d -> d.code().equals("E_SEM_UNRESOLVED_TYPE"))
                        .count(),
                result.toString());
        assertEquals(
                1,
                result.diagnostics().stream()
                        .filter(d -> d.code().equals("E_SEM_UNKNOWN_NAME"))
                        .count(),
                result.toString());
    }

    @Test
    void addressableIsIntrinsicOnlyInTypePosition() {
        var barrel =
                source(
                        "main.barrel",
                        "",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var provider = new PbsFrontendDiagnosticProvider();
        var valid =
                source(
                        "main.pbs",
                        "fn run(value: Addressable) -> void {}",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var ok =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                valid,
                                List.of(valid, barrel),
                                "v1",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(ok.completedPhases().contains("static-semantics"), ok.toString());
        assertTrue(
                ok.diagnostics().stream().noneMatch(d -> d.severity().equals("Error")),
                ok.toString());
        for (var body : List.of("let x = Addressable;", "let x = new Addressable();")) {
            var invalid =
                    source(
                            "main.pbs",
                            "fn run() -> void { " + body + " }",
                            "app",
                            "main",
                            FrontendSourceRole.SOURCE,
                            "PROJECT");
            var result =
                    provider.analyze(
                            new FrontendDiagnosticSnapshot(
                                    invalid,
                                    List.of(invalid, barrel),
                                    "v2",
                                    true,
                                    Optional.of(FESurfaceContext.empty())),
                            () -> false);
            assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
            assertTrue(
                    result.diagnostics().stream()
                            .anyMatch(d ->
                                    d.code().contains("UNKNOWN")
                                            || d.code().contains("UNRESOLVED")),
                    result.toString());
        }
        var state =
                source(
                        "state.pbs",
                        "declare const CODE: int = 1;",
                        "app",
                        "state",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var stateBarrel =
                source(
                        "state.barrel",
                        "pub const CODE;",
                        "app",
                        "state",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var imported =
                source(
                        "main.pbs",
                        "import { CODE as Addressable } from @app:state; fn run(value: Addressable) -> int { return Addressable; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var importedResult =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                imported,
                                List.of(imported, barrel, state, stateBarrel),
                                "v3",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(
                importedResult.completedPhases().contains("static-semantics"),
                importedResult.toString());
        assertTrue(
                importedResult.diagnostics().stream().noneMatch(d -> d.severity().equals("Error")),
                importedResult.toString());
    }

    @Test
    void handleRejectsDifferentErrorWithSameName() {
        var main =
                source(
                        "main.pbs",
                        "import { source } from @app:a; import { E } from @app:b; fn run() -> result<E> int { handle source() { E.Bad -> E.Bad, }; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var a =
                source(
                        "a.pbs",
                        "declare error E { Bad; } fn source() -> result<E> int { return err(E.Bad); }",
                        "app",
                        "a",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var aBarrel =
                source(
                        "a.barrel",
                        "pub error E; pub fn source() -> result<E> int;",
                        "app",
                        "a",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var b =
                source(
                        "b.pbs",
                        "declare error E { Bad; }",
                        "app",
                        "b",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var bBarrel =
                source(
                        "b.barrel",
                        "pub error E;",
                        "app",
                        "b",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, mainBarrel, a, aBarrel, b, bBarrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d -> d.code().contains("HANDLE_ERROR_MISMATCH")),
                result.toString());
    }

    @Test
    void importedErrorAliasControlsHandlePatterns() {
        var state =
                source(
                        "state.pbs",
                        "declare error InErr { A; } fn source() -> result<InErr> int { return err(InErr.A); }",
                        "app",
                        "state",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var stateBarrel =
                source(
                        "state.barrel",
                        "pub error InErr; pub fn source() -> result<InErr> int;",
                        "app",
                        "state",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var provider = new PbsFrontendDiagnosticProvider();
        var valid =
                source(
                        "main.pbs",
                        "import { source, InErr as Problem } from @app:state; fn run() -> result<Problem> int { handle source() { Problem.A -> Problem.A, }; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var success =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                valid,
                                List.of(valid, mainBarrel, state, stateBarrel),
                                "v1",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(success.completedPhases().contains("static-semantics"), success.toString());
        assertTrue(
                success.diagnostics().stream().noneMatch(d -> d.severity().equals("Error")),
                success.toString());
        var invalid =
                source(
                        "main.pbs",
                        "import { source, InErr as Problem } from @app:state; fn run() -> result<Problem> int { handle source() { InErr.A -> Problem.A, }; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var result =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                invalid,
                                List.of(invalid, mainBarrel, state, stateBarrel),
                                "v2",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d -> d.code().contains("HANDLE_ERROR_MISMATCH")),
                result.toString());
    }

    @Test
    void importedGlobalAliasControlsAssignmentVisibility() {
        var state =
                source(
                        "state.pbs",
                        "declare global SCORE: int = 0;",
                        "app",
                        "state",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var stateBarrel =
                source(
                        "state.barrel",
                        "pub global SCORE;",
                        "app",
                        "state",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "pub fn run();",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var invalid =
                source(
                        "main.pbs",
                        "import { SCORE as Points } from @app:state; fn run() { SCORE = 5; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var provider = new PbsFrontendDiagnosticProvider();
        var result =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                invalid,
                                List.of(invalid, mainBarrel, state, stateBarrel),
                                "v1",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d -> d.code().contains("ASSIGN_TARGET_UNRESOLVED")),
                result.toString());
        var valid =
                source(
                        "main.pbs",
                        "import { SCORE as Points } from @app:state; fn run() { Points = 5; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var success =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                valid,
                                List.of(valid, mainBarrel, state, stateBarrel),
                                "v2",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(success.completedPhases().contains("static-semantics"), success.toString());
        assertTrue(success.diagnostics().isEmpty(), success.toString());
    }

    @Test
    void importedGenericAliasRetainsProviderScope() {
        var main =
                source(
                        "main.pbs",
                        "import { Box as Container, id as identity } from @app:factory; fn run() { let value = new Container<int>(); let number = identity<int>(1); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "pub fn run();",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var provider =
                source(
                        "factory.pbs",
                        "declare struct Box<T>(pub mut value: optional T = none); fn internal() { let value = new Box<int>(); } fn id<T>(value: T) -> T { return value; }",
                        "app",
                        "factory",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var providerBarrel =
                source(
                        "factory.barrel",
                        "pub struct Box<T>; pub fn id<T>(value: T) -> T;",
                        "app",
                        "factory",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, mainBarrel, provider, providerBarrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
        assertTrue(result.diagnostics().isEmpty(), result.toString());
    }

    @Test
    void hostAndEnumAliasesRemainVisible() {
        var main =
                source(
                        "main.pbs",
                        "import { Gfx as Canvas, Shade as Tone } from @sdk:util; fn run() -> int { let tone = Tone.DARK; return Canvas.draw(); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "pub fn run() -> int;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var sdk =
                source(
                        "sdk.pbs",
                        "declare host Gfx { fn draw() -> int; } declare enum Shade(DARK);",
                        "sdk",
                        "util",
                        FrontendSourceRole.SOURCE,
                        "SDK");
        var sdkBarrel =
                source(
                        "sdk.barrel",
                        "pub host Gfx; pub enum Shade;",
                        "sdk",
                        "util",
                        FrontendSourceRole.MODULE_SURFACE,
                        "SDK");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, mainBarrel, sdk, sdkBarrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(result.completedPhases().contains("static-semantics"), result.toString());
        assertTrue(
                result.diagnostics().stream().noneMatch(d -> d.code().equals("E_SEM_UNKNOWN_NAME")),
                result.toString());
    }

    @Test
    void importedConstantAliasDoesNotGrantItsNameAsTransitiveType() {
        var main =
                source(
                        "main.pbs",
                        "import { RED as Color } from @core:color; fn run() -> Color { return Color; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "pub fn run() -> Color;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var core =
                source(
                        "core.pbs",
                        "declare builtin type Color(pub raw: long) {} declare const RED: Color;",
                        "core",
                        "color",
                        FrontendSourceRole.SOURCE,
                        "CORE");
        var coreBarrel =
                source(
                        "core.barrel",
                        "pub struct Color; pub const RED;",
                        "core",
                        "color",
                        FrontendSourceRole.MODULE_SURFACE,
                        "CORE");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, mainBarrel, core, coreBarrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d ->
                                d.code().contains("UNKNOWN") || d.code().contains("UNRESOLVED")),
                result.toString());
        var value =
                source(
                        "main.pbs",
                        "import { RED as Color } from @core:color; fn run() { let x = Color; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var valueBarrel =
                source(
                        "main.barrel",
                        "pub fn run();",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var valueResult =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        value,
                                        List.of(value, valueBarrel, core, coreBarrel),
                                        "v2",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(
                valueResult.completedPhases().contains("static-semantics"), valueResult.toString());
        assertTrue(
                valueResult.diagnostics().stream()
                        .noneMatch(d -> d.code().equals("E_SEM_UNKNOWN_NAME")),
                valueResult.toString());
    }

    @Test
    void importsUseSnapshotAndIncompleteContextSkipsResolution() {
        var main =
                source(
                        "main.pbs",
                        "import { target } from @sdk:util; fn run() -> int { return target(); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var mainBarrel =
                source(
                        "main.barrel",
                        "pub fn run() -> int;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var sdk =
                source(
                        "sdk.pbs",
                        "fn target() -> int { return 1; }",
                        "sdk",
                        "util",
                        FrontendSourceRole.SOURCE,
                        "SDK");
        var sdkBarrel =
                source(
                        "sdk.barrel",
                        "pub fn target() -> int;",
                        "sdk",
                        "util",
                        FrontendSourceRole.MODULE_SURFACE,
                        "SDK");
        var provider = new PbsFrontendDiagnosticProvider();
        var valid =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                main,
                                List.of(main, mainBarrel, sdk, sdkBarrel),
                                "v1",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertEquals(FrontendDiagnosticStatus.COMPLETE, valid.status());
        assertTrue(valid.limitations().isEmpty());
        assertTrue(valid.completedPhases().contains("static-semantics"), valid.toString());
        assertTrue(valid.diagnostics().isEmpty(), valid.toString());
        var incomplete =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                main, List.of(main, mainBarrel), "v2", false),
                        () -> false);
        assertTrue(incomplete.diagnostics().isEmpty(), incomplete.toString());
        assertFalse(incomplete.completedPhases().contains("linking"));
        var absent =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(main, List.of(main, mainBarrel), "v3", true),
                        () -> false);
        assertTrue(
                absent.diagnostics().stream().anyMatch(d -> d.phase().equals("linking")),
                absent.toString());
        var bad =
                source(
                        "main.pbs",
                        "import { target } from @sdk:util; fn run() -> bool { return target(); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var badBarrel =
                source(
                        "main.barrel",
                        "pub fn run() -> bool;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var mismatch =
                provider.analyze(
                        new FrontendDiagnosticSnapshot(
                                bad,
                                List.of(bad, badBarrel, sdk, sdkBarrel),
                                "v4",
                                true,
                                Optional.of(FESurfaceContext.empty())),
                        () -> false);
        assertTrue(
                mismatch.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("E_SEM_RETURN_TYPE_MISMATCH")),
                mismatch.toString());
    }

    @Test
    void unboundTypeDoesNotSuppressIndependentFlowDiagnostics() {
        var source =
                source(
                        "main.pbs",
                        "fn run(x: Missing) -> bool { return 1; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var barrel =
                source(
                        "main.barrel",
                        "pub fn run(x: Missing) -> bool;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        source,
                                        List.of(source, barrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertEquals(FrontendDiagnosticStatus.COMPLETE, result.status(), result.toString());
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("E_SEM_UNRESOLVED_TYPE")),
                result.toString());
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("E_SEM_RETURN_TYPE_MISMATCH")),
                result.toString());
    }

    @Test
    void importedOverloadMustBePubliclyExported() {
        var main =
                source(
                        "main.pbs",
                        "import { pick } from @sdk:util; fn run() -> bool { return pick(true); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var barrel =
                source(
                        "main.barrel",
                        "pub fn run() -> bool;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var sdk =
                source(
                        "sdk.pbs",
                        "fn pick(x: int) -> int { return x; } fn pick(x: bool) -> bool { return x; }",
                        "sdk",
                        "util",
                        FrontendSourceRole.SOURCE,
                        "SDK");
        var sdkBarrel =
                source(
                        "sdk.barrel",
                        "pub fn pick(x: int) -> int;",
                        "sdk",
                        "util",
                        FrontendSourceRole.MODULE_SURFACE,
                        "SDK");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, barrel, sdk, sdkBarrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertTrue(
                result.diagnostics().stream().anyMatch(d -> d.phase().equals("static-semantics")),
                result.toString());
    }

    @Test
    void relatedOffsetsUseTheRelatedSourceAndPreserveEmptyRanges() {
        var sibling =
                source("sibling.pbs", "😀x", "app", "main", FrontendSourceRole.SOURCE, "PROJECT");
        var range =
                PbsFrontendDiagnosticProvider.location(
                                new Span(new FileId(1), 4, 5), sibling, () -> {})
                        .orElseThrow();
        assertEquals(sibling.path(), range.path());
        assertEquals(2, range.startOffset());
        assertEquals(3, range.endOffset());
        var empty =
                PbsFrontendDiagnosticProvider.location(
                                new Span(new FileId(1), 4, 4), sibling, () -> {})
                        .orElseThrow();
        assertEquals(empty.startOffset(), empty.endOffset());
        assertTrue(
                PbsFrontendDiagnosticProvider.location(Span.none(), sibling, () -> {}).isEmpty());
    }

    @Test
    void absentAssetSurfaceDoesNotProduceAssetResolutionErrors() {
        var doc =
                source(
                        "assets-test.pbs",
                        "fn run() -> int { return assets.graphics.missing; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(doc, List.of(doc), "v1", true),
                                () -> false);
        assertEquals(FrontendDiagnosticStatus.PARTIAL, result.status());
        assertTrue(result.limitations().contains("project-surface-unavailable"));
        assertFalse(result.completedPhases().contains("static-semantics"));
        assertTrue(
                result.diagnostics().stream().noneMatch(d -> d.phase().equals("static-semantics")),
                result.toString());
    }

    @Test
    void cancellationDuringParsingDiscardsWork() {
        var text = "fn f() -> int { return 1; }\n".repeat(200);
        var checks = new AtomicInteger();
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(snapshot(text), () -> checks.incrementAndGet() > 100);
        assertEquals(FrontendDiagnosticStatus.CANCELLED, result.status());
        assertTrue(checks.get() > 100);
        assertTrue(result.diagnostics().isEmpty());
    }

    @Test
    void barrelTargetReportsBrokenExport() {
        var barrel =
                source(
                        "mod.barrel",
                        "pub fn missing() -> int;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var file =
                source(
                        "main.pbs",
                        "fn present() -> int { return 1; }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        barrel, List.of(barrel, file), "v1", true),
                                () -> false);
        assertTrue(
                result.diagnostics().stream().anyMatch(d -> d.phase().equals("linking")),
                result.toString());
    }

    @Test
    void genericProgramUsesPreparedSnapshot() {
        var main =
                source(
                        "generic.pbs",
                        "fn id<T>(v: T) -> T { return v; } fn run() -> int { return id<int>(1); }",
                        "app",
                        "main",
                        FrontendSourceRole.SOURCE,
                        "PROJECT");
        var barrel =
                source(
                        "mod.barrel",
                        "pub fn run() -> int;",
                        "app",
                        "main",
                        FrontendSourceRole.MODULE_SURFACE,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(
                                        main,
                                        List.of(main, barrel),
                                        "v1",
                                        true,
                                        Optional.of(FESurfaceContext.empty())),
                                () -> false);
        assertEquals(FrontendDiagnosticStatus.COMPLETE, result.status(), result.toString());
        assertTrue(result.diagnostics().isEmpty(), result.toString());
    }

    @Test
    void unknownRoleDoesNotAssumeSourceGrammar() {
        var doc =
                source(
                        "mod.barrel",
                        "pub fn exported() -> int;",
                        "app",
                        "main",
                        FrontendSourceRole.UNKNOWN,
                        "PROJECT");
        var result =
                new PbsFrontendDiagnosticProvider()
                        .analyze(
                                new FrontendDiagnosticSnapshot(doc, List.of(doc), "v1", true),
                                () -> false);
        assertEquals(FrontendDiagnosticStatus.PARTIAL, result.status());
        assertTrue(result.limitations().contains("source-role-unknown"));
        assertTrue(result.diagnostics().isEmpty(), result.toString());
        assertEquals(List.of("lexical"), result.completedPhases());
    }
}
