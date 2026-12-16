package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IRVMInstructionTest {
    @Test void retainedRegistryImmediatesMustStartWithTheFirstOperand() {
        var arrayLen=new IRVMOp("REGISTRY_ARRAY_LEN",0xa4,4,1,1,false,false,false);
        assertThrows(IllegalArgumentException.class,()->new IRVMInstruction(arrayLen,null,7));
        assertThrows(IllegalArgumentException.class,()->new IRVMInstruction(arrayLen,null));
        assertEquals(6,new IRVMInstruction(arrayLen,7).encodedSize());
        var field=new IRVMOp("REGISTRY_STRUCT_GET",0xa1,8,1,1,false,false,false);
        assertThrows(IllegalArgumentException.class,()->new IRVMInstruction(field,7));
        assertEquals(10,new IRVMInstruction(field,7,2).encodedSize());
    }
}
