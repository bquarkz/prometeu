package p.studio.compiler.models.registry;

import java.util.Objects;
import p.studio.compiler.source.identifiers.CallableId;

/** Semantic Registry operands before image linking. No frontend syntax is exposed. */
public record IRRegistryInstruction(
        Kind kind,
        IRRegistry.TypeRef type,
        IRRegistry.TypeRef targetType,
        CallableId function,
        int member) {
    public enum Kind {
        MAKE_CLOSURE(0x52),
        CALL_CLOSURE(0x53),
        GET_CAPTURE(0x57),
        CALL_TRAIT(0x58),
        DYN_PACK(0x90),
        DYN_UNPACK(0x91),
        DYN_CAN_UNPACK(0x92),
        REF_IS_EXACT(0x93),
        REF_IMPLEMENTS(0x94),
        REF_TO_TRAIT(0x95),
        REF_CAST(0x96),
        REF_IDENTITY_HASH(0x97),
        REF_IDENTITY_EQ(0x98),
        STRUCT_NEW(0xa0),
        STRUCT_GET(0xa1),
        STRUCT_SET(0xa2),
        ARRAY_NEW(0xa3),
        ARRAY_LEN(0xa4),
        ARRAY_GET(0xa5),
        ARRAY_SET(0xa6),
        ARRAY_COPY(0xa9);
        private final int opcode;

        Kind(int opcode) {
            this.opcode = opcode;
        }

        public int opcode() {
            return opcode;
        }
    }

    public IRRegistryInstruction {
        Objects.requireNonNull(kind);
        if (member < 0) throw new IllegalArgumentException("negative member index");
        if (kind != Kind.GET_CAPTURE) Objects.requireNonNull(type, "type");
        if (kind == Kind.MAKE_CLOSURE) {
            Objects.requireNonNull(function, "function");
            function.getIndex();
        } else if (function != null)
            throw new IllegalArgumentException("unexpected function operand");
        boolean pair =
                (kind.opcode() >= 0x93 && kind.opcode() <= 0x96) || kind == Kind.REF_IDENTITY_EQ;
        if (pair) Objects.requireNonNull(targetType, "targetType");
        else if (targetType != null) throw new IllegalArgumentException("unexpected target type");
        if (kind == Kind.GET_CAPTURE && type != null)
            throw new IllegalArgumentException("capture index is not a TypeId");
    }
}
