package p.studio.compiler.backend.registry;

import org.junit.jupiter.api.Test;
import p.studio.compiler.backend.bytecode.*;
import p.studio.compiler.backend.irvm.*;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.*;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.identifiers.*;
import p.studio.utilities.structures.ReadOnlyList;
import java.nio.file.*;
import java.util.ArrayList;
import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;
import static p.studio.compiler.models.registry.IRRegistryInstruction.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

/** A synthetic frontend qualifies generic storage without a language dependency. */
class StoragePublicationPipelineTest {
    private static final TypeRef INTEGER=TypeRef.builtin(0x10),LONG=TypeRef.builtin(0x11),
            BUFFER=new TypeRef("synthetic:buffer"),OWNER=new TypeRef("synthetic:state");
    private final ArrayList<IRBackendExecutableFunction.Instruction> instructions=new ArrayList<>();
    private void literal(IRBackendExecutableFunction.InstructionKind kind,String value) {
        instructions.add(new IRBackendExecutableFunction.Instruction(kind,null,null,null,null,null,value,null,null,null,null));
    }
    private void local(IRBackendExecutableFunction.InstructionKind kind,int index) {
        instructions.add(new IRBackendExecutableFunction.Instruction(kind,null,null,null,null,null,null,null,index,null,null));
    }
    private void typed(IRRegistryInstruction.Kind kind,TypeRef type,int member) {
        instructions.add(new IRBackendExecutableFunction.Instruction(REGISTRY,null,null,null,null,null,null,null,null,null,null,
                new IRRegistryInstruction(kind,type,null,null,member)));
    }
    private void number(long value){literal(PUSH_I64,Long.toString(value));}

    @Test void ordinaryFieldStoresUseNeutralOrdinaryAndOptimizedProducers() throws Exception {
        var registry = new IRRegistry(ReadOnlyList.from(
                new TypeDeclaration(INTEGER,null,new Builtin(0x10)),
                new TypeDeclaration(LONG,null,new Builtin(0x11)),
                new TypeDeclaration(OWNER,"State",new Struct(ReadOnlyList.from(
                        new NamedType(LONG,"generation"),new NamedType(INTEGER,"answer"))))),null);
        typed(STRUCT_NEW,OWNER,0);local(SET_LOCAL,0);
        typed(STRUCT_NEW,OWNER,0);local(SET_LOCAL,1);
        local(GET_LOCAL,0);number(7);typed(STRUCT_SET,OWNER,0);
        local(GET_LOCAL,0);literal(PUSH_I32,"20");typed(STRUCT_SET,OWNER,1);
        local(GET_LOCAL,1);number(9);typed(STRUCT_SET,OWNER,0);
        local(GET_LOCAL,1);literal(PUSH_I32,"42");typed(STRUCT_SET,OWNER,1);
        local(GET_LOCAL,1);typed(STRUCT_GET,OWNER,1);literal(RET,null);
        var function=new IRBackendExecutableFunction(new FileId(0),new ModuleId(0),"main",new CallableId(0),0,0,0,2,1,6,
                ReadOnlyList.wrap(instructions),null,new FunctionMetadata(new Signature(null,ReadOnlyList.from(INTEGER)),null,Role.NONE));
        var backend=IRBackend.builder().entryPointModuleId(new ModuleId(0)).entryPointCallableName("main")
                .registry(registry).executableFunctions(ReadOnlyList.from(function)).build();
        for(boolean optimize:new boolean[]{false,true}) {
            var program=new LowerToIRVMService().lower(backend);
            if(optimize)program=new OptimizeIRVMService().optimize(program);
            var module=new BytecodeEmitter().emit(program.coherentEmissionPlan());
            new BytecodePreloadVerifierService().verify(module);
            var directory=Path.of("build/registry-conformance");Files.createDirectories(directory);
            Files.write(directory.resolve("common-fields"+(optimize?"-optimized":"")+".pbx"),module.serialize());
        }
    }

    @Test void terminalFailureKeepsEarlierStoresAndSourceSpanThroughBothProducerPaths() throws Exception {
        var registry=new IRRegistry(ReadOnlyList.from(
                new TypeDeclaration(INTEGER,null,new Builtin(0x10)),new TypeDeclaration(LONG,null,new Builtin(0x11)),
                new TypeDeclaration(OWNER,"State",new Struct(ReadOnlyList.from(
                        new NamedType(LONG,"generation"),new NamedType(INTEGER,"answer"))))),null);
        typed(STRUCT_NEW,OWNER,0);local(SET_LOCAL,0);
        local(GET_LOCAL,0);literal(PUSH_I32,"20");typed(STRUCT_SET,OWNER,1);
        instructions.add(new IRBackendExecutableFunction.Instruction(TRAP,"",null,null,
                new p.studio.compiler.source.Span(new FileId(0),12,18)));
        var function=new IRBackendExecutableFunction(new FileId(0),new ModuleId(0),"main",new CallableId(0),0,18,0,1,1,2,
                ReadOnlyList.wrap(instructions),null,new FunctionMetadata(new Signature(null,ReadOnlyList.from(INTEGER)),null,Role.NONE));
        var backend=IRBackend.builder().entryPointModuleId(new ModuleId(0)).entryPointCallableName("main")
                .registry(registry).executableFunctions(ReadOnlyList.from(function)).build();
        for(boolean optimize:new boolean[]{false,true}) {
            var program=new LowerToIRVMService().lower(backend);
            if(optimize)program=new OptimizeIRVMService().optimize(program);
            assertTrue(program.module().functions().getFirst().instructions().getLast().op().terminator());
            var module=new BytecodeEmitter().emit(program.coherentEmissionPlan());
            new BytecodePreloadVerifierService().verify(module);
            assertTrue(module.debugInfo().pcToSpan().stream().anyMatch(s->s.span().start()==12&&s.span().end()==18));
            var directory=Path.of("build/registry-conformance");Files.createDirectories(directory);
            Files.write(directory.resolve("common-partial-fault"+(optimize?"-optimized":"")+".pbx"),module.serialize());
        }
    }

    @Test void typedCopyAndOrdinaryStoresSurviveBothProducerPaths() throws Exception {
        var registry=new IRRegistry(ReadOnlyList.from(
                new TypeDeclaration(INTEGER,null,new Builtin(0x10)),new TypeDeclaration(LONG,null,new Builtin(0x11)),
                new TypeDeclaration(BUFFER,"Buffer",new Array(INTEGER)),
                new TypeDeclaration(OWNER,"State",new Struct(ReadOnlyList.from(new NamedType(LONG,"generation"),new NamedType(INTEGER,"answer"))))),null);
        number(3);typed(ARRAY_NEW,BUFFER,0);local(SET_LOCAL,0);
        typed(STRUCT_NEW,OWNER,0);local(SET_LOCAL,1);
        for(int i=0;i<2;i++) {local(GET_LOCAL,0);number(i);literal(PUSH_I32,Integer.toString((i+1)*10));typed(ARRAY_SET,BUFFER,0);}
        local(GET_LOCAL,0);number(0);local(GET_LOCAL,0);number(1);number(2);typed(ARRAY_COPY,BUFFER,0);
        local(GET_LOCAL,0);number(1);local(GET_LOCAL,0);number(0);number(2);typed(ARRAY_COPY,BUFFER,0);
        local(GET_LOCAL,0);number(2);literal(PUSH_I32,"7");typed(ARRAY_SET,BUFFER,0);
        local(GET_LOCAL,1);number(9);typed(STRUCT_SET,OWNER,0);
        local(GET_LOCAL,1);literal(PUSH_I32,"42");typed(STRUCT_SET,OWNER,1);
        local(GET_LOCAL,1);typed(STRUCT_GET,OWNER,1);literal(RET,null);
        var function=new IRBackendExecutableFunction(new FileId(0),new ModuleId(0),"main",new CallableId(0),0,0,0,2,1,11,
                ReadOnlyList.wrap(instructions),null,new FunctionMetadata(new Signature(null,ReadOnlyList.from(INTEGER)),null,Role.NONE));
        var backend=IRBackend.builder().entryPointModuleId(new ModuleId(0)).entryPointCallableName("main")
                .registry(registry).executableFunctions(ReadOnlyList.from(function)).build();
        for(boolean optimize:new boolean[]{false,true}) {
            var program=new LowerToIRVMService().lower(backend);
            if(optimize)program=new OptimizeIRVMService().optimize(program);
            for (var instruction:program.module().functions().getFirst().instructions())
                assertFalse(java.util.Set.of(0xa7,0xa8,0xaa,0xab).contains(instruction.op().opcode()));
            var copy=program.module().functions().getFirst().instructions().stream()
                    .filter(i->i.op().opcode()==0xa9).findFirst().orElseThrow();
            assertEquals(6,copy.encodedSize());
            var module=new BytecodeEmitter().emit(program.coherentEmissionPlan());
            new BytecodePreloadVerifierService().verify(module);
            var directory=Path.of("build/registry-conformance");Files.createDirectories(directory);
            Files.write(directory.resolve("common-storage"+(optimize?"-optimized":"")+".pbx"),module.serialize());
        }
        for (int opcode:new int[]{0xa7,0xa8,0xaa,0xab})
            assertFalse(java.util.Arrays.stream(IRRegistryInstruction.Kind.values()).anyMatch(k->k.opcode()==opcode));
    }
}
