package p.studio.compiler.backend.irvm;

import java.nio.file.Files;
import java.nio.file.Path;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;
import p.studio.compiler.backend.bytecode.BytecodeEmitter;
import p.studio.compiler.backend.bytecode.BytecodePreloadVerifierService;

/** Uses the existing compiler with an explicit FRAME_SYNC fixture hook. */
public class CompileFixture {
    public static void main(String[] args) throws Exception {
        var source = Files.readString(Path.of(args[0]));
        var diagnostics = DiagnosticSink.empty();
        var fileId = new FileId(0);
        var ast = p.studio.compiler.pbs.parser.PbsParser.parse(p.studio.compiler.pbs.lexer.PbsLexer.lex(source,fileId,diagnostics),fileId,diagnostics,p.studio.compiler.pbs.parser.PbsParser.ParseMode.INTERFACE_MODULE);
        var file = new PbsFrontendCompiler().compileParsedFile(fileId,ast,diagnostics,SourceKind.SDK_INTERFACE,
                new ModuleId(0),ReadOnlyList.empty(),p.studio.compiler.messages.HostAdmissionContext.permissiveDefault(),p.studio.compiler.messages.FESurfaceContext.empty(),new p.studio.compiler.source.tables.NameTable());
        if (diagnostics.hasErrors()) throw new IllegalStateException(diagnostics.stream().map(d -> d.getCode()+":"+d.getMessage()).toList().toString());
        var backend = IRBackend.builder().entryPointCallableName("main").entryPointModuleId(new ModuleId(0))
                .executableFunctions(file.executableFunctions()).globals(file.globals()).registry(file.registry())
                .intrinsicPool(file.intrinsicPool()).callableSignatures(file.callableSignatures()).build();
        var module = new BytecodeEmitter().emit(new LowerToIRVMService().lower(backend).coherentEmissionPlan());
        var synced = PbsStructuredValuesTest.withTestSafepoint(module);
        new BytecodePreloadVerifierService().verify(synced);
        Files.write(Path.of(args[1], "resident.pbx"), synced.serialize());
    }
}
