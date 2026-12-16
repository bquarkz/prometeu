package p.studio.compiler.backend.irvm;

import p.studio.compiler.backend.bytecode.BytecodeEmitter;
import p.studio.compiler.backend.bytecode.BytecodeModule;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRSyntheticCallableKind;
import p.studio.compiler.models.IRHiddenGlobalKind;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.SourceAttribution;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.StringJoiner;

public class LowerToIRVMService {
    private final IRVMValidator validator;

    public LowerToIRVMService() {
        this(new IRVMValidator());
    }

    LowerToIRVMService(final IRVMValidator validator) {
        this.validator = validator;
    }

    public IRVMProgram lower(final IRBackend backend) {
        return lower(backend, "core-v1");
    }

    public IRVMProgram lower(
            final IRBackend backend,
            final String vmProfile) {
        if (backend == null || backend.getExecutableFunctions().isEmpty()) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_EMPTY_EXECUTABLE_INPUT,
                    "IRBackend has no executable functions");
        }

        validateCommonLifecycleStructure(backend);
        final var registry = p.studio.compiler.backend.registry.LinkedRegistry.link(backend.getRegistry());
        final var ordered = orderFunctions(backend);
        final var funcIdByCallableId = new HashMap<CallableId, Integer>();
        for (var i = 0; i < ordered.size(); i++) {
            final var fn = ordered.get(i);
            if (fn.metadata() == null) throw new IllegalArgumentException("typed function metadata required: " + fn.callableName());
            if (funcIdByCallableId.putIfAbsent(fn.callableId(), i) != null) {
                throw loweringError(
                        fn,
                        IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                        "duplicate callable id in executable set: " + fn.callableId());
            }
        }

        final var loweredFunctions = new ArrayList<IRVMFunction>(ordered.size());
        final var emissionFunctions = new ArrayList<BytecodeEmitter.FunctionPlan>(ordered.size());
        final var constPool = new ArrayList<BytecodeModule.ConstantPoolEntry>();
        final var constPoolIndexByString = new HashMap<String, Integer>();

        for (var i = 0; i < ordered.size(); i++) {
            final var fn = ordered.get(i);
            if (fn.metadata() == null) throw new IllegalArgumentException("typed function metadata required: " + fn.callableName());
            final var parameterSlots = registry.parameterSlots(fn.metadata().signature());
            final var synthetic = backend.getSyntheticFunctions().stream().filter(candidate ->
                    candidate.moduleId().equals(fn.moduleId()) && candidate.callableName().equals(fn.callableName()))
                    .findFirst();
            final var resultSlots = registry.resultSlots(fn.metadata().signature());
            final var instructions = new ArrayList<IRVMInstruction>(fn.instructions().size());
            final var operations = new ArrayList<BytecodeEmitter.Operation>(fn.instructions().size());
            final var labelToPc = new HashMap<String, Integer>();
            final var jumpPatches = new ArrayList<JumpPatch>();
            var functionPc = 0;
            for (final var instr : fn.instructions()) {
                final var firstOperation = operations.size();
                final var sourceSpan = toBytecodeSpan(fn.fileId().getId(), instr.span());
                switch (instr.kind()) {
                    case REGISTRY -> {
                        var typed = p.studio.compiler.backend.registry.RegistryInstructionLowerer.lower(instr.registryInstruction(), registry, fn, ordered, funcIdByCallableId);
                        instructions.add(typed);
                        operations.add(new BytecodeEmitter.Operation(BytecodeEmitter.OperationKind.REGISTRY, 0, null, null, null, sourceSpan, typed));
                        functionPc += typed.encodedSize();
                    }
                    case ROM_ASSET, ROM_READ_I32, ROM_READ_STR, ROM_READ_REF, ROM_ARRAY_I32, ROM_ARRAY_REF, ROM_ARRAY_LEN, ROM_ARRAY_GET_I32, ROM_ARRAY_GET_REF, ROM_MAP_STR_I32, ROM_MAP_STR_REF, ROM_MAP_FIND_I32, ROM_MAP_FIND_REF -> {
                        var op = switch (instr.kind()) {
                            case ROM_ASSET -> IRVMOp.ROM_ASSET;
                            case ROM_READ_STR -> IRVMOp.ROM_READ_STR;
                            case ROM_READ_REF -> IRVMOp.ROM_READ_REF;
                            case ROM_ARRAY_I32 -> IRVMOp.ROM_ARRAY_I32;
                            case ROM_ARRAY_REF -> IRVMOp.ROM_ARRAY_REF;
                            case ROM_MAP_STR_I32 -> IRVMOp.ROM_MAP_STR_I32;
                            case ROM_MAP_STR_REF -> IRVMOp.ROM_MAP_STR_REF;
                            case ROM_ARRAY_LEN -> IRVMOp.ROM_ARRAY_LEN;
                            case ROM_ARRAY_GET_I32 -> IRVMOp.ROM_ARRAY_GET_I32;
                            case ROM_ARRAY_GET_REF -> IRVMOp.ROM_ARRAY_GET_REF;
                            case ROM_MAP_FIND_I32 -> IRVMOp.ROM_MAP_FIND_I32;
                            case ROM_MAP_FIND_REF -> IRVMOp.ROM_MAP_FIND_REF;
                            default -> IRVMOp.ROM_READ_I32;
                        };
                        int value = op.immediateSize() == 0 ? 0 : Integer.parseInt(instr.label());
                        instructions.add(new IRVMInstruction(op, op.immediateSize() == 0 ? null : value));
                        operations.add(BytecodeEmitter.Operation.rom(BytecodeEmitter.OperationKind.valueOf(op.name()), value, sourceSpan));
                        functionPc += 2 + op.immediateSize();
                    }
                    case PUSH_I32 -> {
                        final int value;
                        try {
                            value = Integer.parseInt(instr.label());
                        } catch (NumberFormatException e) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_INVALID_INTRINSIC_ID,
                                    "invalid PUSH_I32 literal payload: " + instr.label());
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.PUSH_I32, value));
                        operations.add(BytecodeEmitter.Operation.pushI32(value, sourceSpan));
                        functionPc += IRVMOp.PUSH_I32.immediateSize() + 2;
                    }
                    case PUSH_I64, PUSH_F64, BUILTIN_CONST -> {
                        final java.util.List<BytecodeModule.ConstantPoolEntry> entries;
                        if (instr.kind() == IRBackendExecutableFunction.InstructionKind.BUILTIN_CONST) {
                            var key = instr.label().split("@", 2);
                            int dot = key[0].lastIndexOf('.');
                            entries = IRVMBuiltinConstantDefinition.resolve(key[0].substring(0, dot), key[0].substring(dot + 1), Long.parseLong(key[1]))
                                    .orElseThrow(() -> new IllegalArgumentException("Unknown builtin constant: " + instr.label())).materialize().asList();
                        } else {
                            entries = java.util.List.of(instr.kind() == IRBackendExecutableFunction.InstructionKind.PUSH_I64
                                    ? new BytecodeModule.Int64Constant(Long.parseLong(instr.label()))
                                    : new BytecodeModule.Float64Constant(Double.parseDouble(instr.label())));
                        }
                        if (instr.kind() == IRBackendExecutableFunction.InstructionKind.BUILTIN_CONST && entries.size() != instr.expectedRetSlots())
                            throw new IllegalArgumentException("Builtin constant group width differs from declared type: " + instr.label());
                        for (var value : entries) {
                            int index = constPool.indexOf(value);
                            if (index < 0) { index = constPool.size(); constPool.add(value); }
                            instructions.add(new IRVMInstruction(IRVMOp.PUSH_CONST, index));
                            operations.add(BytecodeEmitter.Operation.pushConst(index, sourceSpan));
                            functionPc += IRVMOp.PUSH_CONST.immediateSize() + 2;
                        }
                    }
                    case PUSH_NULL -> {
                        var value = new BytecodeModule.NullConstant();
                        int index = constPool.indexOf(value);
                        if (index < 0) { index = constPool.size(); constPool.add(value); }
                        instructions.add(new IRVMInstruction(IRVMOp.PUSH_CONST, index));
                        operations.add(BytecodeEmitter.Operation.pushConst(index, sourceSpan));
                        functionPc += IRVMOp.PUSH_CONST.immediateSize() + 2;
                    }
                    case PUSH_CONST -> {
                        final var value = instr.label() == null ? "" : instr.label();
                        final var constPoolIndex = constPoolIndexByString.computeIfAbsent(value, ignored -> {
                            constPool.add(new BytecodeModule.StringConstant(value));
                            return constPool.size() - 1;
                        });
                        instructions.add(new IRVMInstruction(IRVMOp.PUSH_CONST, constPoolIndex));
                        operations.add(BytecodeEmitter.Operation.pushConst(constPoolIndex, sourceSpan));
                        functionPc += IRVMOp.PUSH_CONST.immediateSize() + 2;
                    }
                    case PUSH_BOOL -> {
                        final var raw = instr.label() == null ? "" : instr.label().trim().toLowerCase();
                        final Integer value = switch (raw) {
                            case "1", "true" -> 1;
                            case "0", "false" -> 0;
                            default -> null;
                        };
                        if (value == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_INVALID_INTRINSIC_ID,
                                    "invalid PUSH_BOOL literal payload: " + instr.label());
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.PUSH_BOOL, value));
                        operations.add(BytecodeEmitter.Operation.pushBool(value != 0, sourceSpan));
                        functionPc += IRVMOp.PUSH_BOOL.immediateSize() + 2;
                    }
                    case GET_LOCAL -> {
                        final var slot = instr.expectedArgSlots();
                        if (slot == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                                    "missing local slot for GET_LOCAL");
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.GET_LOCAL, slot));
                        operations.add(BytecodeEmitter.Operation.getLocal(slot, sourceSpan));
                        functionPc += IRVMOp.GET_LOCAL.immediateSize() + 2;
                    }
                    case GET_GLOBAL -> {
                        final var slot = instr.expectedArgSlots();
                        if (slot == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                                    "missing global slot for GET_GLOBAL");
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.GET_GLOBAL, slot));
                        operations.add(BytecodeEmitter.Operation.getGlobal(slot, sourceSpan));
                        functionPc += IRVMOp.GET_GLOBAL.immediateSize() + 2;
                    }
                    case SET_LOCAL -> {
                        final var slot = instr.expectedArgSlots();
                        if (slot == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                                    "missing local slot for SET_LOCAL");
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.SET_LOCAL, slot));
                        operations.add(BytecodeEmitter.Operation.setLocal(slot, sourceSpan));
                        functionPc += IRVMOp.SET_LOCAL.immediateSize() + 2;
                    }
                    case SET_GLOBAL -> {
                        final var slot = instr.expectedArgSlots();
                        if (slot == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                                    "missing global slot for SET_GLOBAL");
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.SET_GLOBAL, slot));
                        operations.add(BytecodeEmitter.Operation.setGlobal(slot, sourceSpan));
                        functionPc += IRVMOp.SET_GLOBAL.immediateSize() + 2;
                    }
                    case POP -> {
                        instructions.add(new IRVMInstruction(IRVMOp.POP, null));
                        operations.add(BytecodeEmitter.Operation.pop(sourceSpan));
                        functionPc += IRVMOp.POP.immediateSize() + 2;
                    }
                    case ADD -> {
                        instructions.add(new IRVMInstruction(IRVMOp.ADD, null));
                        operations.add(BytecodeEmitter.Operation.add(sourceSpan));
                        functionPc += IRVMOp.ADD.immediateSize() + 2;
                    }
                    case SUB -> {
                        instructions.add(new IRVMInstruction(IRVMOp.SUB, null));
                        operations.add(BytecodeEmitter.Operation.sub(sourceSpan));
                        functionPc += IRVMOp.SUB.immediateSize() + 2;
                    }
                    case MUL -> {
                        instructions.add(new IRVMInstruction(IRVMOp.MUL, null));
                        operations.add(BytecodeEmitter.Operation.mul(sourceSpan));
                        functionPc += IRVMOp.MUL.immediateSize() + 2;
                    }
                    case DIV -> {
                        instructions.add(new IRVMInstruction(IRVMOp.DIV, null));
                        operations.add(BytecodeEmitter.Operation.div(sourceSpan));
                        functionPc += IRVMOp.DIV.immediateSize() + 2;
                    }
                    case MOD -> {
                        instructions.add(new IRVMInstruction(IRVMOp.MOD, null));
                        operations.add(BytecodeEmitter.Operation.mod(sourceSpan));
                        functionPc += IRVMOp.MOD.immediateSize() + 2;
                    }
                    case EQ -> {
                        instructions.add(new IRVMInstruction(IRVMOp.EQ, null));
                        operations.add(BytecodeEmitter.Operation.eq(sourceSpan));
                        functionPc += IRVMOp.EQ.immediateSize() + 2;
                    }
                    case NEQ -> {
                        instructions.add(new IRVMInstruction(IRVMOp.NEQ, null));
                        operations.add(BytecodeEmitter.Operation.neq(sourceSpan));
                        functionPc += IRVMOp.NEQ.immediateSize() + 2;
                    }
                    case LT -> {
                        instructions.add(new IRVMInstruction(IRVMOp.LT, null));
                        operations.add(BytecodeEmitter.Operation.lt(sourceSpan));
                        functionPc += IRVMOp.LT.immediateSize() + 2;
                    }
                    case LTE -> {
                        instructions.add(new IRVMInstruction(IRVMOp.LTE, null));
                        operations.add(BytecodeEmitter.Operation.lte(sourceSpan));
                        functionPc += IRVMOp.LTE.immediateSize() + 2;
                    }
                    case GT -> {
                        instructions.add(new IRVMInstruction(IRVMOp.GT, null));
                        operations.add(BytecodeEmitter.Operation.gt(sourceSpan));
                        functionPc += IRVMOp.GT.immediateSize() + 2;
                    }
                    case GTE -> {
                        instructions.add(new IRVMInstruction(IRVMOp.GTE, null));
                        operations.add(BytecodeEmitter.Operation.gte(sourceSpan));
                        functionPc += IRVMOp.GTE.immediateSize() + 2;
                    }
                    case AND -> {
                        instructions.add(new IRVMInstruction(IRVMOp.AND, null));
                        operations.add(BytecodeEmitter.Operation.and(sourceSpan));
                        functionPc += IRVMOp.AND.immediateSize() + 2;
                    }
                    case OR -> {
                        instructions.add(new IRVMInstruction(IRVMOp.OR, null));
                        operations.add(BytecodeEmitter.Operation.or(sourceSpan));
                        functionPc += IRVMOp.OR.immediateSize() + 2;
                    }
                    case NOT -> {
                        instructions.add(new IRVMInstruction(IRVMOp.NOT, null));
                        operations.add(BytecodeEmitter.Operation.not(sourceSpan));
                        functionPc += IRVMOp.NOT.immediateSize() + 2;
                    }
                    case NEG -> {
                        instructions.add(new IRVMInstruction(IRVMOp.NEG, null));
                        operations.add(BytecodeEmitter.Operation.neg(sourceSpan));
                        functionPc += IRVMOp.NEG.immediateSize() + 2;
                    }
                    case HALT -> {
                        instructions.add(new IRVMInstruction(IRVMOp.HALT, null));
                        operations.add(BytecodeEmitter.Operation.halt(sourceSpan));
                        functionPc += IRVMOp.HALT.immediateSize() + 2;
                    }
                    case TRAP -> {
                        instructions.add(new IRVMInstruction(IRVMOp.TRAP, null));
                        operations.add(BytecodeEmitter.Operation.trap(sourceSpan));
                        functionPc += 2;
                    }
                    case TRAP_CAUSE -> {
                        int cause = Integer.parseInt(instr.label());
                        if (cause < 1 || cause > 65535) throw new IllegalArgumentException("Invalid trap cause");
                        instructions.add(new IRVMInstruction(IRVMOp.TRAP_CAUSE, cause));
                        operations.add(BytecodeEmitter.Operation.trapCause(cause, sourceSpan));
                        functionPc += 4;
                    }
                    case RET -> {
                        instructions.add(new IRVMInstruction(IRVMOp.RET, null));
                        operations.add(BytecodeEmitter.Operation.ret(sourceSpan));
                        functionPc += IRVMOp.RET.immediateSize() + 2;
                    }
                    case CALL_FUNC -> {
                        if (instr.calleeCallableId() == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                                    "missing callee callable id");
                        }
                        final var calleeId = funcIdByCallableId.get(instr.calleeCallableId());
                        if (calleeId == null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_CALLEE,
                                    "missing callee function for callable_id=" + instr.calleeCallableId());
                        }
                        final var calleeFunction = ordered.get(calleeId);
                        if (instr.expectedArgSlots() != null
                                && instr.expectedArgSlots() != registry.parameterSlots(calleeFunction.metadata().signature())) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_CALL_ARG_SLOTS_MISMATCH,
                                    "call arg_slots mismatch for %s. expected=%d actual=%d".formatted(
                                            instr.calleeCallableName(),
                                            instr.expectedArgSlots(),
                                            registry.parameterSlots(calleeFunction.metadata().signature())));
                        }
                        if (instr.expectedRetSlots() != null
                                && instr.expectedRetSlots() != registry.resultSlots(calleeFunction.metadata().signature())) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_CALL_RET_SLOTS_MISMATCH,
                                    "call ret_slots mismatch for %s. expected=%d actual=%d".formatted(
                                            instr.calleeCallableName(),
                                            instr.expectedRetSlots(),
                                            registry.resultSlots(calleeFunction.metadata().signature())));
                        }
                        instructions.add(new IRVMInstruction(IRVMOp.CALL, calleeId));
                        operations.add(BytecodeEmitter.Operation.callFunc(calleeId, sourceSpan));
                        functionPc += IRVMOp.CALL.immediateSize() + 2;
                    }
                    case CALL_HOST -> {
                        final var host = instr.hostCall();
                        instructions.add(new IRVMInstruction(IRVMOp.HOSTCALL, 0));
                        operations.add(BytecodeEmitter.Operation.hostcall(
                                new p.studio.compiler.backend.bytecode.BytecodeModule.SyscallDecl(
                                        host.module(),
                                        host.name(),
                                        (int) host.version(),
                                        host.argSlots(),
                                        host.retSlots()),
                                host.argSlots(),
                                host.retSlots(),
                                sourceSpan));
                        functionPc += IRVMOp.HOSTCALL.immediateSize() + 2;
                    }
                    case CALL_INTRINSIC -> {
                        final var intrinsic = instr.intrinsicCall();
                        final var intrinsicIndex = intrinsic.intrinsicId().getIndex();
                        if (intrinsicIndex < 0 || intrinsicIndex >= backend.getIntrinsicPool().size()) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_INVALID_INTRINSIC_ID,
                                    "invalid intrinsic id: " + intrinsic.intrinsicId());
                        }
                        final var canonicalIntrinsic = backend.getIntrinsicPool().get(intrinsicIndex);
                        if (!canonicalIntrinsic.canonicalName().equals(intrinsic.canonicalName())
                                || canonicalIntrinsic.canonicalVersion() != intrinsic.canonicalVersion()) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_INVALID_INTRINSIC_ID,
                                    "intrinsic identity mismatch between callsite and pool: call=%s@%d pool=%s@%d".formatted(
                                            intrinsic.canonicalName(),
                                            intrinsic.canonicalVersion(),
                                            canonicalIntrinsic.canonicalName(),
                                            canonicalIntrinsic.canonicalVersion()));
                        }
                        final var definition = IRVMIntrinsicRegistry
                                .resolve(canonicalIntrinsic.canonicalName(), canonicalIntrinsic.canonicalVersion())
                                .orElseThrow(() -> loweringError(
                                        fn,
                                        instr,
                                        IRVMLoweringErrorCode.LOWER_IRVM_INVALID_INTRINSIC_ID,
                                        "unknown VM-owned intrinsic identity: %s@%d".formatted(
                                                canonicalIntrinsic.canonicalName(),
                                                canonicalIntrinsic.canonicalVersion())));
                        if (instr.expectedArgSlots() == null || instr.expectedArgSlots() != definition.argSlots()) {
                            throw loweringError(fn, instr, IRVMLoweringErrorCode.LOWER_IRVM_CALL_ARG_SLOTS_MISMATCH,
                                    "intrinsic argument slots mismatch for " + definition.canonicalIdentity()
                                            + ": provider=" + definition.argSlots() + ", caller=" + instr.expectedArgSlots());
                        }
                        if (instr.expectedRetSlots() == null || instr.expectedRetSlots() != definition.retSlots()) {
                            throw loweringError(fn, instr, IRVMLoweringErrorCode.LOWER_IRVM_CALL_RET_SLOTS_MISMATCH,
                                    "intrinsic result slots mismatch for " + definition.canonicalIdentity()
                                            + ": provider=" + definition.retSlots() + ", caller=" + instr.expectedRetSlots());
                        }
                        final var finalIntrinsicId = definition.finalId();
                        instructions.add(new IRVMInstruction(IRVMOp.INTRINSIC, finalIntrinsicId));
                        operations.add(BytecodeEmitter.Operation.intrinsic(
                                finalIntrinsicId,
                                definition.argSlots(),
                                definition.retSlots(),
                                sourceSpan));
                        functionPc += IRVMOp.INTRINSIC.immediateSize() + 2;
                    }
                    case LABEL -> {
                        final var label = instr.label();
                        if (labelToPc.putIfAbsent(label, functionPc) != null) {
                            throw loweringError(
                                    fn,
                                    instr,
                                    IRVMLoweringErrorCode.LOWER_IRVM_MISSING_JUMP_TARGET,
                                    "duplicate label in function '" + fn.callableName() + "': " + label);
                        }
                    }
                    case JMP -> {
                        instructions.add(new IRVMInstruction(IRVMOp.JMP, 0));
                        operations.add(BytecodeEmitter.Operation.jmp(0, sourceSpan));
                        jumpPatches.add(new JumpPatch(instructions.size() - 1, operations.size() - 1, instr.targetLabel(), IRVMOp.JMP, sourceSpan));
                        functionPc += IRVMOp.JMP.immediateSize() + 2;
                    }
                    case JMP_IF_TRUE -> {
                        instructions.add(new IRVMInstruction(IRVMOp.JMP_IF_TRUE, 0));
                        operations.add(BytecodeEmitter.Operation.jmpIfTrue(0, sourceSpan));
                        jumpPatches.add(new JumpPatch(instructions.size() - 1, operations.size() - 1, instr.targetLabel(), IRVMOp.JMP_IF_TRUE, sourceSpan));
                        functionPc += IRVMOp.JMP_IF_TRUE.immediateSize() + 2;
                    }
                    case JMP_IF_FALSE -> {
                        instructions.add(new IRVMInstruction(IRVMOp.JMP_IF_FALSE, 0));
                        operations.add(BytecodeEmitter.Operation.jmpIfFalse(0, sourceSpan));
                        jumpPatches.add(new JumpPatch(instructions.size() - 1, operations.size() - 1, instr.targetLabel(), IRVMOp.JMP_IF_FALSE, sourceSpan));
                        functionPc += IRVMOp.JMP_IF_FALSE.immediateSize() + 2;
                    }
                }
                final var origin = synthetic.isPresent()
                        ? SourceAttribution.generated(synthetic.get().origin().span()) : SourceAttribution.source(instr.span());
                for (var opIndex = firstOperation; opIndex < operations.size(); opIndex++) {
                    operations.set(opIndex, operations.get(opIndex).withAttribution(origin));
                }
            }
            for (final var patch : jumpPatches) {
                final var targetPc = labelToPc.get(patch.targetLabel());
                if (targetPc == null) {
                    throw loweringError(
                            fn,
                            IRVMLoweringErrorCode.LOWER_IRVM_MISSING_JUMP_TARGET,
                            "missing jump target label '" + patch.targetLabel() + "' in function '" + fn.callableName() + "'");
                }
                instructions.set(patch.instructionIndex(), new IRVMInstruction(patch.op(), targetPc));
                final BytecodeEmitter.Operation operation;
                if (patch.op() == IRVMOp.JMP) {
                    operation = BytecodeEmitter.Operation.jmp(targetPc, patch.span());
                } else if (patch.op() == IRVMOp.JMP_IF_TRUE) {
                    operation = BytecodeEmitter.Operation.jmpIfTrue(targetPc, patch.span());
                } else if (patch.op() == IRVMOp.JMP_IF_FALSE) {
                    operation = BytecodeEmitter.Operation.jmpIfFalse(targetPc, patch.span());
                } else {
                    throw new IllegalStateException("unexpected jump op: " + patch.op().name());
                }
                operations.set(patch.operationIndex(), operation.withAttribution(operations.get(patch.operationIndex()).attribution()));
            }
            loweredFunctions.add(new IRVMFunction(
                    fn.callableName(),
                    parameterSlots,
                    fn.localSlots(),
                    resultSlots,
                    fn.maxStackSlots(),
                    ReadOnlyList.wrap(instructions), fn.metadata()));
            emissionFunctions.add(new BytecodeEmitter.FunctionPlan(
                    fn.callableName(),
                    parameterSlots,
                    fn.localSlots(),
                    resultSlots,
                    fn.maxStackSlots(),
                    ReadOnlyList.wrap(operations), fn.metadata(),
                    fn.moduleId().isNone() || moduleSortKey(backend, fn.moduleId()).isBlank() ? null : moduleSortKey(backend, fn.moduleId()),
                    synthetic.isPresent() ? SourceAttribution.generated(synthetic.get().origin().span()) : SourceAttribution.function(fn.span()), fn.semanticFacts()));
        }

        final var imageImplementations = new ArrayList<p.studio.compiler.models.registry.IRRegistry.Implementation>();
        for (var impl : backend.getRegistry().implementations()) {
            var methods = new ArrayList<CallableId>();
            for (var method : impl.methods()) {
                var target = funcIdByCallableId.get(method);
                if (target == null) throw new IllegalArgumentException("undefined implementation function: " + method);
                methods.add(new CallableId(target));
            }
            imageImplementations.add(new p.studio.compiler.models.registry.IRRegistry.Implementation(impl.declarationKey(), impl.owner(), impl.trait(), ReadOnlyList.wrap(methods)));
        }
        var imageRegistry = new p.studio.compiler.models.registry.IRRegistry(backend.getRegistry().types(), ReadOnlyList.wrap(imageImplementations));
        final var program = new IRVMProgram(
                new IRVMModule(vmProfile, ReadOnlyList.wrap(loweredFunctions), imageRegistry),
                new BytecodeEmitter.EmissionPlan(
                        0,
                        ReadOnlyList.wrap(constPool),
                        ReadOnlyList.empty(),
                        ReadOnlyList.wrap(emissionFunctions), imageRegistry));
        try {
            validator.validate(program, false);
        } catch (IRVMValidationException failure) {
            throw failure.at("BACKEND_LOWER_TO_IRVM", "lowering-output", null);
        }
        return program;
    }

    private ReadOnlyList<IRBackendExecutableFunction> orderFunctions(final IRBackend backend) {
        final var entryPointCallableName = backend.getEntryPointCallableName();
        if (entryPointCallableName == null || entryPointCallableName.isBlank()) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_ENTRYPOINT_DECLARATION_MISSING,
                    "frontend IRBackend entrypoint declaration is missing");
        }
        final var entryPointModuleId = backend.getEntryPointModuleId();
        if (entryPointModuleId == null || entryPointModuleId.isNone()) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_ENTRYPOINT_DECLARATION_MISSING,
                    "frontend IRBackend qualified entrypoint declaration is missing entryPointModuleId");
        }
        final var sorted = new ArrayList<>(backend.getExecutableFunctions().asList());
        sorted.sort((left, right) -> {
            final var leftModuleKey = moduleSortKey(backend, left.moduleId());
            final var rightModuleKey = moduleSortKey(backend, right.moduleId());
            final var moduleCmp = leftModuleKey.compareTo(rightModuleKey);
            if (moduleCmp != 0) {
                return moduleCmp;
            }
            final var nameCmp = left.callableName().compareTo(right.callableName());
            if (nameCmp != 0) {
                return nameCmp;
            }
            final var idCmp = Integer.compare(left.callableId().getIndex(), right.callableId().getIndex());
            if (idCmp != 0) {
                return idCmp;
            }
            return Integer.compare(left.sourceStart(), right.sourceStart());
        });
        final var expectedModuleIndex = entryPointModuleId.getIndex();
        final var entrypoints = sorted.stream()
                .filter(candidate -> entryPointCallableName.equals(candidate.callableName()))
                .filter(candidate -> !candidate.moduleId().isNone() && candidate.moduleId().getIndex() == expectedModuleIndex)
                .toList();
        if (entrypoints.isEmpty()) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_ENTRYPOINT_MISSING,
                    "missing qualified entrypoint callable '%s' for moduleId=%d".formatted(
                            entryPointCallableName,
                            entryPointModuleId.getIndex()));
        }
        if (entrypoints.size() > 1) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_ENTRYPOINT_AMBIGUOUS,
                    "ambiguous qualified entrypoint: found %d callables named '%s' in moduleId=%d".formatted(
                            entrypoints.size(),
                            entryPointCallableName,
                            entryPointModuleId.getIndex()));
        }
        final var entrypoint = entrypoints.getFirst();
        final var publishedWrapper = resolvePublishedWrapper(backend);
        if (publishedWrapper != null
                && (!entryPointCallableName.equals(publishedWrapper.callableName())
                || !sameModuleIdentity(entryPointModuleId, publishedWrapper.moduleId()))) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_PUBLISHED_ENTRYPOINT_NOT_ZERO,
                    "published entrypoint is not function index 0 because entrypoint identity does not select the published wrapper");
        }
        final var ordered = new ArrayList<IRBackendExecutableFunction>(sorted.size());
        ordered.add(entrypoint);
        for (final var fn : sorted) {
            if (fn != entrypoint) {
                ordered.add(fn);
            }
        }
        return ReadOnlyList.wrap(ordered);
    }

    private void validateCommonLifecycleStructure(final IRBackend backend) {
        // Backend precondition on an already-assembled handoff. Declaration
        // validation and materialization belong to LifecycleAssemblerService.
        if (backend.getSyntheticFunctions().isEmpty()) {
            return;
        }
        for (final var syntheticFunction : backend.getSyntheticFunctions()) {
            if (syntheticFunction.origin() == null
                    || syntheticFunction.origin().fileId() == null
                    || syntheticFunction.origin().anchorCallableName().isBlank()
                    || syntheticFunction.origin().span() == null
                    || syntheticFunction.origin().span().isNone()) {
                throw new IRVMLoweringException(
                        IRVMLoweringErrorCode.LOWER_IRVM_SYNTHETIC_ORIGIN_MISSING,
                        "synthetic callable origin missing for " + syntheticFunction.callableName());
            }
        }

        final var publishedWrapper = resolvePublishedWrapper(backend);
        if (publishedWrapper == null) {
            return;
        }
        final var wrapperExecutablePresent = backend.getExecutableFunctions().stream()
                .anyMatch(function -> publishedWrapper.callableName().equals(function.callableName())
                        && sameModuleIdentity(publishedWrapper.moduleId(), function.moduleId()));
        if (!wrapperExecutablePresent) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_SYNTHETIC_WRAPPER_ENTRYPOINT_MISSING,
                    "synthetic wrapper entrypoint missing: " + publishedWrapper.callableName());
        }

        final var bootGuardPresent = backend.getGlobals().stream()
                .anyMatch(global -> global.hiddenKind() == IRHiddenGlobalKind.BOOT_GUARD
                        && global.isHidden()
                        && sameModuleIdentity(publishedWrapper.moduleId(), global.moduleId()));
        if (!bootGuardPresent) {
            throw new IRVMLoweringException(
                    IRVMLoweringErrorCode.LOWER_IRVM_HIDDEN_BOOT_GUARD_MISSING,
                    "hidden boot guard is missing for moduleId=%d".formatted(
                            publishedWrapper.moduleId() == null || publishedWrapper.moduleId().isNone()
                                    ? -1
                                    : publishedWrapper.moduleId().getIndex()));
        }
    }

    private p.studio.compiler.models.IRSyntheticFunction resolvePublishedWrapper(final IRBackend backend) {
        p.studio.compiler.models.IRSyntheticFunction publishedWrapper = null;
        for (final var syntheticFunction : backend.getSyntheticFunctions()) {
            if (syntheticFunction.kind() != IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER) {
                continue;
            }
            if (publishedWrapper != null) {
                throw new IRVMLoweringException(
                        IRVMLoweringErrorCode.LOWER_IRVM_ENTRYPOINT_AMBIGUOUS,
                        "multiple published frame wrappers found in executable backend");
            }
            publishedWrapper = syntheticFunction;
        }
        return publishedWrapper;
    }

    private boolean sameModuleIdentity(
            final ModuleId left,
            final ModuleId right) {
        final var normalizedLeft = left == null ? ModuleId.none() : left;
        final var normalizedRight = right == null ? ModuleId.none() : right;
        if (normalizedLeft.isNone() && normalizedRight.isNone()) {
            return true;
        }
        return !normalizedLeft.isNone()
                && !normalizedRight.isNone()
                && normalizedLeft.getIndex() == normalizedRight.getIndex();
    }

    private String moduleSortKey(
            final IRBackend backend,
            final ModuleId moduleId) {
        if (moduleId != null && !moduleId.isNone()) {
            final var index = moduleId.getIndex();
            if (index >= 0 && index < backend.getModulePool().size()) {
                return canonicalModuleSortKey(backend.getModulePool().get(index));
            }
        }
        return "";
    }

    private String canonicalModuleSortKey(final ModuleReference reference) {
        final var joiner = new StringJoiner("/", reference.project() + ":", "");
        for (final var segment : reference.pathSegments()) {
            joiner.add(segment);
        }
        return joiner.toString();
    }

    private BytecodeModule.SourceSpan toBytecodeSpan(
            final int fallbackFileId,
            final Span span) {
        final var sourceSpan = span == null ? Span.none() : span;
        final var fileId = sourceSpan.getFileId() == null || sourceSpan.getFileId().isNone()
                ? fallbackFileId
                : sourceSpan.getFileId().getId();
        return new BytecodeModule.SourceSpan(
                fileId,
                safeToInt(sourceSpan.getStart()),
                safeToInt(sourceSpan.getEnd()));
    }

    private int safeToInt(final long value) {
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }

    private IRVMLoweringException loweringError(
            final IRBackendExecutableFunction function,
            final IRVMLoweringErrorCode code,
            final String message) {
        return new IRVMLoweringException(
                code,
                message,
                function.fileId().getId(),
                function.sourceStart(),
                function.sourceEnd());
    }

    private IRVMLoweringException loweringError(
            final IRBackendExecutableFunction function,
            final IRBackendExecutableFunction.Instruction instruction,
            final IRVMLoweringErrorCode code,
            final String message) {
        return loweringError(function, instruction == null ? Span.none() : instruction.span(), code, message);
    }

    private IRVMLoweringException loweringError(
            final IRBackendExecutableFunction function,
            final Span span,
            final IRVMLoweringErrorCode code,
            final String message) {
        final var effectiveSpan = span == null ? Span.none() : span;
        final var fileId = effectiveSpan.getFileId() == null || effectiveSpan.getFileId().isNone()
                ? function.fileId().getId()
                : effectiveSpan.getFileId().getId();
        final int start;
        final int end;
        if (effectiveSpan.getFileId() == null || effectiveSpan.getFileId().isNone()) {
            start = function.sourceStart();
            end = function.sourceEnd();
        } else {
            start = safeToInt(effectiveSpan.getStart());
            end = safeToInt(effectiveSpan.getEnd());
        }
        return new IRVMLoweringException(code, message, fileId, start, end);
    }

    private record JumpPatch(
            int instructionIndex,
            int operationIndex,
            String targetLabel,
            IRVMOp op,
            BytecodeModule.SourceSpan span) {
    }
}
