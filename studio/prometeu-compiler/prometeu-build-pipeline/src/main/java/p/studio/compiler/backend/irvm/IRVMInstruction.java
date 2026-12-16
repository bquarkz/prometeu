package p.studio.compiler.backend.irvm;

import java.util.Objects;

public record IRVMInstruction(IRVMOp op, Integer immediate, Integer secondImmediate) {
    public IRVMInstruction(IRVMOp op, Integer immediate) { this(op,immediate,null); }
    public IRVMInstruction {
        Objects.requireNonNull(op,"op");
        int count=(immediate==null?0:1)+(secondImmediate==null?0:1);
        if(op.name().startsWith("REGISTRY_")) {
            if(immediate==null || count*4!=op.immediateSize())
                throw new IllegalArgumentException("registry operand count differs from opcode layout");
        } else {
            if(secondImmediate!=null)
                throw new IllegalArgumentException("unexpected extra immediate");
            if((op.immediateSize()>0)!=(immediate!=null))
                throw new IllegalArgumentException("immediate differs from opcode layout: "+op.name());
        }
    }
    public int encodedSize() { return 2+op.immediateSize(); }
}
