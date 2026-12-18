package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsRuntimeAlignmentTest {
    private static String sdk(String path) throws Exception {
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/game/stdlib/1/" + path + "/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void wrongNumericAndButtonTypesAreRejected() throws Exception {
        for (var expression : new String[] {"1", "1 as long", "true", "Other.A", "\"A\""}) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            sdk("sdk/input")
                                    + "\ndeclare enum Other(A); declare service Probe { fn main() -> bool { return Pad.pressed("
                                    + expression
                                    + "); } }",
                            diagnostics,
                            SourceKind.SDK_INTERFACE);
            assertTrue(diagnostics.hasErrors());
        }
        for (var source :
                new String[] {
                    "fn main() -> long { let x: long = 1; let y: int = 1; return x + y; }",
                    "fn main() -> int { return 2147483648; }",
                    "fn main() -> long { return 9223372036854775808; }"
                }) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
            assertTrue(diagnostics.hasErrors());
        }
    }
}
