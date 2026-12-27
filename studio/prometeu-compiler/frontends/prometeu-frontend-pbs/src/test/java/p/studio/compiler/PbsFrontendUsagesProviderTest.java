package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsFrontendUsagesProviderTest {
    private FrontendSourceDocument source(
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
    void findsUseOfSdkDeclarationThroughAliasInUnsavedSource() {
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
        var stale =
                source(
                        "main.pbs",
                        "fn old() {}",
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var otherLanguage =
                new FrontendSourceDocument(
                        Path.of("other/module.surface"),
                        "!",
                        "PROJECT",
                        "Other module",
                        "other",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendHighlightSnapshot(
                        live, List.of(stale, sdk, barrel, otherLanguage), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, text.lastIndexOf("Tint"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, result.status());
        int aliasUse = text.lastIndexOf("Tint");
        assertEquals(
                new FrontendUsageLocation(live.path(), aliasUse, aliasUse + "Tint".length()),
                result.origin().orElseThrow());
        assertEquals(sdk.path(), result.declarations().getFirst().sourceKey());
        assertTrue(
                result.usages().stream().anyMatch(u -> u.startUtf16() == text.lastIndexOf("Tint")));
    }

    @Test
    void localDeclarationAndUseShareIdentityWithoutIncludingShadow() {
        var text = "fn f(x: int) { let y = x; } fn g(x: int) { let z = x; }";
        var doc =
                source("local.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var provider = new PbsFrontendUsagesProvider();
        var declaration =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("x:"), true),
                        Optional.empty(),
                        () -> false);
        var use =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("= x") + 2, true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, declaration.status());
        assertEquals(declaration.declarations(), use.declarations());
        assertEquals(
                List.of(
                        new FrontendUsageLocation(
                                doc.path(), text.indexOf("= x") + 2, text.indexOf("= x") + 3)),
                declaration.usages());
    }

    @Test
    void barrelSearchIsExplicitlyPartial() {
        var text = "pub struct Color;";
        var doc =
                source(
                        "mod.barrel",
                        text,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, text.indexOf("Color"), true),
                                Optional.empty(),
                                () -> false);
        assertTrue(
                result.status() == FrontendUsagesStatus.PARTIAL
                        || result.status() == FrontendUsagesStatus.NO_SYMBOL);
    }

    @Test
    void sdkImportAndAliasAreResolvedConservatively() {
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
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc, sdk, barrel), "v1");
        var provider = new PbsFrontendUsagesProvider();
        var use =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.lastIndexOf("Tint"), true),
                        Optional.empty(),
                        () -> false);
        for (int offset : List.of(text.indexOf("Color"), text.indexOf("Tint"))) {
            var actual =
                    provider.search(
                            new FrontendDeclarationSnapshot(snapshot, offset, true),
                            Optional.empty(),
                            () -> false);
            assertEquals(use.declarations(), actual.declarations(), actual.toString());
        }
    }

    @Test
    void barrelItemFindsOriginalDeclarationAndProjectReferences() {
        var implementation =
                source(
                        "lib/main.pbs",
                        "declare builtin type Color() {}",
                        "CORE",
                        "demo",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                source(
                        "lib/mod.barrel",
                        "pub struct Color;",
                        "PROJECT",
                        "demo",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color as Tint } from @demo:color; fn f(x: Tint) {}";
        var client =
                source("client.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendHighlightSnapshot(
                        barrel, List.of(implementation, barrel, client), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, barrel.text().indexOf("Color"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, result.status(), result.toString());
        int barrelName = barrel.text().indexOf("Color");
        assertEquals(
                new FrontendUsageLocation(barrel.path(), barrelName, barrelName + "Color".length()),
                result.origin().orElseThrow());
        assertEquals(implementation.path(), result.declarations().getFirst().sourceKey());
        assertTrue(result.usages().stream().anyMatch(u -> u.sourceKey().equals(barrel.path())));
        assertTrue(
                result.usages().stream()
                        .anyMatch(u ->
                                u.sourceKey().equals(client.path())
                                        && u.startUtf16() == text.lastIndexOf("Tint")));
    }

    @Test
    void overloadsDoNotMergeDistinctDeclarations() {
        var text =
                "fn helper(value: int) -> int { return value; } fn helper(value: bool) -> bool { return value; } fn f() { let x = helper(true); }";
        var doc =
                source(
                        "overload.pbs",
                        text,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, text.lastIndexOf("helper"), true),
                                Optional.empty(),
                                () -> false);
        assertTrue(
                result.status() == FrontendUsagesStatus.CHOICE_REQUIRED
                        || result.status() == FrontendUsagesStatus.PARTIAL
                        || result.status() == FrontendUsagesStatus.COMPLETE,
                result.toString());
        if (result.status() == FrontendUsagesStatus.CHOICE_REQUIRED)
            assertEquals(2, result.declarations().size());
        if (result.status() == FrontendUsagesStatus.COMPLETE)
            assertEquals(
                    text.indexOf("helper", text.indexOf("helper") + 1),
                    result.declarations().getFirst().startUtf16());
    }

    @Test
    void chainedReexportsResolveToOriginal() {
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
                new FrontendHighlightSnapshot(
                        secondBarrel,
                        List.of(base, baseBarrel, first, firstBarrel, second, secondBarrel),
                        "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, secondBarrel.text().indexOf("Final"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, result.status(), result.toString());
        assertEquals(base.path(), result.declarations().getFirst().sourceKey());
        assertTrue(
                result.usages().stream().anyMatch(u -> u.sourceKey().equals(firstBarrel.path())));
        assertTrue(
                result.usages().stream().anyMatch(u -> u.sourceKey().equals(secondBarrel.path())));
    }

    @Test
    void importPathSegmentsAreNotReferences() {
        var text = "import { Missing } from @demo:color; fn color() {} fn f() { color(); }";
        var doc = source("path.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var provider = new PbsFrontendUsagesProvider();
        var result =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("color()"), true),
                        Optional.empty(),
                        () -> false);
        assertFalse(
                result.usages().stream()
                        .anyMatch(u -> u.startUtf16() == text.indexOf(":color") + 1));
        var path =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf(":color") + 1, true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.NO_SYMBOL, path.status());
    }

    @Test
    void ambiguousBarrelDoesNotInventDeclaration() {
        var first =
                source(
                        "base/a.pbs",
                        "declare struct Point();",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var second =
                source(
                        "base/b.pbs",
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
        var snapshot = new FrontendHighlightSnapshot(barrel, List.of(first, second, barrel), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, barrel.text().indexOf("Point"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.PARTIAL, result.status(), result.toString());
        assertTrue(result.declarations().isEmpty());
    }

    @Test
    void incompleteBarrelBindingPreservesTheConfirmedOrigin() {
        var barrel =
                source(
                        "lib/mod.barrel",
                        "pub struct Missing;",
                        "PROJECT",
                        "demo",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var broken =
                source(
                        "lib/main.pbs",
                        "fn invalid( {",
                        "PROJECT",
                        "demo",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(barrel, List.of(barrel, broken), "v1");
        int start = barrel.text().indexOf("Missing");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(snapshot, start, true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.PARTIAL, result.status());
        assertTrue(result.declarations().isEmpty());
        assertTrue(result.usages().isEmpty());
        assertEquals(
                new FrontendUsageLocation(barrel.path(), start, start + "Missing".length()),
                result.origin().orElseThrow());
    }

    @Test
    void installedModuleDoesNotSupplyNamesToSameNamedProjectBarrel() {
        var installed =
                source(
                        "installed/color/main.pbs",
                        "declare builtin type Color() {} declare struct Shade(value: Color);",
                        "CORE",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var installedBarrel =
                source(
                        "installed/color/mod.barrel",
                        "pub struct Color; pub struct Shade;",
                        "CORE",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var local =
                source(
                        "local/color/main.pbs",
                        "declare struct Color(); fn local(value: Color) {}",
                        "PROJECT",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var localBarrel =
                source(
                        "local/color/mod.barrel",
                        "pub struct Color; pub fn local(Color);",
                        "PROJECT",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        String text = "import { Color } from @core:color; fn run(value: Color) {}";
        var client =
                source("client.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendHighlightSnapshot(
                        client,
                        List.of(client, installed, installedBarrel, local, localBarrel),
                        "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, text.lastIndexOf("Color"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(installed.path(), result.declarations().getFirst().sourceKey());
        assertTrue(
                result.usages().stream()
                        .anyMatch(usage -> usage.sourceKey().equals(client.path())));
        assertTrue(
                result.usages().stream()
                        .noneMatch(usage -> usage.sourceKey().equals(localBarrel.path())));
    }

    @Test
    void unresolvedOverloadedCallMakesSearchPartial() {
        var text =
                "fn val() -> int { return 1; } fn val() -> bool { return true; } fn test() { let x = val(); }";
        var doc =
                source(
                        "ambiguous.pbs",
                        text,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var provider = new PbsFrontendUsagesProvider();
        var call =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.lastIndexOf("val"), true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.CHOICE_REQUIRED, call.status(), call.toString());
        assertEquals(2, call.declarations().size());
        var selected =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.lastIndexOf("val"), true),
                        Optional.of(call.declarations().getFirst()),
                        () -> false);
        assertEquals(FrontendUsagesStatus.PARTIAL, selected.status(), selected.toString());
        var declaration =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("val"), true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.PARTIAL, declaration.status(), declaration.toString());
    }

    @Test
    void unresolvedCallKeepsItsOriginWithoutClaimingAnyDestination() {
        var text = "fn test() { missing(); }";
        var doc = source("main.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        int start = text.indexOf("missing");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(snapshot, start, true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.PARTIAL, result.status());
        assertEquals(
                new FrontendUsageLocation(doc.path(), start, start + "missing".length()),
                result.origin().orElseThrow());
        assertTrue(result.declarations().isEmpty());
        assertTrue(result.usages().isEmpty());
    }

    @Test
    void romDeclarationAndTypeUseResolve() {
        var text = "rom Record { value: int; } fn read(x: Record) {}";
        var doc = source("rom.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var provider = new PbsFrontendUsagesProvider();
        var declaration =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("Record"), true),
                        Optional.empty(),
                        () -> false);
        var use =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.lastIndexOf("Record"), true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, declaration.status(), declaration.toString());
        assertEquals(declaration.declarations(), use.declarations());
        assertTrue(
                declaration.usages().stream()
                        .anyMatch(u -> u.startUtf16() == text.lastIndexOf("Record")));
    }

    @Test
    void unrelatedInvalidModulePreservesConfirmedBarrelResultAsPartial() {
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
        var bad =
                source(
                        "other/main.pbs",
                        "fn broken(",
                        "PROJECT",
                        "demo",
                        List.of("other"),
                        FrontendSourceRole.SOURCE);
        var otherBarrel =
                source(
                        "other/mod.barrel",
                        "pub fn broken();",
                        "PROJECT",
                        "demo",
                        List.of("other"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot =
                new FrontendHighlightSnapshot(
                        barrel, List.of(base, barrel, bad, otherBarrel), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, barrel.text().indexOf("Point"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.PARTIAL, result.status(), result.toString());
        assertEquals(base.path(), result.declarations().getFirst().sourceKey());
        assertTrue(result.usages().stream().anyMatch(u -> u.sourceKey().equals(barrel.path())));
    }

    @Test
    void differentAliasesAcrossFilesFindSameSdkSymbol() {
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
        var firstText = "import { Color as Tint } from @core:color; fn f(x: Tint) {}";
        var secondText = "import { Color as Hue } from @core:color; fn g(x: Hue) {}";
        var first =
                source(
                        "one.pbs",
                        firstText,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var second =
                source(
                        "two.pbs",
                        secondText,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot =
                new FrontendHighlightSnapshot(first, List.of(first, second, sdk, barrel), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, firstText.lastIndexOf("Tint"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, result.status(), result.toString());
        assertTrue(
                result.usages().stream()
                        .anyMatch(u ->
                                u.sourceKey().equals(first.path())
                                        && u.startUtf16() == firstText.lastIndexOf("Tint")));
        assertTrue(
                result.usages().stream()
                        .anyMatch(u ->
                                u.sourceKey().equals(second.path())
                                        && u.startUtf16() == secondText.lastIndexOf("Hue")));
    }

    @Test
    void ambiguousMethodOverloadsOfferChoices() {
        var text =
                "declare struct Probe() { fn value() -> int { return 1; } fn value() -> bool { return true; } } declare global data: Probe = new Probe(); fn f() { let x = data.value(); }";
        var doc =
                source(
                        "methods.pbs",
                        text,
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, text.lastIndexOf("value"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.CHOICE_REQUIRED, result.status(), result.toString());
        assertEquals(2, result.declarations().size());
    }

    @Test
    void liveBarrelOverridesStaleCaptureWhenResolvingDeclaration() {
        var implementation =
                source(
                        "lib/main.pbs",
                        "declare struct Good(); declare struct Evil();",
                        "PROJECT",
                        "demo",
                        List.of("lib"),
                        FrontendSourceRole.SOURCE);
        var live =
                source(
                        "lib/mod.barrel",
                        "pub struct Good;",
                        "PROJECT",
                        "demo",
                        List.of("lib"),
                        FrontendSourceRole.MODULE_SURFACE);
        var stale =
                source(
                        "lib/mod.barrel",
                        "pub struct Evil;",
                        "PROJECT",
                        "demo",
                        List.of("lib"),
                        FrontendSourceRole.MODULE_SURFACE);
        var snapshot = new FrontendHighlightSnapshot(live, List.of(implementation, stale), "v1");
        var result =
                new PbsFrontendUsagesProvider()
                        .search(
                                new FrontendDeclarationSnapshot(
                                        snapshot, live.text().indexOf("Good"), true),
                                Optional.empty(),
                                () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, result.status(), result.toString());
        assertEquals(
                implementation.text().indexOf("Good"),
                result.declarations().getFirst().startUtf16());
    }

    @Test
    void enumMemberDeclarationAndQualifiedUseResolveToSameIdentity() {
        var text =
                "declare enum Mode(Idle, Run); declare enum Other(Idle); fn f() { let x = Mode.Idle; let y = Other.Idle; }";
        var doc =
                source("enums.pbs", text, "PROJECT", "demo", List.of(), FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(doc, List.of(doc), "v1");
        var provider = new PbsFrontendUsagesProvider();
        var declaration =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, text.indexOf("Idle"), true),
                        Optional.empty(),
                        () -> false);
        var useOffset = text.indexOf("Mode.Idle") + "Mode.".length();
        var use =
                provider.search(
                        new FrontendDeclarationSnapshot(snapshot, useOffset, true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, declaration.status(), declaration.toString());
        assertEquals(declaration.declarations(), use.declarations());
        assertEquals(
                List.of(
                        new FrontendUsageLocation(
                                doc.path(), useOffset, useOffset + "Idle".length())),
                declaration.usages());
    }

    @Test
    void enumMembersResolveThroughAliasesAndChainedReexports() {
        var base =
                source(
                        "base/main.pbs",
                        "declare enum Mode(Idle, Run);",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.SOURCE);
        var baseBarrel =
                source(
                        "base/mod.barrel",
                        "pub enum Mode;",
                        "PROJECT",
                        "demo",
                        List.of("base"),
                        FrontendSourceRole.MODULE_SURFACE);
        var first =
                source(
                        "first/main.pbs",
                        "import { Mode as Alias } from @demo:base;",
                        "PROJECT",
                        "demo",
                        List.of("first"),
                        FrontendSourceRole.SOURCE);
        var firstBarrel =
                source(
                        "first/mod.barrel",
                        "pub enum Alias;",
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
                        "pub enum Final;",
                        "PROJECT",
                        "demo",
                        List.of("second"),
                        FrontendSourceRole.MODULE_SURFACE);
        var directText = "import { Mode as Local } from @demo:base; fn f() { let x = Local.Idle; }";
        var indirectText =
                "import { Final as Local } from @demo:second; fn g() { let x = Local.Idle; }";
        var direct =
                source(
                        "direct.pbs",
                        directText,
                        "PROJECT",
                        "demo",
                        List.of("client1"),
                        FrontendSourceRole.SOURCE);
        var indirect =
                source(
                        "indirect.pbs",
                        indirectText,
                        "PROJECT",
                        "demo",
                        List.of("client2"),
                        FrontendSourceRole.SOURCE);
        var all =
                List.of(
                        base,
                        baseBarrel,
                        first,
                        firstBarrel,
                        second,
                        secondBarrel,
                        direct,
                        indirect);
        var provider = new PbsFrontendUsagesProvider();
        var result =
                provider.search(
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(base, all, "v1"),
                                base.text().indexOf("Idle"),
                                true),
                        Optional.empty(),
                        () -> false);
        assertEquals(FrontendUsagesStatus.COMPLETE, result.status(), result.toString());
        assertTrue(
                result.usages().stream()
                        .anyMatch(u ->
                                u.sourceKey().equals(direct.path())
                                        && u.startUtf16() == directText.lastIndexOf("Idle")));
        assertTrue(
                result.usages().stream()
                        .anyMatch(u ->
                                u.sourceKey().equals(indirect.path())
                                        && u.startUtf16() == indirectText.lastIndexOf("Idle")));
        for (var doc : List.of(direct, indirect)) {
            var use =
                    provider.search(
                            new FrontendDeclarationSnapshot(
                                    new FrontendHighlightSnapshot(doc, all, "v1"),
                                    doc.text().lastIndexOf("Idle"),
                                    true),
                            Optional.empty(),
                            () -> false);
            assertEquals(result.declarations(), use.declarations(), use.toString());
        }
    }
}
