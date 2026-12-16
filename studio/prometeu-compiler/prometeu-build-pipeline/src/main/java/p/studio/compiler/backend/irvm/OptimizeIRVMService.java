package p.studio.compiler.backend.irvm;

import p.studio.compiler.backend.bytecode.BytecodeEmitter;
import p.studio.utilities.structures.ReadOnlyList;

import java.util.*;

public class OptimizeIRVMService {
    private final IRVMValidator validator;
    private final IRVMProfileFeatureGate profileFeatureGate;
    private final List<IRVMPass> passes;
    private volatile List<String> lastExecutedPassNames = List.of();

    public OptimizeIRVMService() {
        this(new IRVMValidator(), new IRVMProfileFeatureGate(), defaultPasses());
    }

    OptimizeIRVMService(final IRVMValidator validator) {
        this(validator, new IRVMProfileFeatureGate(), defaultPasses());
    }

    OptimizeIRVMService(
            final IRVMValidator validator,
            final List<IRVMPass> passes) {
        this(validator, new IRVMProfileFeatureGate(), passes);
    }

    OptimizeIRVMService(
            final IRVMValidator validator,
            final IRVMProfileFeatureGate profileFeatureGate,
            final List<IRVMPass> passes) {
        this.validator = validator;
        this.profileFeatureGate = profileFeatureGate;
        this.passes = passes == null ? defaultPasses() : List.copyOf(passes);
    }

    public IRVMProgram optimize(final IRVMProgram input) {
        final var program = input == null ? IRVMProgram.empty() : input;
        if (!profileFeatureGate.isSupportedProfile(program.module().vmProfile())) {
            throw new IllegalArgumentException("unsupported vm profile: " + program.module().vmProfile());
        }
        var current = program;
        final var executedPassNames = new ArrayList<String>();
        validateAt(current, "optimization-input", null);
        for (final var pass : passes) {
            if (pass == null || !pass.enabled()) {
                continue;
            }
            executedPassNames.add(pass.name());
            final var beforeProfile = current.module().vmProfile();
            current = Objects.requireNonNull(pass.apply(current), "pass output");
            if (!beforeProfile.equals(current.module().vmProfile())) {
                throw new IllegalArgumentException("pass changed vm profile: " + pass.name());
            }
            validateAt(current, "optimization-pass-output", pass.name());
        }
        lastExecutedPassNames = List.copyOf(executedPassNames);
        return current;
    }

    public List<String> lastExecutedPassNames() {
        return lastExecutedPassNames;
    }

    private void validateAt(IRVMProgram program, String point, String pass) {
        try {
            validator.validate(program, false);
        } catch (IRVMValidationException failure) {
            throw failure.at("BACKEND_OPTIMIZE_IRVM", point, pass);
        }
    }

    static IRVMPass unreachableInstructionEliminationPass() {
        return new UnreachableInstructionEliminationPass();
    }

    static IRVMPass normalizeRedundantJumpTargetsPass() {
        return new NormalizeRedundantJumpTargetsPass();
    }

    static IRVMPass simplifyJumpToNextPcPass() {
        return new SimplifyJumpToNextPcPass();
    }

    private static List<IRVMPass> defaultPasses() {
        return List.of(
                unreachableInstructionEliminationPass(),
                normalizeRedundantJumpTargetsPass(),
                simplifyJumpToNextPcPass());
    }

    public interface IRVMPass {
        String name();

        default boolean enabled() {
            return true;
        }

        IRVMProgram apply(IRVMProgram input);
    }

    private interface FunctionTransformer {
        FunctionRewrite apply(IRVMFunction function, BytecodeEmitter.FunctionPlan functionPlan);
    }

    private static IRVMProgram transformProgram(
            final IRVMProgram input,
            final FunctionTransformer functionTransformer) {
        if (input == null || input.emissionPlan() == null || input.emissionPlan().functions().isEmpty()) {
            return input;
        }
        if (input.emissionPlan().functions().size() != input.module().functions().size()) {
            return input;
        }

        var changed = false;
        final var rewrittenFunctions = new ArrayList<IRVMFunction>(input.module().functions().size());
        final var rewrittenPlans = new ArrayList<BytecodeEmitter.FunctionPlan>(input.emissionPlan().functions().size());
        for (var i = 0; i < input.module().functions().size(); i++) {
            final var rewrite = functionTransformer.apply(
                    input.module().functions().get(i),
                    input.emissionPlan().functions().get(i));
            rewrittenFunctions.add(rewrite.function());
            rewrittenPlans.add(rewrite.functionPlan());
            if (rewrite.changed()) {
                changed = true;
            }
        }

        if (!changed) {
            return input;
        }

        return new IRVMProgram(
                new IRVMModule(input.module().vmProfile(), ReadOnlyList.wrap(rewrittenFunctions), input.module().registry()),
                new BytecodeEmitter.EmissionPlan(
                        input.emissionPlan().version(),
                        input.emissionPlan().constPool(),
                        input.emissionPlan().exports(),
                        ReadOnlyList.wrap(rewrittenPlans), input.emissionPlan().registry()));
    }

    private static boolean isJump(final IRVMOp op) {
        return op == IRVMOp.JMP || op == IRVMOp.JMP_IF_TRUE || op == IRVMOp.JMP_IF_FALSE;
    }

    private static int[] pcByIndex(final List<IRVMInstruction> instructions) {
        final var out = new int[instructions.size()];
        var pc = 0;
        for (var i = 0; i < instructions.size(); i++) {
            out[i] = pc;
            pc += instructions.get(i).encodedSize();
        }
        return out;
    }

    private static HashMap<Integer, Integer> indexByPc(final int[] pcByIndex) {
        final var out = new HashMap<Integer, Integer>();
        for (var i = 0; i < pcByIndex.length; i++) {
            out.put(pcByIndex[i], i);
        }
        return out;
    }

    private static FunctionRewrite removeInstructionIndices(
            final IRVMFunction function,
            final BytecodeEmitter.FunctionPlan functionPlan,
            final boolean[] removeByIndex) {
        var removedAny = false;
        for (final var remove : removeByIndex) {
            if (remove) {
                removedAny = true;
                break;
            }
        }
        if (!removedAny) {
            return new FunctionRewrite(function, functionPlan, false);
        }

        final var oldInstructions = function.instructions().asList();
        final var oldOperations = functionPlan.operations().asList();
        final var oldPcByIndex = pcByIndex(oldInstructions);
        final var oldIndexByPc = indexByPc(oldPcByIndex);

        final var newInstructions = new ArrayList<IRVMInstruction>(oldInstructions.size());
        final var newOperations = new ArrayList<BytecodeEmitter.Operation>(oldOperations.size());
        final var oldPcToNewPc = new HashMap<Integer, Integer>();

        var nextPc = 0;
        for (var i = 0; i < oldInstructions.size(); i++) {
            if (removeByIndex[i]) {
                continue;
            }
            oldPcToNewPc.put(oldPcByIndex[i], nextPc);
            newInstructions.add(oldInstructions.get(i));
            newOperations.add(oldOperations.get(i));
            nextPc += oldInstructions.get(i).encodedSize();
        }

        var changed = true;
        for (var i = 0; i < newInstructions.size(); i++) {
            final var instruction = newInstructions.get(i);
            if (!isJump(instruction.op())) {
                continue;
            }
            final var resolvedOldTarget = resolveRemovedJumpTarget(
                    instruction.immediate(),
                    removeByIndex,
                    oldIndexByPc,
                    oldInstructions);
            final var remappedTarget = oldPcToNewPc.get(resolvedOldTarget);
            if (remappedTarget == null) {
                throw new IllegalArgumentException(
                        "jump target cannot be remapped after optimization: target_pc=" + instruction.immediate());
            }
            if (remappedTarget == instruction.immediate()) {
                continue;
            }
            newInstructions.set(i, new IRVMInstruction(instruction.op(), remappedTarget));
            newOperations.set(i, remapJumpOperation(newOperations.get(i), instruction.op(), remappedTarget));
        }

        final var rewrittenFunction = new IRVMFunction(
                function.name(),
                function.paramSlots(),
                function.localSlots(),
                function.returnSlots(),
                function.maxStackSlots(),
                ReadOnlyList.wrap(newInstructions), function.metadata());
        final var rewrittenPlan = new BytecodeEmitter.FunctionPlan(
                functionPlan.name(),
                functionPlan.paramSlots(),
                functionPlan.localSlots(),
                functionPlan.returnSlots(),
                functionPlan.maxStackSlots(),
                ReadOnlyList.wrap(newOperations), functionPlan.metadata(), functionPlan.moduleName(), functionPlan.attribution(), functionPlan.semanticFacts());
        return new FunctionRewrite(rewrittenFunction, rewrittenPlan, changed);
    }

    private static int resolveRemovedJumpTarget(
            final int oldTargetPc,
            final boolean[] removeByIndex,
            final HashMap<Integer, Integer> oldIndexByPc,
            final List<IRVMInstruction> oldInstructions) {
        var currentTargetPc = oldTargetPc;
        final var visited = new HashSet<Integer>();
        while (visited.add(currentTargetPc)) {
            final var targetIndex = oldIndexByPc.get(currentTargetPc);
            if (targetIndex == null || !removeByIndex[targetIndex]) {
                return currentTargetPc;
            }
            final var targetInstruction = oldInstructions.get(targetIndex);
            if (targetInstruction.op() != IRVMOp.JMP) {
                return currentTargetPc;
            }
            currentTargetPc = targetInstruction.immediate();
        }
        return currentTargetPc;
    }

    private static BytecodeEmitter.Operation remapJumpOperation(
            final BytecodeEmitter.Operation operation,
            final IRVMOp jumpOp,
            final int targetPc) {
        final var span = operation == null ? null : operation.span();
        if (jumpOp == IRVMOp.JMP) {
            return BytecodeEmitter.Operation.jmp(targetPc, span).withAttribution(operation.attribution());
        }
        if (jumpOp == IRVMOp.JMP_IF_TRUE) {
            return BytecodeEmitter.Operation.jmpIfTrue(targetPc, span).withAttribution(operation.attribution());
        }
        if (jumpOp == IRVMOp.JMP_IF_FALSE) {
            return BytecodeEmitter.Operation.jmpIfFalse(targetPc, span).withAttribution(operation.attribution());
        }
        throw new IllegalArgumentException("unexpected jump op for remap: " + jumpOp.name());
    }

    private record FunctionRewrite(
            IRVMFunction function,
            BytecodeEmitter.FunctionPlan functionPlan,
            boolean changed) {
    }

    private static final class UnreachableInstructionEliminationPass implements IRVMPass {
        @Override
        public String name() {
            return "UnreachableInstructionEliminationPass";
        }

        @Override
        public IRVMProgram apply(final IRVMProgram input) {
            return transformProgram(input, this::rewriteFunction);
        }

        private FunctionRewrite rewriteFunction(
                final IRVMFunction function,
                final BytecodeEmitter.FunctionPlan functionPlan) {
            final var instructions = function.instructions().asList();
            if (instructions.isEmpty()) {
                return new FunctionRewrite(function, functionPlan, false);
            }

            final var pcs = pcByIndex(instructions);
            final var indexByPc = indexByPc(pcs);
            final var reachable = new boolean[instructions.size()];
            final var worklist = new ArrayDeque<Integer>();
            worklist.add(0);
            while (!worklist.isEmpty()) {
                final var index = worklist.removeFirst();
                if (index < 0 || index >= instructions.size() || reachable[index]) {
                    continue;
                }
                reachable[index] = true;
                final var instruction = instructions.get(index);
                if (instruction.op() == IRVMOp.HALT || instruction.op() == IRVMOp.TRAP || instruction.op() == IRVMOp.TRAP_CAUSE || instruction.op() == IRVMOp.RET) {
                    continue;
                }
                if (isJump(instruction.op())) {
                    final var targetIndex = indexByPc.get(instruction.immediate());
                    if (targetIndex != null) {
                        worklist.add(targetIndex);
                    }
                    if (instruction.op() == IRVMOp.JMP) {
                        continue;
                    }
                }
                final var fallthroughIndex = index + 1;
                if (fallthroughIndex < instructions.size()) {
                    worklist.add(fallthroughIndex);
                }
            }

            final var removeByIndex = new boolean[instructions.size()];
            var removedAny = false;
            for (var i = 0; i < instructions.size(); i++) {
                removeByIndex[i] = !reachable[i];
                if (removeByIndex[i]) {
                    removedAny = true;
                }
            }
            if (!removedAny) {
                return new FunctionRewrite(function, functionPlan, false);
            }
            return removeInstructionIndices(function, functionPlan, removeByIndex);
        }
    }

    private static final class NormalizeRedundantJumpTargetsPass implements IRVMPass {
        @Override
        public String name() {
            return "NormalizeRedundantJumpTargetsPass";
        }

        @Override
        public IRVMProgram apply(final IRVMProgram input) {
            return transformProgram(input, this::rewriteFunction);
        }

        private FunctionRewrite rewriteFunction(
                final IRVMFunction function,
                final BytecodeEmitter.FunctionPlan functionPlan) {
            final var instructions = new ArrayList<>(function.instructions().asList());
            final var operations = new ArrayList<>(functionPlan.operations().asList());
            final var indexByPc = indexByPc(pcByIndex(instructions));
            var changed = false;

            for (var i = 0; i < instructions.size(); i++) {
                final var instruction = instructions.get(i);
                if (!isJump(instruction.op())) {
                    continue;
                }
                final var normalizedTarget = normalizeJumpTarget(
                        instruction.immediate(),
                        instructions,
                        indexByPc);
                if (normalizedTarget == instruction.immediate()) {
                    continue;
                }
                changed = true;
                instructions.set(i, new IRVMInstruction(instruction.op(), normalizedTarget));
                operations.set(i, remapJumpOperation(operations.get(i), instruction.op(), normalizedTarget));
            }

            if (!changed) {
                return new FunctionRewrite(function, functionPlan, false);
            }
            return new FunctionRewrite(
                    new IRVMFunction(
                            function.name(),
                            function.paramSlots(),
                            function.localSlots(),
                            function.returnSlots(),
                            function.maxStackSlots(),
                            ReadOnlyList.wrap(instructions), function.metadata()),
                    new BytecodeEmitter.FunctionPlan(
                            functionPlan.name(),
                            functionPlan.paramSlots(),
                            functionPlan.localSlots(),
                            functionPlan.returnSlots(),
                            functionPlan.maxStackSlots(),
                            ReadOnlyList.wrap(operations), functionPlan.metadata(), functionPlan.moduleName(), functionPlan.attribution(), functionPlan.semanticFacts()),
                    true);
        }

        private int normalizeJumpTarget(
                final int targetPc,
                final List<IRVMInstruction> instructions,
                final HashMap<Integer, Integer> indexByPc) {
            var currentPc = targetPc;
            final var visited = new HashSet<Integer>();
            while (visited.add(currentPc)) {
                final var targetIndex = indexByPc.get(currentPc);
                if (targetIndex == null) {
                    return currentPc;
                }
                final var targetInstruction = instructions.get(targetIndex);
                if (targetInstruction.op() != IRVMOp.JMP) {
                    return currentPc;
                }
                currentPc = targetInstruction.immediate();
            }
            return currentPc;
        }
    }

    private static final class SimplifyJumpToNextPcPass implements IRVMPass {
        @Override
        public String name() {
            return "SimplifyJumpToNextPcPass";
        }

        @Override
        public IRVMProgram apply(final IRVMProgram input) {
            return transformProgram(input, this::rewriteFunction);
        }

        private FunctionRewrite rewriteFunction(
                final IRVMFunction function,
                final BytecodeEmitter.FunctionPlan functionPlan) {
            var currentFunction = function;
            var currentFunctionPlan = functionPlan;
            var changed = false;

            while (true) {
                final var instructions = currentFunction.instructions().asList();
                if (instructions.size() <= 1) {
                    break;
                }
                final var pcs = pcByIndex(instructions);
                final var removeByIndex = new boolean[instructions.size()];
                var removedAny = false;
                for (var i = 0; i < instructions.size() - 1; i++) {
                    final var instruction = instructions.get(i);
                    if (instruction.op() == IRVMOp.JMP && instruction.immediate() == pcs[i + 1]) {
                        removeByIndex[i] = true;
                        removedAny = true;
                    }
                }
                if (!removedAny) {
                    break;
                }

                final var rewritten = removeInstructionIndices(currentFunction, currentFunctionPlan, removeByIndex);
                currentFunction = rewritten.function();
                currentFunctionPlan = rewritten.functionPlan();
                changed = true;
            }

            return new FunctionRewrite(currentFunction, currentFunctionPlan, changed);
        }
    }
}
