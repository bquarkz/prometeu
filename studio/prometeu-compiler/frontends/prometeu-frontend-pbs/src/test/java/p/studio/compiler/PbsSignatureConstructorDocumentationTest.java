package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsSignatureConstructorDocumentationTest {
    @Test
    void constructorCarriesStructDocumentation() {
        var text =
                "[Doc(markdown = \"\"\"Position in the world.\"\"\")] declare struct Position() {} fn main() { new Position(); }";
        var source =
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
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(source, List.of(source), "test"),
                        text.lastIndexOf("Position(") + "Position(".length(),
                        true);
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(snapshot, FrontendSignatureHelpReason.EXPLICIT, () -> false);
        assertEquals("Position in the world.", result.signatures().getFirst().documentation());
    }

    @Test
    void preservesResourceIdentityFromConfirmedFunctionDeclaration() {
        var text = "[Doc(code=\"manual.key\")] fn run() {} fn main() { run(); }";
        var source =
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
        var snapshot =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(source, List.of(source), "test"),
                        text.lastIndexOf("run(") + 4,
                        true);
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(snapshot, FrontendSignatureHelpReason.EXPLICIT, () -> false);
        var resource = result.signatures().getFirst().resource().orElseThrow();
        assertEquals("manual.key", resource.key());
        assertEquals("demo", resource.moduleProject());
        assertEquals(source.path(), resource.sourcePath());
    }
}
