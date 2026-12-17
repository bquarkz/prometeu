package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.models.SourceKind;
import java.nio.file.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.utilities.structures.ReadOnlyList;
import p.studio.compiler.source.identifiers.ModuleId;
import static org.junit.jupiter.api.Assertions.*;

class PbsStructuredValuesTest {
    @Test void invalidArraySurfacesAreRejected() {
        for(var body : new String[] {
            "let values = new array<>(3);",
            "let values = new array<Missing>(3);",
            "let values = new array<optional int>(3);",
            "let values = new array<void>(3);",
            "let values: array<int> = new array<bool>(3);",
            "let values: array int = new array(3);", // removed syntax
            "let values: array<int>[2] = new array(3);", // removed depth notation
            "let values = [1, 2];", "let values = [];", "let values = new array(3);",
            "let values: array<(optional int)> = new array(3);",
            "let values: array[2147483647] int = new array(3);", "let values: array[0] int = new array(3);", "let values: array[-1] int = new array(3);",
            "let values: array<int> = new array(3); let x = values[true];",
            "let values: array<int> = new array(3); values[0] = true;",
            "if let value = 42 { let x = value; }",
            "let value: optional int = some(1); if let found = value {} let bad = found;",
            "let value: optional int = some(1); if let found = value {} else { let bad = found; }",
            "let values: array<int> = new array(3); let wrong: array<bool> = values;"
        }) {
            var diagnostics=DiagnosticSink.empty();
            new PbsFrontendCompiler().compileFile(new FileId(0),"fn main() { "+body+" }",diagnostics);
            assertTrue(diagnostics.hasErrors(), body);
        }
    }
}
