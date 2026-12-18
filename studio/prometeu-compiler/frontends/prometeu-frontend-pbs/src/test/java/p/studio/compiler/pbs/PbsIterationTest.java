package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsIterationTest {
    @Test
    void incompleteIterationProducesADiagnostic() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "fn main() { let values = new array<int>(2); iterate values using }",
                        diagnostics);
        assertTrue(diagnostics.hasErrors());
    }

    @Test
    void iteratesPresentArrayElements() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        """
                        fn main() -> int {
                            let numbers = new array<int>(3);
                            numbers[0] = 4;
                            numbers[2] = 7;
                            let total = 0;
                            iterate numbers using number { total = total + number; }
                            return total;
                        }
                        """,
                        diagnostics);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void permitsNestedLoopsAndArrayWrites() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        """
                        fn main() {
                            let values = new array<int>(2);
                            iterate values using first {
                                values[1] = first;
                                iterate values using second {
                                    if second == 0 { continue; }
                                    break;
                                }
                            }
                        }
                        """,
                        diagnostics);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }
}
