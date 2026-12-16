package p.studio.compiler.backend.irvm;

import p.studio.utilities.structures.ReadOnlyList;

import java.util.Objects;

public record IRVMFunction(
        String name,
        int paramSlots,
        int localSlots,
        int returnSlots,
        int maxStackSlots,
        ReadOnlyList<IRVMInstruction> instructions,
        p.studio.compiler.models.registry.IRRegistry.FunctionMetadata metadata) {
    public IRVMFunction(
        String name,
        int paramSlots,
        int localSlots,
        int returnSlots,
        int maxStackSlots,
        ReadOnlyList<IRVMInstruction> instructions) {
        this(name, paramSlots, localSlots, returnSlots, maxStackSlots, instructions, paramSlots == 0 && returnSlots == 0 ? p.studio.compiler.models.registry.IRRegistry.FunctionMetadata.empty() : null);
    }

    public IRVMFunction {
        Objects.requireNonNull(name, "name");
        instructions = instructions == null ? ReadOnlyList.empty() : instructions;
    }
}

