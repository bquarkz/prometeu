package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import p.studio.compiler.backend.bytecode.*;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.IntrinsicReference;
import p.studio.utilities.structures.ReadOnlyList;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;

class RuntimeCatalogPipelineTest {
    private static final BytecodePreloadVerifierService VERIFIER = new BytecodePreloadVerifierService();
    private static final IRRegistry REGISTRY = new IRRegistry(ReadOnlyList.from(
            new TypeDeclaration(TypeRef.builtin(0x10), null, new Builtin(0x10)),
            new TypeDeclaration(TypeRef.builtin(0x11), null, new Builtin(0x11)),
            new TypeDeclaration(TypeRef.builtin(0x12), null, new Builtin(0x12)),
            new TypeDeclaration(TypeRef.builtin(0x16), null, new Builtin(0x16)),
            new TypeDeclaration(TypeRef.builtin(2), null, new Builtin(2))), null);

    @Test
    void commonPipelinePreservesAliasedRandomMutationAndDiscardedResult() throws Exception {
        var source = new CommonInput();
        source.integer64(42);
        source.call("random.new", 1, 1);
        source.local(SET_LOCAL, 0);
        source.local(GET_LOCAL, 0);
        source.local(SET_LOCAL, 1); // Alias the handle; do not fork the generator.
        source.local(GET_LOCAL, 0);
        source.call("random.next", 1, 1);
        source.plain(POP); // Even an unused result must advance the sequence.
        source.local(GET_LOCAL, 1);
        source.call("random.nextf", 1, 1);
        source.local(GET_LOCAL, 0);
        source.integer64(-7);
        source.integer64(-6);
        source.call("random.range", 3, 1);
        source.local(GET_LOCAL, 1);
        source.call("random.next", 1, 1);
        source.plain(HALT);
        var lowered = new LowerToIRVMService().lower(source.backend());
        var optimized = new OptimizeIRVMService().optimize(lowered);
        var trace = List.of(0x3014, 0x4000, 0x4001, 0x4002, 0x3014, 0x3014, 0x4003, 0x4001);
        assertEquals(trace, intrinsicTrace(lowered));
        assertEquals(trace, intrinsicTrace(optimized));
        var emitter = new BytecodeEmitter();
        var off = emitter.emit(lowered.coherentEmissionPlan());
        var on = emitter.emit(optimized.coherentEmissionPlan());
        VERIFIER.verify(off);
        VERIFIER.verify(on);
        fixture("catalog-random-off", off);
        fixture("catalog-random-on", on);
    }

    @Test
    void exactConstantBitsAndCompleteVec2GroupReachEmission() throws Exception {
        var pool = new ArrayList<BytecodeModule.ConstantPoolEntry>();
        for (var definition : IRVMBuiltinConstantDefinition.values()) pool.addAll(definition.materialize().asList());
        var ops = new ArrayList<BytecodeEmitter.Operation>();
        for (int index = 0; index < pool.size(); index++) ops.add(BytecodeEmitter.Operation.pushConst(index, null));
        ops.add(BytecodeEmitter.Operation.halt());
        var plan = new BytecodeEmitter.EmissionPlan(0, ReadOnlyList.wrap(pool), null,
                ReadOnlyList.from(new BytecodeEmitter.FunctionPlan("main", 0, 0, 0, 16, ReadOnlyList.wrap(ops))), REGISTRY);
        var program = new OptimizeIRVMService().optimize(new IRVMProgram(false, plan));
        var module = new BytecodeEmitter().emit(program.coherentEmissionPlan());
        VERIFIER.verify(module);
        // Pool deduplication is valid; each of the 16 group components must still be pushed.
        var code = java.nio.ByteBuffer.wrap(module.code()).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (var expected : pool) {
            assertEquals(0x10, Short.toUnsignedInt(code.getShort()));
            assertEquals(expected, module.constPool().get(code.getInt()));
        }
        assertEquals(0x01, Short.toUnsignedInt(code.getShort()));
        assertFalse(code.hasRemaining());
        assertEquals(0x400921FB54442D18L, Double.doubleToRawLongBits(((BytecodeModule.Float64Constant) module.constPool().get(12)).value()));
        assertEquals(0x401921FB54442D18L, Double.doubleToRawLongBits(((BytecodeModule.Float64Constant) module.constPool().get(13)).value()));
        fixture("catalog-constants", module);

        var vector = IRVMBuiltinConstantDefinition.VEC2_ZERO.materialize();
        var signature = FunctionMetadata.ordinary(new Signature(null, ReadOnlyList.from(TypeRef.builtin(2))));
        var vectorPlan = new BytecodeEmitter.EmissionPlan(0, vector, null, ReadOnlyList.from(
                new BytecodeEmitter.FunctionPlan("main", 0, 0, 2, 2, ReadOnlyList.from(
                        BytecodeEmitter.Operation.pushConst(0, null), BytecodeEmitter.Operation.pushConst(1, null),
                        BytecodeEmitter.Operation.ret()), signature)), REGISTRY);
        var group = new BytecodeEmitter().emit(new OptimizeIRVMService().optimize(new IRVMProgram(false, vectorPlan)).coherentEmissionPlan());
        VERIFIER.verify(group);
        fixture("catalog-vec2-zero", group);
        var truncated = new BytecodeEmitter.EmissionPlan(0, vector, null, ReadOnlyList.from(
                new BytecodeEmitter.FunctionPlan("main", 0, 0, 2, 2, ReadOnlyList.from(
                        BytecodeEmitter.Operation.pushConst(0, null), BytecodeEmitter.Operation.ret()), signature)), REGISTRY);
        assertThrows(IRVMValidationException.class, () -> new OptimizeIRVMService().optimize(new IRVMProgram(false, truncated)));
    }

    @Test
    void sameWidthCarriersCannotSubstituteForEachOtherAndResultsAreTyped() {
        var wrongArgument = new CommonInput();
        wrongArgument.integer32(42);
        wrongArgument.call("math.i64.abs", 1, 1);
        wrongArgument.plain(HALT);
        var error = assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(emit(wrongArgument)));
        assertTrue(error.getMessage().contains("carrier mismatch"));

        var wrongResult = new CommonInput();
        wrongResult.integer32(42);
        wrongResult.call("math.i32.to_i64", 1, 1);
        wrongResult.call("math.i32.abs", 1, 1);
        wrongResult.plain(HALT);
        assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(emit(wrongResult)));

        var valid = new CommonInput();
        valid.integer64(-42);
        valid.call("math.i64.abs", 1, 1);
        valid.plain(HALT);
        assertDoesNotThrow(() -> VERIFIER.verify(emit(valid)));

        var badColor = new CommonInput();
        badColor.integer32(255);
        badColor.call("color.from_raw", 1, 1);
        badColor.plain(HALT);
        assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(emit(badColor)));

        var badReference = new CommonInput();
        badReference.integer64(42);
        badReference.call("random.next", 1, 1);
        badReference.plain(HALT);
        assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(emit(badReference)));
    }

    @Test
    void nullableStringHashIsAdmittedPerEntryWithoutBroadeningOlderStringIntrinsics() throws Exception {
        for(boolean optimize:new boolean[]{false,true}) {
            var plan=new BytecodeEmitter.EmissionPlan(0,ReadOnlyList.from(new BytecodeModule.NullConstant()),null,
                    ReadOnlyList.from(new BytecodeEmitter.FunctionPlan("main",0,0,0,1,ReadOnlyList.from(
                            BytecodeEmitter.Operation.pushConst(0,null),
                            BytecodeEmitter.Operation.intrinsic(0x4102,1,1,null),BytecodeEmitter.Operation.halt()))),REGISTRY);
            var program=new IRVMProgram(false,plan);
            if(optimize)program=new OptimizeIRVMService().optimize(program);
            var module=new BytecodeEmitter().emit(program.coherentEmissionPlan());
            VERIFIER.verify(module);
            fixture("catalog-null-hash"+(optimize?"-optimized":""),module);
        }
    }

    @Test
    void stringIntrinsicUsesTheProviderLoadTimeCarrierRule() throws Exception {
        for (var constant : List.of(new BytecodeModule.StringConstant("#AABBCCDD"), new BytecodeModule.NullConstant())) {
            var plan = new BytecodeEmitter.EmissionPlan(0, ReadOnlyList.from(constant), null,
                    ReadOnlyList.from(new BytecodeEmitter.FunctionPlan("main", 0, 0, 0, 1, ReadOnlyList.from(
                            BytecodeEmitter.Operation.pushConst(0, null),
                            BytecodeEmitter.Operation.intrinsic(0x1103, 1, 1, null),
                            BytecodeEmitter.Operation.halt()))), REGISTRY);
            var module = new BytecodeEmitter().emit(plan);
            if (constant instanceof BytecodeModule.NullConstant) {
                assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(module));
                fixture("catalog-null-string", module);
            } else {
                VERIFIER.verify(module);
                fixture("catalog-string", module);
            }
        }
    }

    @Test
    void moduleWithoutSeparateEmissionPlanDerivesIntrinsicAbiFromTarget() {
        var input = new CommonInput();
        input.call("input.touch.x", 0, 1);
        input.plain(HALT);
        var moduleOnly = new IRVMProgram(new LowerToIRVMService().lower(input.backend()).module());
        var emitted = new BytecodeEmitter().emit(new OptimizeIRVMService().optimize(moduleOnly).coherentEmissionPlan());
        assertEquals(new BytecodeModule.IntrinsicSignature(0x2134, 0, 1), emitted.intrinsicSignatures().getFirst());
        VERIFIER.verify(emitted);
    }

    @Test
    void loweringRejectsRetiredNamesAndChangedReceiverAbiWithStageContext() {
        var retired = new CommonInput();
        retired.call("input.pad", 0, 1);
        retired.plain(HALT);
        var unknown = assertThrows(IRVMLoweringException.class, () -> new LowerToIRVMService().lower(retired.backend()));
        assertEquals(IRVMLoweringErrorCode.LOWER_IRVM_INVALID_INTRINSIC_ID, unknown.code());
        var stale = new CommonInput();
        stale.integer32(0);
        stale.call("input.touch.x", 1, 1);
        stale.plain(HALT);
        var abi = assertThrows(IRVMLoweringException.class, () -> new LowerToIRVMService().lower(stale.backend()));
        assertEquals(IRVMLoweringErrorCode.LOWER_IRVM_CALL_ARG_SLOTS_MISMATCH, abi.code());
    }

    @Test
    void unknownUnreachableIdsAndForgedSignatureCachesAreRejected() throws Exception {
        var input = new CommonInput();
        input.call("input.touch.x", 0, 1);
        input.plain(HALT);
        var valid = emit(input);
        VERIFIER.verify(valid);
        fixture("catalog-input", valid); // Provider must trap UNAVAILABLE without hardware, not INVALID_INTRINSIC.
        var forged = new BytecodeModule(0, valid.constPool(), valid.functions(), valid.code(), null, null, null,
                valid.registry(), ReadOnlyList.from(new BytecodeModule.IntrinsicSignature(0x2134, 1, 1)));
        assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(forged));
        // HALT before the obsolete instruction: operand validation must still reject it.
        var code = new byte[]{1, 0, 0x72, 0, 0, 0x20, 0, 0};
        var removed = new BytecodeModule(0, null, ReadOnlyList.from(new BytecodeModule.FunctionMeta(
                0, code.length, 0, 0, 0, 1, FunctionMetadata.empty())), code, null, null, null, REGISTRY);
        assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(removed));
        fixture("catalog-removed", removed);
        var duplicate = new BytecodeModule(0, valid.constPool(), valid.functions(), valid.code(), null, null, null,
                valid.registry(), ReadOnlyList.from(valid.intrinsicSignatures().getFirst(), valid.intrinsicSignatures().getFirst()));
        assertThrows(BytecodeMarshalingException.class, () -> VERIFIER.verify(duplicate));
    }

    private static List<Integer> intrinsicTrace(IRVMProgram program) {
        return program.module().functions().getFirst().instructions().stream()
                .filter(i -> i.op() == IRVMOp.INTRINSIC).map(IRVMInstruction::immediate).toList();
    }
    private static BytecodeModule emit(CommonInput input) {
        return new BytecodeEmitter().emit(new OptimizeIRVMService().optimize(
                new LowerToIRVMService().lower(input.backend())).coherentEmissionPlan());
    }
    private static void fixture(String name, BytecodeModule module) throws Exception {
        var directory = Path.of("build/registry-conformance");
        Files.createDirectories(directory);
        Files.write(directory.resolve(name + ".pbx"), module.serialize());
    }

    private static final class CommonInput {
        final List<IRBackendExecutableFunction.Instruction> instructions = new ArrayList<>();
        final List<IntrinsicReference> pool = new ArrayList<>();
        void plain(IRBackendExecutableFunction.InstructionKind kind) {
            instructions.add(new IRBackendExecutableFunction.Instruction(kind, "", null, null, Span.none()));
        }
        void integer32(int value) {
            instructions.add(new IRBackendExecutableFunction.Instruction(PUSH_I32, null, null, null, null, null,
                    Integer.toString(value), null, null, null, Span.none()));
        }
        void integer64(int value) { integer32(value); call("math.i32.to_i64", 1, 1); }
        void local(IRBackendExecutableFunction.InstructionKind kind, int slot) {
            instructions.add(new IRBackendExecutableFunction.Instruction(kind, "", null, null, slot, null, Span.none()));
        }
        void call(String name, int arguments, int results) {
            var id = new IntrinsicId(pool.size());
            pool.add(new IntrinsicReference(name, 1));
            instructions.add(new IRBackendExecutableFunction.Instruction(CALL_INTRINSIC, "", null,
                    new IRBackendExecutableFunction.IntrinsicCallMetadata(name, 1, id), arguments, results, Span.none()));
        }
        IRBackend backend() {
            return IRBackend.builder().entryPointModuleId(new ModuleId(0)).registry(REGISTRY)
                    .intrinsicPool(ReadOnlyList.wrap(pool)).executableFunctions(ReadOnlyList.from(
                            new IRBackendExecutableFunction(new FileId(0), new ModuleId(0), "main", new CallableId(0),
                                    0, 0, 0, 2, 0, 8, ReadOnlyList.wrap(instructions), Span.none(), FunctionMetadata.empty())))
                    .build();
        }
    }
}
