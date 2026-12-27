package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsRuntimeMathTest {
    static String sdk() throws Exception {
        var result = new StringBuilder();
        for (var name : new String[] {"math", "mathf"}) {
            try (var stream =
                    PbsFrontendCompiler.class.getResourceAsStream(
                            "/game/stdlib/1/sdk/" + name + "/main.pbs")) {
                assertNotNull(stream);
                result.append(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return result.toString();
    }

    @Test
    void vec2BuiltinMethodsAreAvailable() throws Exception {
        String core;
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/game/stdlib/1/core/math/main.pbs")) {
            assertNotNull(stream);
            core = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (var body : new String[] {"return a.dot(b);", "return a.length();"}) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            core
                                    + "\ndeclare service Probe { fn test(a: Vec2, b: Vec2) -> float { "
                                    + body
                                    + " } }",
                            diagnostics,
                            SourceKind.SDK_INTERFACE);
            assertFalse(diagnostics.hasErrors(), body + ": " + diagnostics);
        }
    }

    @Test
    void invalidMembersAndMixedCarriersReject() throws Exception {
        for (var body :
                new String[] {
                    "return math.min(1, 2 as long);",
                    "return mathf.sin(1);",
                    "mathf.pi = 3.0; return 0;"
                }) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            sdk() + "declare service Probe { fn main() -> int { " + body + " } }",
                            diagnostics,
                            SourceKind.SDK_INTERFACE);
            assertTrue(diagnostics.hasErrors(), body);
        }
    }
}
