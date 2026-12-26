package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendDeclarationStatus;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;

class PbsFrontendDocumentLinksProviderTest {
    @Test
    void linksUseCapturedProjectAndInstalledSurfacesAndUtf16Ranges() {
        var local = surface("closed/mod.barrel", "PROJECT", "demo", "closed", "pub fn f;");
        var sdk = surface("installed/math/mod.barrel", "SDK", "sdk", "math", "\ufeffpub fn sin;");
        var text = "// café 🎲\nimport { f } from @demo:closed;\nimport @sdk:math;";
        var result = resolve(text, local, sdk);

        assertEquals(FrontendDeclarationStatus.FOUND, result.status());
        assertEquals(
                List.of(local.path(), sdk.path()),
                result.links().stream().map(link -> link.target().sourceKey()).toList());
        assertEquals(
                List.of("@demo:closed", "@sdk:math"),
                result.links().stream()
                        .map(link -> text.substring(link.startUtf16(), link.endUtf16()))
                        .toList());
        assertEquals(1, result.links().getLast().target().startUtf16());
    }

    @Test
    void missingAndAmbiguousModulesLeaveOnlyUniquelyConfirmedLinks() {
        var conflicting = surface("dep/mod.barrel", "DEPENDENCY", "lib", "math", "");
        var other = surface("other/mod.barrel", "DEPENDENCY", "lib", "math", "");
        var local = surface("local/mod.barrel", "PROJECT", "demo", "local", "");
        var result =
                resolve(
                        "import @demo:local; import @lib:math; import @sdk:missing;",
                        conflicting,
                        local,
                        other);

        assertEquals(FrontendDeclarationStatus.PARTIAL, result.status());
        assertEquals(
                List.of(local.path()),
                result.links().stream().map(link -> link.target().sourceKey()).toList());
    }

    @Test
    void reservedModulesOnlyResolveToTheirInstalledFamily() {
        var impostor = surface("project/mod.barrel", "PROJECT", "sdk", "math", "");
        var sdk = surface("installed/math/mod.barrel", "SDK", "sdk", "math", "");

        var unavailable = resolve("import @sdk:math;", impostor);
        assertEquals(FrontendDeclarationStatus.PARTIAL, unavailable.status());
        assertTrue(unavailable.links().isEmpty());

        var confirmed = resolve("import @sdk:math;", impostor, sdk);
        assertEquals(FrontendDeclarationStatus.FOUND, confirmed.status());
        assertEquals(sdk.path(), confirmed.links().getFirst().target().sourceKey());
    }

    @Test
    void malformedReferenceDoesNotPublishLinkAndNoImportsIsDefinitivelyEmpty() {
        var local = surface("local/mod.barrel", "PROJECT", "demo", "local", "");
        var malformed = resolve("import demo:local;", local);

        assertEquals(FrontendDeclarationStatus.PARTIAL, malformed.status());
        assertTrue(malformed.links().isEmpty());
        assertEquals(FrontendDeclarationStatus.NO_RESULT, resolve("fn f() {}").status());
    }

    @Test
    void cancellationStopsAnalysis() {
        var doc = document("import @demo:local;");
        assertThrows(
                CancellationException.class,
                () ->
                        new PbsFrontendDocumentLinksProvider()
                                .resolve(
                                        new FrontendHighlightSnapshot(doc, List.of(), "v1"),
                                        () -> true));
    }

    private static FrontendDocumentLinksProvider.Result resolve(
            String text, FrontendSourceDocument... sources) {
        return new PbsFrontendDocumentLinksProvider()
                .resolve(
                        new FrontendHighlightSnapshot(document(text), List.of(sources), "v1"),
                        () -> false);
    }

    private static FrontendSourceDocument document(String text) {
        return source("main.pbs", "PROJECT", "demo", List.of(), text, FrontendSourceRole.SOURCE);
    }

    private static FrontendSourceDocument surface(
            String path, String origin, String project, String module, String text) {
        return source(
                path, origin, project, List.of(module), text, FrontendSourceRole.MODULE_SURFACE);
    }

    private static FrontendSourceDocument source(
            String path,
            String origin,
            String project,
            List<String> module,
            String text,
            FrontendSourceRole role) {
        return new FrontendSourceDocument(
                Path.of(path),
                text,
                origin,
                Path.of(path).getFileName().toString(),
                "pbs",
                !origin.equals("PROJECT"),
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                project,
                module,
                role);
    }
}
