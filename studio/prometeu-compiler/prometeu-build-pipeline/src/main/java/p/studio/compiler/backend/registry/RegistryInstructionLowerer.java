package p.studio.compiler.backend.registry;

import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.models.registry.IRRegistryInstruction;
import p.studio.compiler.backend.irvm.*;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.utilities.structures.ReadOnlyList;
import java.util.Map;

public final class RegistryInstructionLowerer {
    private RegistryInstructionLowerer() {}
    public static IRVMInstruction lower(IRRegistryInstruction instruction, LinkedRegistry registry,
            IRBackendExecutableFunction current, ReadOnlyList<IRBackendExecutableFunction> functions, Map<CallableId,Integer> functionIds) {
        int first=instruction.type()==null?instruction.member():registry.id(instruction.type()).index();
        Integer second=null;int pops=0,pushes=0;
        var body=instruction.type()==null?null:registry.type(instruction.type()).body();
        switch(instruction.kind()) {
            case MAKE_CLOSURE -> {
                if(!(body instanceof Fn type))throw new IllegalArgumentException("closure type must be Fn");
                var target=functionIds.get(instruction.function());if(target==null)throw new IllegalArgumentException("undefined closure function");
                var metadata=functions.get(target).metadata();
                if(metadata==null||!registry.sameSignature(type.signature(),metadata.signature()))throw new IllegalArgumentException("closure signature mismatch");
                for(var capture:metadata.captures())pops=Math.addExact(pops,registry.width(capture));
                second=first;first=target;pushes=1;
            }
            case CALL_CLOSURE -> {
                if(!(body instanceof Fn type))throw new IllegalArgumentException("call type must be Fn");
                pops=registry.parameterSlots(type.signature())+1;pushes=registry.resultSlots(type.signature());
            }
            case GET_CAPTURE -> {if(instruction.member()>=current.metadata().captures().size())throw new IllegalArgumentException("capture index");pushes=registry.width(current.metadata().captures().get(instruction.member()));}
            case CALL_TRAIT -> {
                if(!(body instanceof Trait trait)||instruction.member()>=trait.methods().size())throw new IllegalArgumentException("trait/method operand");
                var signature=trait.methods().get(instruction.member()).signature();second=instruction.member();pops=registry.parameterSlots(signature)+2;pushes=registry.resultSlots(signature);
            }
            case DYN_PACK -> {pops=registry.width(instruction.type());pushes=2;}
            case DYN_UNPACK -> {pops=2;pushes=registry.width(instruction.type());}
            case DYN_CAN_UNPACK -> {pops=2;pushes=1;}
            case REF_IS_EXACT,REF_IMPLEMENTS,REF_TO_TRAIT,REF_CAST -> {
                if(!(body instanceof Struct||body instanceof Array||body instanceof Trait))throw new IllegalArgumentException("reference source category");
                var target=registry.type(instruction.targetType()).body();boolean trait=instruction.kind()==IRRegistryInstruction.Kind.REF_IMPLEMENTS||instruction.kind()==IRRegistryInstruction.Kind.REF_TO_TRAIT;
                if(trait?!(target instanceof Trait):!(target instanceof Struct||target instanceof Array))throw new IllegalArgumentException("reference target category");
                second=registry.id(instruction.targetType()).index();pops=registry.width(instruction.type());pushes=instruction.kind()==IRRegistryInstruction.Kind.REF_TO_TRAIT?2:1;
            }
            case REF_IDENTITY_HASH,REF_IDENTITY_EQ -> {
                if(!identitySource(body))throw new IllegalArgumentException("identity source category");
                pops=registry.width(instruction.type());pushes=1;
                if(instruction.kind()==IRRegistryInstruction.Kind.REF_IDENTITY_EQ) {
                    if(!identitySource(registry.type(instruction.targetType()).body()))throw new IllegalArgumentException("identity right category");
                    pops=Math.addExact(pops,registry.width(instruction.targetType()));
                    second=registry.id(instruction.targetType()).index();
                }
            }
            case STRUCT_NEW,STRUCT_GET,STRUCT_SET -> {
                if(!(body instanceof Struct struct))throw new IllegalArgumentException("Struct category required");
                if(instruction.kind()==IRRegistryInstruction.Kind.STRUCT_NEW)pushes=1;
                else {
                    if(instruction.member()>=struct.fields().size())throw new IllegalArgumentException("field index");
                    second=instruction.member();int width=registry.width(struct.fields().get(instruction.member()).type());
                    pops=instruction.kind()==IRRegistryInstruction.Kind.STRUCT_SET?1+width:1;pushes=instruction.kind()==IRRegistryInstruction.Kind.STRUCT_GET?width:0;
                }
            }
            case ARRAY_COPY -> {
                if (!(body instanceof Array)) throw new IllegalArgumentException("Array category required");
                pops=5;
            }
            case ARRAY_NEW,ARRAY_LEN,ARRAY_GET,ARRAY_SET -> {
                if(!(body instanceof Array array))throw new IllegalArgumentException("Array category required");
                int width=registry.width(array.element());
                switch(instruction.kind()) {case ARRAY_NEW,ARRAY_LEN->{pops=1;pushes=1;}case ARRAY_GET->{pops=2;pushes=width;}case ARRAY_SET->pops=2+width;default->throw new AssertionError();}
            }
        }
        int bytes=second==null?4:8;
        return new IRVMInstruction(new IRVMOp("REGISTRY_"+instruction.kind(),instruction.kind().opcode(),bytes,pops,pushes,false,false,false),first,second);
    }
    private static boolean identitySource(TypeBody body) {
        return body instanceof Struct||body instanceof Array||body instanceof Fn||body instanceof Trait
                ||body instanceof Builtin builtin&&builtin.id()==0x16;
    }
}
