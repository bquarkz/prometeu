package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

/** Production producers; results are independently checked by the native verifier. */
class PbsResultTest {
    @Test
    void resultFunctionsCannotBecomePlainFunctionValues() {
        for (String value : new String[] {"let f:Fn()->int=fallible;", "let f=fallible;"}) {
            var diagnostics = DiagnosticSink.empty();
            assertDoesNotThrow(() ->
                    new PbsFrontendCompiler()
                            .compileFile(
                                    new FileId(0),
                                    "declare error E {bad;} fn fallible()->result<E> int {return err(E.bad);} fn check(){"
                                            + value
                                            + "}",
                                    diagnostics));
            assertTrue(diagnostics.hasErrors(), value);
        }
    }
}
