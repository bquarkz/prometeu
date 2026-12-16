package p.studio.compiler.backend.irvm;

import p.studio.compiler.backend.bytecode.BytecodeEmitter;
import p.studio.compiler.source.diagnostics.*;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;

public class IRVMValidator {
    private final IRVMProfileFeatureGate profileFeatureGate;

    public IRVMValidator() {
        this(new IRVMProfileFeatureGate());
    }

    IRVMValidator(final IRVMProfileFeatureGate profileFeatureGate) {
        this.profileFeatureGate = profileFeatureGate;
    }

    public void validate(
            final IRVMProgram program,
            final boolean rejectInternalOpcodes) {
        final var input = program == null ? IRVMProgram.empty() : program;
        final BytecodeEmitter.EmissionPlan emissionPlan;
        if (input.emissionPlan() == null || input.emissionPlan().functions().isEmpty()) {
            emissionPlan = null;
        } else {
            emissionPlan = input.coherentEmissionPlan();
        }
        for (var functionIndex = 0; functionIndex < input.module().functions().size(); functionIndex++) {
            final var functionPlan = emissionPlan == null
                    ? null
                    : emissionPlan.functions().get(functionIndex);
            validateFunction(input.module(), functionPlan, functionIndex, rejectInternalOpcodes);
        }
    }

    public void validate(
            final IRVMModule module,
            final boolean rejectInternalOpcodes) {
        final var input = module == null ? IRVMModule.empty() : module;
        for (var functionIndex = 0; functionIndex < input.functions().size(); functionIndex++) {
            validateFunction(input, null, functionIndex, rejectInternalOpcodes);
        }
    }

    private void validateFunction(
            final IRVMModule module, final BytecodeEmitter.FunctionPlan functionPlan,
            final int functionIndex, final boolean rejectInternalOpcodes) {
        try {
            validateFunctionBody(module, functionPlan, functionIndex, rejectInternalOpcodes);
        } catch (IRVMValidationException failure) {
            var function = module.functions().get(functionIndex);
            var attribution = SourceAttribution.unknown(functionPlan == null ? "no-emission-plan" : "no-source-span");
            if (functionPlan != null) {
                var pc = 0;
                for (var i = 0; i < function.instructions().size(); i++) {
                    if (pc == failure.pc()) {
                        attribution = functionPlan.operations().get(i).attribution();
                        break;
                    }
                    pc += function.instructions().get(i).encodedSize();
                }
            }
            var related = new java.util.ArrayList<>(failure.related());
            if (functionPlan != null && functionPlan.attribution() != null && functionPlan.attribution().span() != null) {
                related.add(new RelatedSpan("Enclosing function", functionPlan.attribution().span(), "function", "context"));
            }
            var check = switch (failure.code()) {
                case MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT -> "compiler.verify.ret-stack-height";
                case MARSHAL_VERIFY_PRECHECK_STACK_MISMATCH_JOIN -> "compiler.verify.join-stack-height";
                default -> null;
            };
            var enrichment = check == null ? failure.context().enrichment() : DiagnosticDescriptions.describe(check,
                    functionPlan == null ? java.util.Map.of() : functionPlan.semanticFacts());
            throw failure.enriched(new DiagnosticContext(null,
                    new VerificationContext(null, null, "irvm-function", "byte", functionIndex, failure.pc(),
                            function.name(), functionPlan == null ? null : functionPlan.moduleName()),
                    attribution, FailureKind.INTERNAL_FAILURE, failure.context().parameters(), enrichment), related);
        }
    }

    private void validateFunctionBody(
            final IRVMModule module,
            final BytecodeEmitter.FunctionPlan functionPlan,
            final int functionIndex,
            final boolean rejectInternalOpcodes) {
        final var function = module.functions().get(functionIndex);
        final var instructions = function.instructions();
        if (instructions.isEmpty()) {
            return;
        }

        final var pcByIndex = new int[instructions.size()];
        final var indexByPc = new HashMap<Integer, Integer>();
        var pc = 0;
        for (var i = 0; i < instructions.size(); i++) {
            final var instr = instructions.get(i);
            pcByIndex[i] = pc;
            indexByPc.put(pc, i);
            if (instr.op() == IRVMOp.INTRINSIC) {
                final IRVMIntrinsicDefinition definition;
                try {
                    if (instr.immediate() == null) throw new IllegalArgumentException("missing intrinsic ID");
                    definition = IRVMIntrinsicRegistry.requireById(instr.immediate());
                } catch (IllegalArgumentException error) {
                    throw new IRVMValidationException(IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_INVALID_INTRINSIC_ID,
                            error.getMessage(), functionIndex, pc);
                }
                if (functionPlan != null) {
                    var operation = functionPlan.operations().get(i);
                    if (operation.expectedArgSlots() == null || operation.expectedRetSlots() == null) {
                        throw new IRVMValidationException(IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_INTRINSIC_SIGNATURE_MISSING,
                                "intrinsic stack signature metadata is missing", functionIndex, pc);
                    }
                    try {
                        definition.validateSignature(operation.expectedArgSlots(), operation.expectedRetSlots());
                    } catch (IllegalArgumentException error) {
                        throw new IRVMValidationException(IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_INTRINSIC_ABI_MISMATCH,
                                error.getMessage(), functionIndex, pc);
                    }
                }
            }
            pc += instr.encodedSize();
            if (rejectInternalOpcodes && instr.op().internal()) {
                throw new IRVMValidationException(
                        IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_INTERNAL_OPCODE_RESIDUAL,
                        "internal opcode must be eliminated before emission",
                        functionIndex,
                        pcByIndex[i]);
            }
            if (!profileFeatureGate.isAllowed(module.vmProfile(), instr.op())) {
                throw new IRVMValidationException(
                        IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_OPCODE_NOT_ALLOWED_FOR_PROFILE,
                        "opcode '%s' is not allowed for vm profile '%s'".formatted(instr.op().name(), module.vmProfile()),
                        functionIndex,
                        pcByIndex[i]);
            }
        }

        final var worklist = new ArrayDeque<Integer>();
        final var incomingHeights = new HashMap<Integer, Integer>();
        worklist.add(0);
        incomingHeights.put(0, 0);
        final var visited = new HashSet<Integer>();

        while (!worklist.isEmpty()) {
            final var index = worklist.removeFirst();
            visited.add(index);
            final var instr = instructions.get(index);
            final var instrPc = pcByIndex[index];
            var inHeight = incomingHeights.get(index);

            if (instr.op() == IRVMOp.CALL) {
                final var targetFn = instr.immediate();
                if (targetFn == null || targetFn < 0 || targetFn >= module.functions().size()) {
                    throw new IRVMValidationException(
                            IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_INVALID_FUNC_ID,
                            "invalid callee function id: " + targetFn,
                            functionIndex,
                            instrPc);
                }
                final var callee = module.functions().get(targetFn);
                final var outHeight = applyStackEffect(
                        inHeight,
                        callee.paramSlots(),
                        callee.returnSlots(),
                        function.maxStackSlots(),
                        functionIndex,
                        instrPc);
                enqueueSuccessors(
                        module,
                        functionIndex,
                        function,
                        index,
                        instr,
                        instrPc,
                        pcByIndex,
                        indexByPc,
                        outHeight,
                        incomingHeights,
                        worklist);
                continue;
            }

            final var stackEffect = resolveStackEffect(
                    functionPlan,
                    index,
                    instr,
                    functionIndex,
                    instrPc);
            final var outHeight = applyStackEffect(
                    inHeight,
                    stackEffect.pops(),
                    stackEffect.pushes(),
                    function.maxStackSlots(),
                    functionIndex,
                    instrPc);
            if (instr.op() == IRVMOp.RET && outHeight != function.returnSlots()) {
                throw new IRVMValidationException(
                        IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT,
                        "ret stack height mismatch. expected=%d actual=%d".formatted(function.returnSlots(), outHeight),
                        functionIndex,
                        instrPc).withParameters(java.util.Map.of("expectedHeight", function.returnSlots(), "actualHeight", outHeight));
            }
            enqueueSuccessors(
                    module,
                    functionIndex,
                    function,
                    index,
                    instr,
                    instrPc,
                    pcByIndex,
                    indexByPc,
                    outHeight,
                    incomingHeights,
                    worklist);
        }

        if (visited.isEmpty()) {
            return;
        }
    }

    private int applyStackEffect(
            final int inHeight,
            final int pops,
            final int pushes,
            final int maxStackSlots,
            final int functionIndex,
            final int pc) {
        if (inHeight < pops) {
            throw new IRVMValidationException(
                    IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW,
                    "stack underflow. need=%d have=%d".formatted(pops, inHeight),
                    functionIndex,
                    pc);
        }
        final var outHeight = inHeight - pops + pushes;
        if (outHeight > maxStackSlots) {
            throw new IRVMValidationException(
                    IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_STACK_OVERFLOW,
                    "stack overflow. max=" + maxStackSlots + " actual=" + outHeight,
                    functionIndex,
                    pc);
        }
        return outHeight;
    }

    private void enqueueSuccessors(
            final IRVMModule module,
            final int functionIndex,
            final IRVMFunction function,
            final int index,
            final IRVMInstruction instr,
            final int instrPc,
            final int[] pcByIndex,
            final HashMap<Integer, Integer> indexByPc,
            final int outHeight,
            final HashMap<Integer, Integer> incomingHeights,
            final ArrayDeque<Integer> worklist) {
        if (instr.op() == IRVMOp.HALT || instr.op() == IRVMOp.TRAP || instr.op() == IRVMOp.TRAP_CAUSE || instr.op() == IRVMOp.RET) {
            return;
        }

        if (instr.op() == IRVMOp.JMP || instr.op() == IRVMOp.JMP_IF_TRUE || instr.op() == IRVMOp.JMP_IF_FALSE) {
            final var targetPc = instr.immediate();
            final var targetIndex = indexByPc.get(targetPc);
            if (targetIndex == null) {
                throw new IRVMValidationException(
                        IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_INVALID_JUMP_TARGET,
                        "invalid jump target pc=" + targetPc,
                        functionIndex,
                        instrPc);
            }
            mergeIncomingHeight(
                    functionIndex,
                    pcByIndex[targetIndex],
                    targetIndex,
                    outHeight,
                    incomingHeights,
                    worklist);
            if (instr.op() == IRVMOp.JMP) {
                return;
            }
        }

        final var nextIndex = index + 1;
        if (nextIndex >= function.instructions().size()) {
            throw new IRVMValidationException(
                    IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_UNTERMINATED_PATH,
                    "reachable path ends without terminator",
                    functionIndex,
                    instrPc);
        }
        mergeIncomingHeight(
                functionIndex,
                pcByIndex[nextIndex],
                nextIndex,
                outHeight,
                incomingHeights,
                worklist);
    }

    private void mergeIncomingHeight(
            final int functionIndex,
            final int pc,
            final int index,
            final int newHeight,
            final HashMap<Integer, Integer> incomingHeights,
            final ArrayDeque<Integer> worklist) {
        final var existing = incomingHeights.get(index);
        if (existing == null) {
            incomingHeights.put(index, newHeight);
            worklist.add(index);
            return;
        }
        if (existing != newHeight) {
            throw new IRVMValidationException(
                    IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_STACK_MISMATCH_JOIN,
                    "stack height mismatch at join. existing=%d new=%d".formatted(existing, newHeight),
                    functionIndex,
                    pc).withParameters(java.util.Map.of("existingHeight", existing, "incomingHeight", newHeight));
        }
    }

    private StackEffect resolveStackEffect(
            final BytecodeEmitter.FunctionPlan functionPlan,
            final int instructionIndex,
            final IRVMInstruction instruction,
            final int functionIndex,
            final int pc) {
        final BytecodeEmitter.Operation operation;
        if (functionPlan == null || instructionIndex >= functionPlan.operations().size()) {
            operation = null;
        } else {
            operation = functionPlan.operations().get(instructionIndex);
        }

        if (instruction.op() == IRVMOp.HOSTCALL) {
            if (operation == null || operation.kind() != BytecodeEmitter.OperationKind.HOSTCALL) {
                return new StackEffect(instruction.op().pops(), instruction.op().pushes());
            }
            final Integer pops = operation.expectedArgSlots() != null
                    ? operation.expectedArgSlots()
                    : operation.syscallDecl() == null ? null : operation.syscallDecl().argSlots();
            final Integer pushes = operation.expectedRetSlots() != null
                    ? operation.expectedRetSlots()
                    : operation.syscallDecl() == null ? null : operation.syscallDecl().retSlots();
            if (pops == null || pushes == null) {
                throw new IRVMValidationException(
                        IRVMValidationErrorCode.MARSHAL_VERIFY_PRECHECK_HOSTCALL_METADATA_MISSING,
                        "hostcall stack metadata is missing",
                        functionIndex,
                        pc);
            }
            return new StackEffect(pops, pushes);
        }

        if (instruction.op() == IRVMOp.INTRINSIC) {
            var definition = IRVMIntrinsicRegistry.requireById(instruction.immediate());
            return new StackEffect(definition.argSlots(), definition.retSlots());
        }

        return new StackEffect(instruction.op().pops(), instruction.op().pushes());
    }

    private record StackEffect(
            int pops,
            int pushes) {
    }
}
