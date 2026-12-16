package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import p.studio.compiler.backend.bytecode.BytecodeModule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class IRVMIntrinsicRegistryParityTest {
    private static final String RESOURCE = "/runtime-catalog/compiler/";
    private static final String HEADER = "final_id_hex,final_id_dec,canonical_name,canonical_version,owner,name,arg_slots,ret_slots,arg_layout,ret_layout,deterministic,may_allocate,parameter_names,cost_cycles,mutates_guest_state,cost_model,attempt_cost_cycles,max_attempts,schema_version,arg_nullable,invocation_model,scratch_model,context_access,cost_arg_index,cost_per_byte";

    @Test
    void completeManualDefinitionsMatchIndependentlyPublishedProviderRows() throws Exception {
        var lines = text("INTRINSICS.csv").lines().toList();
        assertEquals(HEADER, lines.getFirst());
        assertEquals(109, lines.size());
        var actual = new ArrayList<String>();
        var ids = new HashSet<Integer>();
        var identities = new HashSet<String>();
        for (var d : IRVMIntrinsicDefinition.values()) {
            assertTrue(ids.add(d.finalId()));
            assertTrue(identities.add(d.canonicalIdentity()));
            assertSame(d, IRVMIntrinsicRegistry.requireById(d.finalId()));
            assertSame(d, IRVMIntrinsicRegistry.resolve(d.canonicalName(), d.canonicalVersion()).orElseThrow());
            actual.add(String.join(",", "0x%04X".formatted(d.finalId()), Integer.toUnsignedString(d.finalId()),
                    d.canonicalName(), Long.toString(d.canonicalVersion()), d.owner(), d.intrinsicName(),
                    Integer.toString(d.argSlots()), Integer.toString(d.retSlots()), d.argLayout(), d.retLayout(),
                    Boolean.toString(d.deterministic()), Boolean.toString(d.mayAllocate()), d.parameterNames(),
                    Long.toString(d.costCycles()), Boolean.toString(d.mutatesGuestState()), d.costModel().token(),
                    Long.toString(d.attemptCostCycles()), Integer.toString(d.maxAttempts()),
                    Integer.toString(d.profile().schemaVersion()), d.profile().argNullable(),
                    d.profile().invocationModel(), d.profile().scratchModel(), d.profile().contextAccess(),
                    d.profile().costArgIndex()==null?"":Integer.toString(d.profile().costArgIndex()),
                    Long.toString(d.profile().costPerByte())));
        }
        assertEquals(lines.subList(1, lines.size()), actual);
    }

    @Test
    void completeConstantGroupsMatchProviderCarriersAndExactBits() throws Exception {
        var lines = text("BUILTIN_CONSTANTS.csv").lines().toList();
        assertEquals("target,name,version,slot,carrier,bits_or_value", lines.getFirst());
        var actual = new ArrayList<String>();
        var identities = new HashSet<String>();
        for (var d : IRVMBuiltinConstantDefinition.values()) {
            assertTrue(identities.add(d.target() + "." + d.constantName() + "@" + d.version()));
            assertSame(d, IRVMBuiltinConstantDefinition.resolve(d.target(), d.constantName(), d.version()).orElseThrow());
            var values = d.materialize();
            assertEquals(d.slots().size(), values.size());
            for (int index = 0; index < d.slots().size(); index++) {
                var slot = d.slots().get(index);
                var value = values.get(index);
                String bits;
                if (value instanceof BytecodeModule.Float64Constant f) {
                    assertEquals(slot.bitsOrValue(), Double.doubleToRawLongBits(f.value()));
                    bits = "0x%016X".formatted(Double.doubleToRawLongBits(f.value()));
                } else {
                    bits = Long.toString(((BytecodeModule.Int64Constant) value).value());
                }
                actual.add(String.join(",", d.target(), d.constantName(), Long.toString(d.version()),
                        Integer.toString(index), slot.carrier().token(), bits));
            }
        }
        assertEquals(15, identities.size());
        assertEquals(16, actual.size());
        assertEquals(lines.subList(1, lines.size()), actual);
        assertTrue(IRVMIntrinsicRegistry.resolve("vec2.zero", 1).isEmpty());
        assertTrue(IRVMIntrinsicRegistry.resolve("mathf.pi", 1).isEmpty());
        assertTrue(IRVMBuiltinConstantDefinition.resolve("mathf", "pi", 2).isEmpty());
    }

    @Test
    void provenanceMatchesPackagedCatalogBytesWithoutRuntimeCheckout() throws Exception {
        var properties = new Properties();
        try (var input = getClass().getResourceAsStream(RESOURCE + "runtime-catalog.properties")) {
            assertNotNull(input);
            properties.load(input);
        }
        assertEquals("dcf6561ea73446e0a3e1cf1c73eda20923b38df0", properties.getProperty("runtime.revision"));
        for (var name : List.of("INTRINSICS.csv", "BUILTIN_CONSTANTS.csv")) {
            assertEquals(properties.getProperty(name + ".sha256"),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(name))));
        }
    }

    @Test
    void changedInputAbiAndRemovedEndpointIdsCannotResolve() {
        var x = IRVMIntrinsicRegistry.resolve("input.touch.x", 1).orElseThrow();
        assertEquals(0x2134, x.finalId());
        assertDoesNotThrow(() -> x.validateSignature(0, 1));
        assertThrows(IllegalArgumentException.class, () -> x.validateSignature(1, 1));
        assertThrows(IllegalArgumentException.class, () -> x.validateSignature(0, 0));
        assertThrows(IllegalArgumentException.class, () -> x.validateSignature(null, 1));
        assertTrue(IRVMIntrinsicRegistry.resolve("input.pad", 1).isEmpty());
        assertTrue(IRVMIntrinsicRegistry.resolve("input.touch.x", 2).isEmpty());
        for (int id : new int[]{0x2000, 0x2001, 0x2010, 0x201b, 0x2020, 0x2021, 0x2022, 0x2030, 0x2033, 0xffff}) {
            assertThrows(IllegalArgumentException.class, () -> IRVMIntrinsicRegistry.requireById(id));
        }
        assertThrows(IllegalArgumentException.class, () -> IRVMIntrinsicDefinition.Carrier.fromToken("int"));
        assertThrows(IllegalArgumentException.class, () -> IRVMIntrinsicDefinition.Carrier.fromToken("builtin:input.pad"));
        assertThrows(IllegalArgumentException.class, () -> IRVMIntrinsicDefinition.parseLayout("Float|"));
    }

    @Test
    void deterministicRandomStillMutatesAndRangeHasAttemptCosts() {
        for (int id = 0x4000; id <= 0x4003; id++) {
            var d = IRVMIntrinsicRegistry.requireById(id);
            assertTrue(d.deterministic());
            assertTrue(d.mutatesGuestState());
            assertEquals(id == 0x4000, d.mayAllocate());
        }
        var range = IRVMIntrinsicRegistry.requireById(0x4003);
        assertEquals(IRVMIntrinsicDefinition.CostModel.RANDOM_REJECTION_V1, range.costModel());
        assertEquals(4, range.costCycles());
        assertEquals(8, range.attemptCostCycles());
        assertEquals(64, range.maxAttempts());
    }

    private byte[] bytes(String name) throws IOException {
        try (var stream = getClass().getResourceAsStream(RESOURCE + name)) {
            assertNotNull(stream, "missing packaged provider artifact " + name);
            return stream.readAllBytes();
        }
    }
    private String text(String name) throws IOException { return new String(bytes(name), StandardCharsets.UTF_8); }
}
