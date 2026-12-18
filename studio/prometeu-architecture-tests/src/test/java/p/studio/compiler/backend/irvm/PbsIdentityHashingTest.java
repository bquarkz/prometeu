package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsIdentityHashingTest {
    static String sdk() throws Exception {
        try (var stream =
                PbsIdentityHashingTest.class.getResourceAsStream(
                        "/game/stdlib/1/sdk/hash/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void invalidReferenceSourcesAndProjectAttributesReject() throws Exception {
        for (var argument : new String[] {"int", "str", "optional int", "(x:int,y:int)"}) {
            var diagnostics = DiagnosticSink.empty();
            String value =
                    switch (argument) {
                        case "int" -> "1";
                        case "str" -> "\"x\"";
                        case "optional int" -> "none";
                        default -> "(x:1,y:2)";
                    };
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            sdk()
                                    + "fn probe()->long {return referenceHash<"
                                    + argument
                                    + ">("
                                    + value
                                    + ");}",
                            diagnostics,
                            SourceKind.SDK_INTERFACE);
            assertTrue(
                    diagnostics.stream()
                            .anyMatch(d -> d.getCode().equals("E_SEM_IDENTITY_REFERENCE_TYPE")),
                    argument
                            + ": "
                            + diagnostics.stream()
                                    .map(d -> d.getCode() + ":" + d.getMessage())
                                    .toList());
        }
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "[IdentityPrimitive(name=\"referenceHash\")] fn counterfeit<T>(x:T)->long{return 0;}",
                        diagnostics);
        assertTrue(diagnostics.hasErrors());
    }
}
