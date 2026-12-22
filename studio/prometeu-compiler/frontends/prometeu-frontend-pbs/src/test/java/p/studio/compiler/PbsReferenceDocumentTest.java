package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsReferenceDocumentTest {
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
    void buildingContextHonoursCancellation() {
        var live =
                source(
                        "main.pbs",
                        "fn main() {}",
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(live, List.of(live), "v1");
        assertThrows(
                CancellationException.class,
                () ->
                        PbsReferenceDocument.create(
                                snapshot,
                                live,
                                () -> {
                                    throw new CancellationException();
                                }));
    }

    @Test
    void marksInvalidSourceAsIncomplete() {
        var live =
                source(
                        "main.pbs",
                        "fn broken( {",
                        "PROJECT",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(live, List.of(live), "v1");
        assertTrue(PbsReferenceDocument.create(snapshot, live, () -> {}).syntaxIncomplete());
    }

    @Test
    void aliasInUnsavedDocumentResolvesToSameSdkDeclaration() {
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
        var snapshot = new FrontendHighlightSnapshot(live, List.of(stale, sdk, barrel), "v1");
        var caller = PbsReferenceDocument.create(snapshot, live, () -> {});
        var declaration = PbsReferenceDocument.create(snapshot, sdk, () -> {});
        var usageSpans = caller.definitions().apply(text.lastIndexOf("Tint"));
        var declarationSpans = declaration.definitions().apply(sdk.text().indexOf("Color"));
        assertEquals(1, usageSpans.size());
        assertEquals(1, declarationSpans.size());
        assertEquals(
                PbsReferenceIdentity.of(declaration, declarationSpans.getFirst().span()),
                PbsReferenceIdentity.of(caller, usageSpans.getFirst().span()));
    }
}
