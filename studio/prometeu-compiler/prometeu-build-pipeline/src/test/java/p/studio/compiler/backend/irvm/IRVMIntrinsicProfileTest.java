package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static p.studio.compiler.backend.irvm.IRVMIntrinsicDefinition.Carrier.*;
import static p.studio.compiler.backend.irvm.IRVMIntrinsicDefinition.CostModel.*;

class IRVMIntrinsicProfileTest {
    private static IRVMIntrinsicProfile borrowed(String mask,Integer index,long bytes) {
        return new IRVMIntrinsicProfile(2,mask,"borrowed_inline_v1","none","none",index,bytes);
    }
    @Test void perEntryStringAdmissionAndVariableCostsAreExplicit() {
        assertEquals(List.of(true),IRVMIntrinsicDefinition.HASH_STRING.nullableArguments());
        assertEquals(List.of(false),IRVMIntrinsicDefinition.COLOR_HTML_RGBA.nullableArguments());
        var profile=IRVMIntrinsicDefinition.HASH_STRING.profile();
        assertEquals(0,profile.costArgIndex()); assertEquals(1,profile.costPerByte());
        assertEquals(ARGUMENT_UTF8_BYTES_V1,IRVMIntrinsicDefinition.HASH_STRING.costModel());
        assertEquals(8,IRVMIntrinsicDefinition.HASH_STRING.costCycles());
        assertEquals("vm_owned_v1",IRVMIntrinsicDefinition.RANDOM_RANGE.profile().invocationModel());
        assertEquals("host_buffered_v1",IRVMIntrinsicDefinition.VEC2_DOT.profile().invocationModel());
    }
    @Test void scalarMathUsesBorrowedInlineWithoutChangingOtherFamilies() {
        var math = java.util.Arrays.stream(IRVMIntrinsicDefinition.values())
                .filter(d -> d.finalId() >= 0x3000 && d.finalId() <= 0x3019).toList();
        assertEquals(26, math.size());
        for (var entry : math) {
            assertEquals("borrowed_inline_v1", entry.profile().invocationModel());
            assertEquals("none", entry.profile().scratchModel());
            assertEquals("none", entry.profile().contextAccess());
            assertTrue(entry.nullableArguments().stream().noneMatch(Boolean::booleanValue));
        }
        assertEquals("host_buffered_v1", IRVMIntrinsicDefinition.VEC2_DOT.profile().invocationModel());
        assertEquals("vm_owned_v1", IRVMIntrinsicDefinition.RANDOM_RANGE.profile().invocationModel());
    }
    @Test void unsupportedSchemaProfilesMasksAndModelsAreRefused() {
        for(int schema:new int[]{0,1,3})
            assertThrows(IllegalArgumentException.class,()->new IRVMIntrinsicProfile(schema,"false","borrowed_inline_v1","none","none",null,0));
        for(String mask:List.of("True","1","false|","|false"))
            assertThrows(IllegalArgumentException.class,()->borrowed(mask,null,0));
        assertThrows(IllegalArgumentException.class,()->new IRVMIntrinsicProfile(2,"false","future","none","none",null,0));
        assertThrows(IllegalArgumentException.class,()->new IRVMIntrinsicProfile(2,"false","borrowed_inline_v1","existing_contract_v1","none",null,0));
        assertThrows(IllegalArgumentException.class,()->new IRVMIntrinsicProfile(2,"false","vm_owned_v1","existing_contract_v1","host",null,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("false",-1,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("false",null,-1));
        assertThrows(IllegalArgumentException.class,()->IRVMIntrinsicDefinition.CostModel.fromToken("future"));
    }
    @Test void incoherentWidthsNullabilityEffectsAndCostParametersAreRefused() {
        assertThrows(IllegalArgumentException.class,()->borrowed("",null,0).validate(List.of(INT64),FIXED,true,false,false,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("true",null,0).validate(List.of(INT64),FIXED,true,false,false,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("false",null,0).validate(List.of(INT64),FIXED,true,true,false,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("false",null,0).validate(List.of(INT64),FIXED,true,false,true,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("false",0,1).validate(List.of(STRING),FIXED,true,false,false,8,0,0));
        for(Integer index:new Integer[]{null,1})
            assertThrows(IllegalArgumentException.class,()->borrowed("true",index,1).validate(List.of(STRING),ARGUMENT_UTF8_BYTES_V1,true,false,false,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("false",0,1).validate(List.of(INT64),ARGUMENT_UTF8_BYTES_V1,true,false,false,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("true",0,0).validate(List.of(STRING),ARGUMENT_UTF8_BYTES_V1,true,false,false,8,0,0));
        assertThrows(IllegalArgumentException.class,()->borrowed("true",0,1).validate(List.of(STRING),ARGUMENT_UTF8_BYTES_V1,true,false,false,8,1,1));
        var random=IRVMIntrinsicDefinition.RANDOM_RANGE.profile();
        assertThrows(IllegalArgumentException.class,()->random.validate(List.of(RANDOM,INT64,INT64),RANDOM_REJECTION_V1,true,false,true,4,8,65));
    }
}
