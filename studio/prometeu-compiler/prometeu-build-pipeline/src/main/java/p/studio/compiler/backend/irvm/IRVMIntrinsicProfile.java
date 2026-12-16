package p.studio.compiler.backend.irvm;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Explicit schema-2 invocation metadata; compilation never consults a runtime CSV. */
public record IRVMIntrinsicProfile(int schemaVersion, String argNullable, String invocationModel,
        String scratchModel, String contextAccess, Integer costArgIndex, long costPerByte) {
    public IRVMIntrinsicProfile {
        if (schemaVersion != 2) throw new IllegalArgumentException("unsupported intrinsic schema: " + schemaVersion);
        Objects.requireNonNull(argNullable, "argNullable");
        parseNullable(argNullable);
        if (!Set.of("host_buffered_v1", "vm_owned_v1", "borrowed_inline_v1").contains(invocationModel)
                || !Set.of("existing_contract_v1", "none").contains(scratchModel)
                || !Set.of("host", "vm_state", "none").contains(contextAccess))
            throw new IllegalArgumentException("unsupported intrinsic invocation profile");
        boolean coherent = switch (invocationModel) {
            case "host_buffered_v1" -> scratchModel.equals("existing_contract_v1") && contextAccess.equals("host");
            case "vm_owned_v1" -> scratchModel.equals("existing_contract_v1") && contextAccess.equals("vm_state");
            case "borrowed_inline_v1" -> scratchModel.equals("none") && contextAccess.equals("none");
            default -> false;
        };
        if (!coherent || costArgIndex != null && costArgIndex < 0 || costPerByte < 0)
            throw new IllegalArgumentException("incoherent intrinsic invocation profile");
    }

    public List<Boolean> nullableArguments() { return parseNullable(argNullable); }

    private static List<Boolean> parseNullable(String mask) {
        if (mask.isEmpty()) return List.of();
        return Arrays.stream(mask.split("\\|", -1)).map(token -> switch (token) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("invalid nullable bit: " + token);
        }).toList();
    }

    public void validate(List<IRVMIntrinsicDefinition.Carrier> arguments,
            IRVMIntrinsicDefinition.CostModel costModel, boolean deterministic, boolean mayAllocate,
            boolean mutatesGuestState, long baseCost, long attemptCost, int maxAttempts) {
        var nullable = nullableArguments();
        if (nullable.size() != arguments.size()) throw new IllegalArgumentException("nullable mask width mismatch");
        for (int i=0; i<arguments.size(); i++)
            if (nullable.get(i) && arguments.get(i) != IRVMIntrinsicDefinition.Carrier.STRING
                    && arguments.get(i) != IRVMIntrinsicDefinition.Carrier.RANDOM)
                throw new IllegalArgumentException("nullable non-reference intrinsic argument");
        if (invocationModel.equals("borrowed_inline_v1") && (!deterministic || mayAllocate || mutatesGuestState))
            throw new IllegalArgumentException("incoherent borrowed intrinsic effects");
        switch (costModel) {
            case FIXED -> {
                if (costArgIndex != null || costPerByte != 0 || attemptCost != 0 || maxAttempts != 0)
                    throw new IllegalArgumentException("incoherent fixed cost model");
            }
            case RANDOM_REJECTION_V1 -> {
                if (!invocationModel.equals("vm_owned_v1") || costArgIndex != null || costPerByte != 0
                        || baseCost != 4 || attemptCost != 8 || maxAttempts != 64)
                    throw new IllegalArgumentException("unsupported random rejection parameters");
            }
            case ARGUMENT_UTF8_BYTES_V1 -> {
                if (!invocationModel.equals("borrowed_inline_v1") || costArgIndex == null
                        || costArgIndex != 0 || arguments.size() != 1
                        || arguments.get(costArgIndex) != IRVMIntrinsicDefinition.Carrier.STRING
                        || costPerByte != 1 || baseCost != 8 || attemptCost != 0 || maxAttempts != 0)
                    throw new IllegalArgumentException("unsupported UTF-8 argument cost parameters");
            }
        }
    }
}
