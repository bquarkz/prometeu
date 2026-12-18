package p.studio.compiler.backend.registry;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.compiler.models.IRBackendExecutableFunction.InstructionKind.*;
import static p.studio.compiler.models.registry.IRRegistryInstruction.Kind.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.*;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.source.identifiers.*;

/** Neutral producer: no PBS type, spelling or collection binding reaches the backend. */
class IdentityHashingPipelineTest {
    private static final TypeRef LONG = TypeRef.builtin(0x11),
            BOOL = TypeRef.builtin(0x13),
            OWNER = new TypeRef("neutral:object"),
            VIEW = new TypeRef("neutral:view");
    private final List<IRBackendExecutableFunction.Instruction> code = new ArrayList<>();

    private void emit(IRBackendExecutableFunction.InstructionKind op, String label, Integer index) {
        code.add(
                new IRBackendExecutableFunction.Instruction(
                        op, null, null, null, null, null, label, null, index, null, null));
    }

    private void typed(IRRegistryInstruction.Kind op, TypeRef left, TypeRef right, int field) {
        code.add(
                new IRBackendExecutableFunction.Instruction(
                        REGISTRY,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new IRRegistryInstruction(op, left, right, null, field)));
    }

    @Test
    void identityEqualityRequiresTwoTypeOperands() {
        assertThrows(
                NullPointerException.class,
                () -> new IRRegistryInstruction(REF_IDENTITY_EQ, OWNER, null, null, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new IRRegistryInstruction(REF_IDENTITY_HASH, OWNER, VIEW, null, 0));
    }
}
