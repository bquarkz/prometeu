package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.models.registry.IRRegistry;
import java.util.LinkedHashMap;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

/** Production producers; results are independently checked by the native verifier. */
class PbsResultTest {
    @Test void resultFunctionsCannotBecomePlainFunctionValues() {
        for(String value:new String[]{"let f:Fn()->int=fallible;","let f=fallible;"}){
            var diagnostics=p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
            assertDoesNotThrow(()->new p.studio.compiler.pbs.PbsFrontendCompiler().compileFile(new p.studio.compiler.source.identifiers.FileId(0),
                    "declare error E {bad;} fn fallible()->result<E> int {return err(E.bad);} fn check(){"+value+"}",diagnostics));
            assertTrue(diagnostics.hasErrors(),value);
        }
    }
}
