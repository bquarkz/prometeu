package p.studio.compiler.backend.irvm;

import java.util.Map;
import java.util.Set;

public final class IRVMProfileFeatureGate {
    private final Map<String, Set<IRVMOp>> allowedByProfile;

    public IRVMProfileFeatureGate() {
        this(Map.of(
                "core-v1", Set.of(
                        IRVMOp.HALT,
                        IRVMOp.TRAP,
                        IRVMOp.TRAP_CAUSE,
                        IRVMOp.RET,
                        IRVMOp.PUSH_CONST,
                        IRVMOp.POP,
                        IRVMOp.GET_GLOBAL,
                        IRVMOp.GET_LOCAL,
                        IRVMOp.SET_GLOBAL,
                        IRVMOp.SET_LOCAL,
                        IRVMOp.CALL,
                        IRVMOp.JMP,
                        IRVMOp.JMP_IF_TRUE,
                        IRVMOp.JMP_IF_FALSE,
                        IRVMOp.HOSTCALL,
                        IRVMOp.INTRINSIC,
                        IRVMOp.PUSH_BOOL,
                        IRVMOp.ADD,
                        IRVMOp.SUB,
                        IRVMOp.MUL,
                        IRVMOp.DIV,
                        IRVMOp.MOD,
                        IRVMOp.EQ,
                        IRVMOp.NEQ,
                        IRVMOp.LT,
                        IRVMOp.LTE,
                        IRVMOp.GT,
                        IRVMOp.GTE,
                        IRVMOp.AND,
                        IRVMOp.OR,
                        IRVMOp.NOT,
                        IRVMOp.NEG,
                        IRVMOp.ROM_ASSET, IRVMOp.ROM_READ_I32, IRVMOp.ROM_READ_STR, IRVMOp.ROM_READ_REF, IRVMOp.ROM_ARRAY_I32, IRVMOp.ROM_ARRAY_REF, IRVMOp.ROM_ARRAY_GET_REF, IRVMOp.ROM_ARRAY_LEN, IRVMOp.ROM_ARRAY_GET_I32, IRVMOp.ROM_MAP_STR_I32, IRVMOp.ROM_MAP_STR_REF, IRVMOp.ROM_MAP_FIND_REF, IRVMOp.ROM_MAP_FIND_I32, IRVMOp.PUSH_I32),
                "experimental-v1", Set.of(
                        IRVMOp.HALT,
                        IRVMOp.TRAP,
                        IRVMOp.TRAP_CAUSE,
                        IRVMOp.RET,
                        IRVMOp.PUSH_CONST,
                        IRVMOp.POP,
                        IRVMOp.GET_GLOBAL,
                        IRVMOp.GET_LOCAL,
                        IRVMOp.SET_GLOBAL,
                        IRVMOp.SET_LOCAL,
                        IRVMOp.CALL,
                        IRVMOp.JMP,
                        IRVMOp.JMP_IF_TRUE,
                        IRVMOp.JMP_IF_FALSE,
                        IRVMOp.HOSTCALL,
                        IRVMOp.INTRINSIC,
                        IRVMOp.PUSH_BOOL,
                        IRVMOp.ADD,
                        IRVMOp.SUB,
                        IRVMOp.MUL,
                        IRVMOp.DIV,
                        IRVMOp.MOD,
                        IRVMOp.EQ,
                        IRVMOp.NEQ,
                        IRVMOp.LT,
                        IRVMOp.LTE,
                        IRVMOp.GT,
                        IRVMOp.GTE,
                        IRVMOp.AND,
                        IRVMOp.OR,
                        IRVMOp.NOT,
                        IRVMOp.NEG,
                        IRVMOp.ROM_ASSET, IRVMOp.ROM_READ_I32, IRVMOp.ROM_READ_STR, IRVMOp.ROM_READ_REF, IRVMOp.ROM_ARRAY_I32, IRVMOp.ROM_ARRAY_REF, IRVMOp.ROM_ARRAY_GET_REF, IRVMOp.ROM_ARRAY_LEN, IRVMOp.ROM_ARRAY_GET_I32, IRVMOp.ROM_MAP_STR_I32, IRVMOp.ROM_MAP_STR_REF, IRVMOp.ROM_MAP_FIND_REF, IRVMOp.ROM_MAP_FIND_I32, IRVMOp.PUSH_I32,
                        IRVMOp.INTERNAL_EXT)));
    }

    IRVMProfileFeatureGate(final Map<String, Set<IRVMOp>> allowedByProfile) {
        this.allowedByProfile = allowedByProfile == null ? Map.of() : Map.copyOf(allowedByProfile);
    }

    public String normalizeProfile(final String profile) {
        return profile == null || profile.isBlank() ? "core-v1" : profile;
    }

    public boolean isSupportedProfile(final String profile) {
        return allowedByProfile.containsKey(normalizeProfile(profile));
    }

    public boolean isAllowed(
            final String profile,
            final IRVMOp op) {
        final var allowed = allowedByProfile.get(normalizeProfile(profile));
        return allowed != null && (allowed.contains(op) ||
                op.name().startsWith("REGISTRY_") && java.util.Arrays.stream(p.studio.compiler.models.registry.IRRegistryInstruction.Kind.values()).anyMatch(k -> k.opcode() == op.opcode()));
    }
}
