package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

class PbsRuntimeRandomTest {
    static String sdk() throws Exception {
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/game/stdlib/1/sdk/random/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static void compile(String name, String source) throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var sdkId = new FileId(1);
        var fileId = new FileId(0);
        var names = new NameTable();
        var modules =
                ReadOnlyList.from(
                        new ModuleReference("test", ReadOnlyList.from("client")),
                        new ModuleReference("sdk", ReadOnlyList.from("random")));
        var sdkAst =
                PbsParser.parse(
                        PbsLexer.lex(sdk(), sdkId, diagnostics),
                        sdkId,
                        diagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        var provider =
                new PbsFrontendCompiler()
                        .compileParsedFile(
                                sdkId,
                                sdkAst,
                                diagnostics,
                                SourceKind.SDK_INTERFACE,
                                new ModuleId(1),
                                modules,
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                names);
        var imported = new ArrayList<PbsFrontendCompiler.ImportedCallableSurface>();
        for (var signature : provider.callableSignatures()) {
            var executable =
                    provider.executableFunctions().stream()
                            .filter(f -> f.callableName().equals(signature.callableName()))
                            .findFirst()
                            .orElseThrow();
            var method =
                    signature
                            .callableName()
                            .substring(signature.callableName().lastIndexOf('.') + 1);
            String type =
                    switch (method) {
                        case "new" -> "Random";
                        case "nextf" -> "float";
                        case "$instance" -> "random";
                        default -> "long";
                    };
            imported.add(
                    new PbsFrontendCompiler.ImportedCallableSurface(
                            new ModuleId(1),
                            signature.callableName(),
                            signature.arity(),
                            executable.returnSlots(),
                            PbsAst.ReturnKind.PLAIN,
                            PbsAst.TypeRef.simple(type, sdkAst.span()),
                            signature.typeShape()));
        }
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, fileId, diagnostics),
                        fileId,
                        diagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        var file =
                new PbsFrontendCompiler()
                        .compileParsedFile(
                                fileId,
                                ast,
                                diagnostics,
                                SourceKind.PROJECT,
                                new ModuleId(0),
                                modules,
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                names,
                                sdkAst.topDecls(),
                                ReadOnlyList.wrap(imported),
                                ReadOnlyList.empty(),
                                provider.reservedMetadata(),
                                Map.of());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        name
                                + ": "
                                + diagnostics.stream()
                                        .map(d -> d.getCode() + ":" + d.getMessage())
                                        .toList());
    }

    @Test
    void incompatibleSourceCannotConstructOrAdaptRandom() throws Exception {
        for (var body :
                new String[] {
                    "new Random();",
                    "random.new(true);",
                    "let seed: int = 42; random.new(seed);",
                    "random.next(42);",
                    "random.nextf(1.0);",
                    "let rng = random.new(42 as long); random.range(rng, true, 2 as long);"
                }) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            sdk() + "declare service Probe { fn main() { " + body + " } }",
                            diagnostics,
                            SourceKind.SDK_INTERFACE);
            assertTrue(diagnostics.hasErrors(), body);
        }
    }

    @Test
    void opaqueValuesRejectFieldsAndStructuralAdaptation() throws Exception {
        for (var source :
                new String[] {
                    "declare service Probe { fn main() -> long { let rng = random.new(42 as long); return rng.state; } }",
                    "declare struct Box(pub n: long); declare service Probe { fn main() -> Box { return random.new(42 as long); } }",
                    "declare contract Draw { fn draw() -> long; } declare service Probe { fn main() -> Draw { return random.new(42 as long); } }",
                    "declare contract Draw { fn draw() -> long; } declare service Probe { fn main() -> Draw { let rng = random.new(42 as long); return rng as Draw; } }"
                }) {
            var failure =
                    assertThrows(
                            AssertionFailedError.class, () -> compile("invalid", source), source);
            assertTrue(failure.getMessage().contains("E_SEM_"), failure.getMessage());
        }
    }
}
