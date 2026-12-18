package p.studio.compiler.pbs.lowering;

import java.util.*;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsExecutableStackAnalyzer {

    int analyzeMaxStackSlots(
            final ReadOnlyList<IRBackendExecutableFunction.Instruction> instructions,
            final int returnSlots) {
        return analyze(instructions, returnSlots, false)[0];
    }

    int pendingStackSlots(ReadOnlyList<IRBackendExecutableFunction.Instruction> instructions) {
        return analyze(instructions, 0, true)[1];
    }

    private int[] analyze(
            ReadOnlyList<IRBackendExecutableFunction.Instruction> instructions,
            int returnSlots,
            boolean prefix) {
        if (instructions.isEmpty()) {
            return new int[] {Math.max(1, returnSlots), 0};
        }

        final var labelToIndex = new HashMap<String, Integer>();
        for (var i = 0; i < instructions.size(); i++) {
            final var instruction = instructions.get(i);
            if (instruction.kind() == IRBackendExecutableFunction.InstructionKind.LABEL) {
                if (labelToIndex.putIfAbsent(instruction.label(), i) != null) {
                    throw new ExecutableLoweringAnalysisException(
                            "duplicate label during stack analysis: " + instruction.label());
                }
            }
        }

        final var incomingHeightByInstruction = new HashMap<Integer, Integer>();
        final var worklist = new ArrayDeque<Integer>();
        final var visited = new HashSet<Integer>();
        incomingHeightByInstruction.put(0, 0);
        worklist.add(0);

        var maxHeight = 0;
        var tailHeight = 0;
        while (!worklist.isEmpty()) {
            final var index = worklist.removeFirst();
            visited.add(index);
            final var instruction = instructions.get(index);
            var outHeight = incomingHeightByInstruction.get(index);

            switch (instruction.kind()) {
                case ROM_MAP_FIND_I32, ROM_MAP_FIND_REF -> {
                    if (outHeight < 2)
                        throw new ExecutableLoweringAnalysisException(
                                "ROM map lookup requires a view and key");
                }
                case ROM_ARRAY_GET_I32, ROM_ARRAY_GET_REF -> {
                    if (outHeight < 2)
                        throw new ExecutableLoweringAnalysisException(
                                "ROM array read requires a view and index");
                    outHeight--;
                }
                case ROM_READ_I32,
                        ROM_READ_STR,
                        ROM_READ_REF,
                        ROM_ARRAY_I32,
                        ROM_ARRAY_REF,
                        ROM_MAP_STR_I32,
                        ROM_MAP_STR_REF,
                        ROM_ARRAY_LEN -> {
                    if (outHeight == 0)
                        throw new ExecutableLoweringAnalysisException(
                                "ROM field read requires a reference");
                }
                case ROM_ASSET,
                        PUSH_I32,
                        PUSH_I64,
                        PUSH_F64,
                        PUSH_BOOL,
                        PUSH_CONST,
                        PUSH_NULL,
                        GET_LOCAL,
                        GET_GLOBAL ->
                        outHeight += 1;
                case BUILTIN_CONST -> outHeight += instruction.expectedRetSlots();
                case POP, SET_LOCAL, SET_GLOBAL -> {
                    if (outHeight <= 0) {
                        throw new ExecutableLoweringAnalysisException(
                                "stack underflow at "
                                        + index
                                        + " "
                                        + instruction.kind().name().toLowerCase()
                                        + " "
                                        + instruction.span().getStart()
                                        + ": need=1 have="
                                        + outHeight);
                    }
                    outHeight -= 1;
                }
                case ADD, SUB, MUL, DIV, MOD, EQ, NEQ, LT, LTE, GT, GTE, AND, OR -> {
                    if (outHeight < 2) {
                        throw new ExecutableLoweringAnalysisException(
                                "stack underflow at "
                                        + instruction.kind().name().toLowerCase()
                                        + ": need=2 have="
                                        + outHeight);
                    }
                    outHeight -= 1;
                }
                case NOT, NEG -> {
                    if (outHeight <= 0) {
                        throw new ExecutableLoweringAnalysisException(
                                "stack underflow at "
                                        + index
                                        + " "
                                        + instruction.kind().name().toLowerCase()
                                        + " "
                                        + instruction.span().getStart()
                                        + ": need=1 have="
                                        + outHeight);
                    }
                }
                case REGISTRY, CALL_FUNC -> {
                    final var argSlots =
                            instruction.expectedArgSlots() == null
                                    ? 0
                                    : instruction.expectedArgSlots();
                    final var retSlots =
                            instruction.expectedRetSlots() == null
                                    ? 0
                                    : instruction.expectedRetSlots();
                    if (outHeight < argSlots) {
                        throw new ExecutableLoweringAnalysisException(
                                "stack underflow at call_func: need=%d have=%d"
                                        .formatted(argSlots, outHeight));
                    }
                    outHeight = outHeight - argSlots + retSlots;
                }
                case CALL_HOST -> {
                    final var argSlots =
                            instruction.hostCall() == null ? 0 : instruction.hostCall().argSlots();
                    final var retSlots =
                            instruction.hostCall() == null ? 0 : instruction.hostCall().retSlots();
                    if (outHeight < argSlots) {
                        throw new ExecutableLoweringAnalysisException(
                                "stack underflow at call_host: need=%d have=%d"
                                        .formatted(argSlots, outHeight));
                    }
                    outHeight = outHeight - argSlots + retSlots;
                }
                case CALL_INTRINSIC -> {
                    final var argSlots =
                            instruction.expectedArgSlots() == null
                                    ? 0
                                    : instruction.expectedArgSlots();
                    final var retSlots =
                            instruction.expectedRetSlots() == null
                                    ? 0
                                    : instruction.expectedRetSlots();
                    if (outHeight < argSlots) {
                        throw new ExecutableLoweringAnalysisException(
                                "stack underflow at call_intrinsic: need=%d have=%d"
                                        .formatted(argSlots, outHeight));
                    }
                    outHeight = outHeight - argSlots + retSlots;
                }
                case HALT, TRAP, TRAP_CAUSE, LABEL, JMP, RET -> {}
                case JMP_IF_TRUE, JMP_IF_FALSE -> {
                    if (outHeight <= 0) {
                        throw new ExecutableLoweringAnalysisException(
                                "conditional jump requires stack height > 0");
                    }
                    outHeight -= 1;
                }
            }

            maxHeight = Math.max(maxHeight, outHeight);
            if (instruction.kind() == IRBackendExecutableFunction.InstructionKind.RET
                    || instruction.kind() == IRBackendExecutableFunction.InstructionKind.TRAP
                    || instruction.kind() == IRBackendExecutableFunction.InstructionKind.TRAP_CAUSE
                    || instruction.kind() == IRBackendExecutableFunction.InstructionKind.HALT) {
                continue;
            }

            final var successors = new ArrayList<Integer>(2);
            if (instruction.kind() == IRBackendExecutableFunction.InstructionKind.JMP
                    || instruction.kind() == IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE
                    || instruction.kind()
                            == IRBackendExecutableFunction.InstructionKind.JMP_IF_FALSE) {
                final var targetIndex = labelToIndex.get(instruction.targetLabel());
                if (targetIndex == null) {
                    if (!prefix)
                        throw new ExecutableLoweringAnalysisException(
                                "missing jump target label: " + instruction.targetLabel());
                }
                if (targetIndex != null) successors.add(targetIndex);
                if (instruction.kind() == IRBackendExecutableFunction.InstructionKind.JMP) {
                    if (targetIndex != null)
                        mergeIncomingHeights(
                                incomingHeightByInstruction, worklist, targetIndex, outHeight);
                    continue;
                }
            }

            final var nextIndex = index + 1;
            if (nextIndex >= instructions.size()) {
                if (prefix) {
                    tailHeight = outHeight;
                    continue;
                }
                throw new ExecutableLoweringAnalysisException(
                        "reachable path ends without terminal instruction");
            }
            successors.add(nextIndex);
            for (final var successor : successors) {
                mergeIncomingHeights(incomingHeightByInstruction, worklist, successor, outHeight);
            }
        }

        if (!prefix && !visited.contains(instructions.size() - 1)) {
            throw new ExecutableLoweringAnalysisException(
                    "entrypoint does not reach function tail");
        }
        return new int[] {Math.max(1, Math.max(maxHeight, returnSlots)), tailHeight};
    }

    private void mergeIncomingHeights(
            final Map<Integer, Integer> incomingHeightByInstruction,
            final ArrayDeque<Integer> worklist,
            final int targetIndex,
            final int newHeight) {
        final var existingHeight = incomingHeightByInstruction.get(targetIndex);
        if (existingHeight == null) {
            incomingHeightByInstruction.put(targetIndex, newHeight);
            worklist.add(targetIndex);
            return;
        }
        if (existingHeight != newHeight) {
            throw new ExecutableLoweringAnalysisException(
                    "stack mismatch at join: existing=%d new=%d"
                            .formatted(existingHeight, newHeight));
        }
    }

    static final class ExecutableLoweringAnalysisException extends RuntimeException {
        private ExecutableLoweringAnalysisException(final String message) {
            super(message);
        }
    }
}
