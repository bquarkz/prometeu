package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import static org.junit.jupiter.api.Assertions.*;

class PbsRuntimeRandomTest {
    static String sdk() throws Exception {
        try (var stream = PbsFrontendCompiler.class.getResourceAsStream("/game/stdlib/1/sdk/random/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    static void compile(String name, String source) throws Exception {
        var diagnostics = p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
        var sdkId = new p.studio.compiler.source.identifiers.FileId(1);
        var fileId = new p.studio.compiler.source.identifiers.FileId(0);
        var names = new p.studio.compiler.source.tables.NameTable();
        var modules = p.studio.utilities.structures.ReadOnlyList.from(
            new p.studio.compiler.source.tables.ModuleReference("test",p.studio.utilities.structures.ReadOnlyList.from("client")),
            new p.studio.compiler.source.tables.ModuleReference("sdk",p.studio.utilities.structures.ReadOnlyList.from("random")));
        var sdkAst = p.studio.compiler.pbs.parser.PbsParser.parse(p.studio.compiler.pbs.lexer.PbsLexer.lex(sdk(),sdkId,diagnostics), sdkId,diagnostics,p.studio.compiler.pbs.parser.PbsParser.ParseMode.INTERFACE_MODULE);
        var provider = new PbsFrontendCompiler().compileParsedFile(sdkId,sdkAst,diagnostics,p.studio.compiler.models.SourceKind.SDK_INTERFACE,
                new p.studio.compiler.source.identifiers.ModuleId(1),modules,
                p.studio.compiler.messages.HostAdmissionContext.permissiveDefault(),p.studio.compiler.messages.FESurfaceContext.empty(),names);
        var imported = new java.util.ArrayList<PbsFrontendCompiler.ImportedCallableSurface>();
        for (var signature : provider.callableSignatures()) {
            var executable = provider.executableFunctions().stream().filter(f -> f.callableName().equals(signature.callableName())).findFirst().orElseThrow();
            var method = signature.callableName().substring(signature.callableName().lastIndexOf('.')+1);
            String type = switch(method) { case "new" -> "Random"; case "nextf" -> "float"; case "$instance" -> "random"; default -> "long"; };
            imported.add(new PbsFrontendCompiler.ImportedCallableSurface(new p.studio.compiler.source.identifiers.ModuleId(1), signature.callableName(), signature.arity(), executable.returnSlots(),
                p.studio.compiler.pbs.ast.PbsAst.ReturnKind.PLAIN, p.studio.compiler.pbs.ast.PbsAst.TypeRef.simple(type,sdkAst.span()),signature.typeShape()));
        }
        var ast = p.studio.compiler.pbs.parser.PbsParser.parse(p.studio.compiler.pbs.lexer.PbsLexer.lex(source,fileId,diagnostics),fileId,diagnostics,p.studio.compiler.pbs.parser.PbsParser.ParseMode.INTERFACE_MODULE);
        var file = new PbsFrontendCompiler().compileParsedFile(fileId,ast,diagnostics,p.studio.compiler.models.SourceKind.PROJECT,
                new p.studio.compiler.source.identifiers.ModuleId(0),modules,
                p.studio.compiler.messages.HostAdmissionContext.permissiveDefault(),p.studio.compiler.messages.FESurfaceContext.empty(),names,
                sdkAst.topDecls(),p.studio.utilities.structures.ReadOnlyList.wrap(imported),p.studio.utilities.structures.ReadOnlyList.empty(),provider.reservedMetadata(),java.util.Map.of());
        assertFalse(diagnostics.hasErrors(), () -> name+": "+diagnostics.stream().map(d->d.getCode()+":"+d.getMessage()).toList());
    }

    @Test void incompatibleSourceCannotConstructOrAdaptRandom() throws Exception {
        for (var body : new String[]{"new Random();", "random.new(true);", "let seed: int = 42; random.new(seed);",
                "random.next(42);", "random.nextf(1.0);", "let rng = random.new(42 as long); random.range(rng, true, 2 as long);"}) {
            var diagnostics = p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
            new PbsFrontendCompiler().compileFile(new p.studio.compiler.source.identifiers.FileId(0),
                    sdk()+"declare service Probe { fn main() { "+body+" } }", diagnostics, p.studio.compiler.models.SourceKind.SDK_INTERFACE);
            assertTrue(diagnostics.hasErrors(), body);
        }
    }

    @Test void opaqueValuesRejectFieldsAndStructuralAdaptation() throws Exception {
        for (var source : new String[]{
            "declare service Probe { fn main() -> long { let rng = random.new(42 as long); return rng.state; } }",
            "declare struct Box(pub n: long); declare service Probe { fn main() -> Box { return random.new(42 as long); } }",
            "declare contract Draw { fn draw() -> long; } declare service Probe { fn main() -> Draw { return random.new(42 as long); } }",
            "declare contract Draw { fn draw() -> long; } declare service Probe { fn main() -> Draw { let rng = random.new(42 as long); return rng as Draw; } }"}) {
            var failure = assertThrows(org.opentest4j.AssertionFailedError.class, () -> compile("invalid", source), source);
            assertTrue(failure.getMessage().contains("E_SEM_"), failure.getMessage());
        }
    }
}
