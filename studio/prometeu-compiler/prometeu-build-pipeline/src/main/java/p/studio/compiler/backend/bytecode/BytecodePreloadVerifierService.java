package p.studio.compiler.backend.bytecode;

import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.backend.registry.LinkedRegistry;
import p.studio.compiler.backend.irvm.IRVMIntrinsicRegistry;
import p.studio.compiler.backend.irvm.IRVMIntrinsicDefinition.Carrier;
import p.studio.compiler.models.registry.IRRegistry.*;
import java.nio.*;
import java.util.*;

/** Producer verification. Native binding and final admission remain loader responsibilities. */
public class BytecodePreloadVerifierService {
    public void verify(BytecodeModule module) {
        try { verifyRegistry(module); }
        catch (IllegalArgumentException | ArithmeticException error) {
            throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_VERIFY_REGISTRY_INVALID, error.getMessage(),
                    FailureKind.INTERNAL_FAILURE, Map.of());
        }
    }
    private void verifyRegistry(BytecodeModule module) {
        Objects.requireNonNull(module);
        // Validate the complete declarative schema without accepting an old slot-only image.
        module.serialize();
        var registry=LinkedRegistry.link(module.registry());
        var intrinsicIds = new HashSet<Integer>();
        for (var signature : module.intrinsicSignatures()) {
            check(intrinsicIds.add(signature.id()), "duplicate intrinsic signature");
            IRVMIntrinsicRegistry.requireById(signature.id()).validateSignature(signature.argumentSlots(), signature.resultSlots());
        }
        var used=new boolean[module.syscalls().size()];
        for(int i=0;i<module.functions().size();i++)verifyFunction(module,registry,i,used);
        for(int i=0;i<used.length;i++)check(used[i],"unused syscall declaration "+i);
    }
    private record Instruction(int pc,int opcode,int first,int second,int next) {}
    private void verifyFunction(BytecodeModule m,LinkedRegistry r,int index,boolean[] used) {
        var f=m.functions().get(index);byte[] code=m.code();int start=f.codeOffset(),end=start+f.codeLen();
        var instructions=new TreeMap<Integer,Instruction>();
        for(int pc=start;pc<end;) {
            check(pc+2<=end,"truncated opcode");int op=u16(code,pc);
            if(op==0x70)throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_LINKAGE_RAW_SYSCALL_IN_PRELOAD,"raw SYSCALL in producer image");int size=BytecodeOpcodeLayout.sizeForOpcode(op);check((long)pc+size<=end,"truncated instruction");
            int a=size>=6?i32(code,pc+2):0,b=size>=10?i32(code,pc+6):0;
            var instruction=new Instruction(pc,op,a,b,pc+size);instructions.put(pc,instruction);
            switch(op) {
                case 0x06 -> check(u16(code,pc+2)!=0,"reserved trap cause");
                case 0x10 -> check(a>=0&&a<m.constPool().size(),"constant index");
                case 0x16 -> check(code[pc+2]==0||code[pc+2]==1,"Boolean immediate");
                case 0x15 -> check(Double.isFinite(Double.longBitsToDouble(ByteBuffer.wrap(code,pc+2,8).order(ByteOrder.LITTLE_ENDIAN).getLong())),"nonfinite PushF64");
                case 0x18,0x40,0x41 -> check(a>=0,"negative count/index");
                case 0x42,0x43 -> check(a>=0&&(long)a<f.paramSlots()+f.localSlots(),"local index");
                case 0x50 -> {check(a>=0&&a<m.functions().size(),"FunctionId");check(m.functions().get(a).metadata().captures().isEmpty(),"direct call into capturing function");}
                case 0x71 -> {check(a>=0&&a<m.syscalls().size(),"HOSTCALL declaration index");used[a]=true;}
                case 0x72 -> {
                    IRVMIntrinsicRegistry.requireById(a);
                    check(m.intrinsicSignatures().stream().anyMatch(n->n.id()==a),"intrinsic signature required");
                }
                case 0x52 -> {check(a>=0&&a<m.functions().size(),"closure FunctionId");var target=m.functions().get(a).metadata();var fn=fn(r,b);check(r.sameSignature(fn.signature(),target.signature()),"closure signature");}
                case 0x53 -> fn(r,a);
                case 0x57 -> check(a>=0&&a<f.metadata().captures().size(),"capture index");
                case 0x58 -> method(r,a,b);
                case 0x90,0x91,0x92 -> type(r,a);
                case 0x93,0x94,0x95,0x96 -> {var src=type(r,a).body();var dst=type(r,b).body();check(src instanceof Struct||src instanceof Array||src instanceof Trait,"reference source category");check(op==0x94||op==0x95?dst instanceof Trait:dst instanceof Struct||dst instanceof Array,"reference target category");}
                case 0x97,0x98 -> {identitySource(r,a);if(op==0x98)identitySource(r,b);}
                case 0xa0 -> check(type(r,a).body() instanceof Struct,"Struct category");
                case 0xa1,0xa2 -> field(r,a,b);
                case 0xa3,0xa4,0xa5,0xa6,0xa9 -> array(r,a);
                default -> { }
            }
            pc+=size;
        }
        for(var instruction:instructions.values())if(instruction.opcode()>=2&&instruction.opcode()<=4) {
            // Jump operands are absolute offsets within the current function.
            long target=(long)start+instruction.first();
            check(target>=start&&target<=end&&(target==end||instructions.containsKey((int)target)),"jump outside function or into immediate");
        }
        analyze(m,r,index,instructions,end);
    }
    private record Fact(String carrier,Integer type,int component,int width,Long origin,Long integer) {
        Fact(String carrier,Integer type,int component,int width) {this(carrier,type,component,width,null,null);}
        static final Fact UNKNOWN=new Fact("?",null,0,1),NULL=new Fact("null",null,0,1);
    }
    private static final class State {
        Fact[] locals;ArrayList<Fact> stack;
        State(Fact[] locals,ArrayList<Fact> stack){this.locals=locals;this.stack=stack;}
        State copy(){return new State(locals.clone(),new ArrayList<>(stack));}
    }
    private List<Fact> facts(LinkedRegistry r,TypeRef ref) {
        int id=r.id(ref).index(),width=r.width(ref);var body=r.type(ref).body();String carrier;
        if(body instanceof Builtin b)carrier=switch(b.id()){case 1,3,0x11->"i64";case 2,0x12->"f64";case 0x10->"i32";case 0x13->"bool";case 0x14->"string";case 0x15->"?";case 0x17->"rom";case 0x18->"rom_array";case 0x1A->"rom_ref_array";case 0x19->"rom_map";case 0x1B->"rom_ref_map";case 0x1C->"native_ref";default->"ref";};
        else carrier=body instanceof Trait?"?":"ref";
        var result=new ArrayList<Fact>();for(int i=0;i<width;i++) {
            String componentCarrier=carrier;
            if(body instanceof Builtin b&&(b.id()==1||b.id()==3&&i==2))componentCarrier="color";
            if(body instanceof Trait)componentCarrier=i==0?"ref|null":"i64|null";
            if(body instanceof Builtin b&&b.id()==0x15)componentCarrier=i==0?"i64|null":"?";
            result.add(new Fact(componentCarrier,id,i,width));
        }return result;
    }
    private List<Fact> parameters(LinkedRegistry r,Signature signature){var result=new ArrayList<Fact>();for(var p:signature.parameters())result.addAll(facts(r,p.type()));return result;}
    private List<Fact> results(LinkedRegistry r,Signature signature){var result=new ArrayList<Fact>();for(var t:signature.results())result.addAll(facts(r,t));return result;}
    private void analyze(BytecodeModule m,LinkedRegistry r,int index,TreeMap<Integer,Instruction> code,int end) {
        var f=m.functions().get(index);var locals=new Fact[f.paramSlots()+f.localSlots()];Arrays.fill(locals,Fact.NULL);
        var parameters=parameters(r,f.metadata().signature());for(int i=0;i<parameters.size();i++)locals[i]=stamp(parameters.get(i),-1L-(i-parameters.get(i).component()));
        var states=new HashMap<Integer,State>();var queue=new ArrayDeque<Integer>();states.put(f.codeOffset(),new State(locals,new ArrayList<>()));queue.add(f.codeOffset());
        long work=0;
        while(!queue.isEmpty()) {
            int pc=queue.remove();var state=states.get(pc).copy();var instruction=code.get(pc);
            checkResourceLimit(work+=1L+state.locals.length+state.stack.size(),268_435_456L,"work");
            transfer(m,r,index,instruction,state,false);
            for(int successor:successors(instruction,f.codeOffset(),end)) {
                if(successor==end) {check(state.stack.size()==f.returnSlots(),"function-end result height");continue;}
                var old=states.get(successor);if(old==null){checkResourceLimit((long)(states.size()+1)*(locals.length+f.maxStackSlots())*24,128L*1024*1024,"scratch");states.put(successor,state.copy());queue.add(successor);}
                else {check(old.stack.size()==state.stack.size(),"join height mismatch");boolean changed=false;
                    for(int i=0;i<old.locals.length;i++)if(!old.locals[i].equals(state.locals[i])&&!old.locals[i].equals(Fact.UNKNOWN)){old.locals[i]=Fact.UNKNOWN;changed=true;}
                    for(int i=0;i<old.stack.size();i++)if(!old.stack.get(i).equals(state.stack.get(i))&&!old.stack.get(i).equals(Fact.UNKNOWN)){old.stack.set(i,Fact.UNKNOWN);changed=true;}
                    if(changed)queue.add(successor);
                }
            }
        }
        // Diagnose proven type errors after widening has converged, not in traversal order.
        for(var entry:states.entrySet()) {
            var state=entry.getValue().copy();var instruction=code.get(entry.getKey());transfer(m,r,index,instruction,state,true);
            for(int successor:successors(instruction,f.codeOffset(),end))if(successor==end)compatible(state.stack,results(r,f.metadata().signature()),true);
        }
    }
    private List<Integer> successors(Instruction i,int start,int end) {
        if(i.opcode()==0x01||i.opcode()==0x05||i.opcode()==0x06||i.opcode()==0x51)return List.of();
        if(i.opcode()==0x02)return List.of(start+i.first());
        if(i.opcode()==0x03||i.opcode()==0x04) {
            if(i.next()==end)throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_VERIFY_PRECHECK_UNTERMINATED_FUNCTION,"conditional fallthrough at function end");
            return List.of(i.next(),start+i.first());
        }
        if(i.next()>=end)throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_VERIFY_PRECHECK_UNTERMINATED_FUNCTION,"reachable fallthrough at function end");return List.of(i.next());
    }
    private void transfer(BytecodeModule m,LinkedRegistry r,int index,Instruction i,State s,boolean typed) {
        int a=i.first(),b=i.second(),op=i.opcode();var f=m.functions().get(index);
        switch(op) {
            case 0x00,0x01,0x02,0x05,0x06,0x80 -> { }
            case 0x03,0x04 -> consume(s,List.of(carrier("bool")),typed);
            case 0x10 -> {var c=m.constPool().get(a);s.stack.add(switch(c){case BytecodeModule.NullConstant n->Fact.NULL;case BytecodeModule.Int32Constant n->carrier("i32");case BytecodeModule.Int64Constant n->integer(n.value());case BytecodeModule.Float64Constant n->carrier("f64");case BytecodeModule.BooleanConstant n->carrier("bool");case BytecodeModule.StringConstant n->carrier("string");});}
            case 0x11 -> pop(s,1);
            case 0x12 -> {var value=pop(s,1);s.stack.addAll(value);s.stack.addAll(value);}
            case 0x13 -> {var values=pop(s,2);s.stack.add(values.get(1));s.stack.add(values.get(0));}
            case 0x19 -> s.stack.add(carrier("rom"));
            case 0x1A, 0x1B, 0x26, 0x1C, 0x27, 0x1F, 0x29 -> {
                var ref = pop(s,1).getFirst();
                if (typed) check(ref.carrier().equals("rom") || ref.carrier().equals("?"), "ROM reference required");
                s.stack.add(carrier(switch (op) { case 0x1B -> "string"; case 0x26 -> "rom"; case 0x1C -> "rom_array"; case 0x27 -> "rom_ref_array"; case 0x1F -> "rom_map"; case 0x29 -> "rom_ref_map"; default -> "i32"; }));
            }
            case 0x25, 0x2A -> {
                consume(s, List.of(carrier(op == 0x2A ? "rom_ref_map" : "rom_map"), carrier("string")), typed);
                s.stack.add(carrier(op == 0x2A ? "rom" : "i32"));
                s.stack.add(carrier("bool"));
            }
            case 0x1D -> {
                var view = pop(s, 1).getFirst().carrier();
                if (typed) check(view.equals("?") || view.equals("rom_array") || view.equals("rom_ref_array"), "ROM array required");
                s.stack.add(carrier("i64"));
            }
            case 0x28 -> {
                consume(s, List.of(carrier("rom_ref_array"), carrier("i64")), typed);
                s.stack.add(carrier("rom"));
            }
            case 0x1E -> {
                consume(s, List.of(carrier("rom_array"), carrier("i64")), typed);
                s.stack.add(carrier("i32"));
            }
            case 0x14 -> s.stack.add(integer(Integer.toUnsignedLong(a)|((long)b<<32)));case 0x15->s.stack.add(carrier("f64"));case 0x16->s.stack.add(carrier("bool"));case 0x17->s.stack.add(carrier("i32"));case 0x18->pop(s,a);
            case 0x40 -> s.stack.add(Fact.UNKNOWN);case 0x41->pop(s,1);
            case 0x42 -> s.stack.add(s.locals[a]);case 0x43 -> {var value=pop(s,1).getFirst();s.locals[a]=value;}
            case 0x50 -> {var metadata=m.functions().get(a).metadata();consume(s,parameters(r,metadata.signature()),typed);produce(s,results(r,metadata.signature()),i.pc());}
            case 0x51 -> {check(s.stack.size()==f.returnSlots(),"RET result height");compatible(s.stack,results(r,f.metadata().signature()),typed);}
            case 0x52 -> {var target=m.functions().get(a).metadata();var expected=new ArrayList<Fact>();for(var t:target.captures())expected.addAll(facts(r,t));consume(s,expected,typed);produce(s,facts(r,type(r,b).identity()),i.pc());}
            case 0x53 -> {consume(s,facts(r,type(r,a).identity()),typed);var signature=fn(r,a).signature();consume(s,parameters(r,signature),typed);produce(s,results(r,signature),i.pc());}
            case 0x57 -> produce(s,facts(r,f.metadata().captures().get(a)),i.pc());
            case 0x58 -> {consume(s,facts(r,type(r,a).identity()),typed);var signature=method(r,a,b).signature();consume(s,parameters(r,signature),typed);produce(s,results(r,signature),i.pc());}
            case 0x71 -> {var decl=m.syscalls().get(a);pop(s,decl.argSlots());for(int n=0;n<decl.retSlots();n++)s.stack.add(Fact.UNKNOWN);}
            case 0x72 -> {
                var definition = IRVMIntrinsicRegistry.requireById(a);
                consume(s, intrinsicArgumentFacts(definition), typed);
                produce(s, intrinsicFacts(definition.resultCarriers()), i.pc());
            }
            case 0x90 -> {
                consume(s,facts(r,type(r,a).identity()),typed);
                s.stack.add(new Fact("i64|null",-1,0,2,(long)i.pc(),null));
                s.stack.add(new Fact("?",-1,1,2,(long)i.pc(),null));
            }
            case 0x91 -> {dynamic(pop(s,2),typed);produce(s,facts(r,type(r,a).identity()),i.pc());}
            case 0x92 -> {dynamic(pop(s,2),typed);s.stack.add(carrier("bool"));}
            case 0x93,0x94,0x95,0x96 -> {consume(s,facts(r,type(r,a).identity()),typed);if(op==0x93||op==0x94)s.stack.add(carrier("bool"));else produce(s,facts(r,type(r,b).identity()),i.pc());}
            case 0x97 -> {consume(s,facts(r,type(r,a).identity()),typed);s.stack.add(carrier("i64"));}
            case 0x98 -> {var expected=new ArrayList<>(facts(r,type(r,a).identity()));expected.addAll(facts(r,type(r,b).identity()));consume(s,expected,typed);s.stack.add(carrier("bool"));}
            case 0xa0 -> produce(s,facts(r,type(r,a).identity()),i.pc());
            case 0xa1 -> {consume(s,facts(r,type(r,a).identity()),typed);produce(s,facts(r,field(r,a,b).type()),i.pc());}
            case 0xa2 -> {consume(s,facts(r,field(r,a,b).type()),typed);consume(s,facts(r,type(r,a).identity()),typed);}
            case 0xa3 -> {consume(s,List.of(carrier("i64")),typed);produce(s,facts(r,type(r,a).identity()),i.pc());}
            case 0xa4 -> {consume(s,facts(r,type(r,a).identity()),typed);s.stack.add(carrier("i64"));}
            case 0xa5 -> {consume(s,List.of(carrier("i64")),typed);consume(s,facts(r,type(r,a).identity()),typed);produce(s,facts(r,array(r,a).element()),i.pc());}
            case 0xa6 -> {consume(s,facts(r,array(r,a).element()),typed);consume(s,List.of(carrier("i64")),typed);consume(s,facts(r,type(r,a).identity()),typed);}
            case 0xa9 -> {
                consume(s,List.of(carrier("i64"),carrier("i64")),typed);
                consume(s,facts(r,type(r,a).identity()),typed);
                consume(s,List.of(carrier("i64")),typed);
                consume(s,facts(r,type(r,a).identity()),typed);
            }
            case 0x34,0x35 -> {consume(s,List.of(carrier("bool"),carrier("bool")),typed);s.stack.add(carrier("bool"));}
            case 0x36 -> {consume(s,List.of(carrier("bool")),typed);s.stack.add(carrier("bool"));}
            case 0x3e -> {
                var value=pop(s,1).getFirst();
                if(typed)check(value.carrier().equals("?")||numeric(value.carrier()),"numeric operand required");
                s.stack.add(carrier(value.carrier()));
            }
            default -> {
                var operands=pop(s,2);String left=operands.get(0).carrier(),right=operands.get(1).carrier();
                boolean comparison=op>=0x30&&op<=0x33||op==0x3c||op==0x3d;
                boolean unknown=left.equals("?")||right.equals("?")||left.contains("|")||right.contains("|");
                boolean stringAdd=op==0x20&&(left.equals("string")||right.equals("string"));
                if(typed&&!unknown&&op!=0x30&&op!=0x31) {
                    if(comparison)check(numeric(left)&&numeric(right)||left.equals(right)&&(left.equals("string")||left.equals("bool")),"comparison carrier mismatch");
                    else if(!stringAdd)check(numeric(left)&&numeric(right)&&(op<0x37||!left.equals("f64")&&!right.equals("f64")),"numeric operand mismatch");
                }
                String result="?";
                if(stringAdd)result="string";
                else if(numeric(left)&&numeric(right))result=left.equals("f64")||right.equals("f64")?"f64":left.equals("i64")||right.equals("i64")?"i64":"i32";
                s.stack.add(carrier(comparison?"bool":result));
            }
        }
        check(s.stack.size()<=f.maxStackSlots(),"maximum temporary slots exceeded (zero is literal)");
    }
    // Intrinsic arguments use per-entry schema-2 nullability; results retain ABI facts.
    // Reference/session identity is still validated by the runtime, not proved by these carrier facts.
    private static List<Fact> intrinsicArgumentFacts(p.studio.compiler.backend.irvm.IRVMIntrinsicDefinition definition) {
        var facts = new ArrayList<>(intrinsicFacts(definition.argumentCarriers()));
        for (int i=0; i<facts.size(); i++) {
            if (definition.argumentCarriers().get(i) == Carrier.STRING)
                facts.set(i, carrier(definition.nullableArguments().get(i) ? "string" : "string!"));
            else if (definition.argumentCarriers().get(i) == Carrier.RANDOM)
                facts.set(i, carrier(definition.nullableArguments().get(i) ? "ref|null" : "ref!"));
        }
        return facts;
    }
    private static List<Fact> intrinsicFacts(List<Carrier> carriers) {
        return carriers.stream().map(value -> carrier(switch (value) {
            case INT32 -> "i32";
            case INT64 -> "i64";
            case FLOAT -> "f64";
            case BOOL -> "bool";
            case STRING -> "string!";
            case COLOR -> "color";
            case RANDOM -> "ref|null";
        })).toList();
    }

    private static boolean numeric(String carrier){return carrier.equals("i32")||carrier.equals("i64")||carrier.equals("f64")||carrier.equals("color");}
    private static Fact carrier(String name){return new Fact(name,null,0,1);}
    private static List<Fact> pop(State s,int n){check(n>=0&&n<=s.stack.size(),"temporary stack underflow");var result=new ArrayList<>(s.stack.subList(s.stack.size()-n,s.stack.size()));s.stack.subList(s.stack.size()-n,s.stack.size()).clear();return result;}
    private static void consume(State s,List<Fact> expected,boolean typed){compatible(pop(s,expected.size()),expected,typed);}
    private static Fact stamp(Fact fact,long origin) {
        return new Fact(fact.carrier(),fact.type(),fact.component(),fact.width(),origin,fact.integer());
    }
    private static Fact integer(long value){return new Fact("i64",null,0,1,null,value);}
    private static void produce(State state,List<Fact> values,int pc) {
        for(int n=0;n<values.size();n++)state.stack.add(stamp(values.get(n),((long)pc<<32)|(n-values.get(n).component())));
    }
    private static int mask(String carrier) {
        int result=0;
        for(String part:carrier.split("\\|"))result|=switch(part) {
            case "i32"->1;case "i64","color"->2;case "f64"->4;case "bool"->8;case "string!"->16;case "string"->16|64;case "ref!"->32;case "ref"->32|64;case "null"->64;case "native_ref"->128|64;default->255;
        };
        return result;
    }
    private static void dynamic(List<Fact> values,boolean typed) {
        if(!typed)return;
        check((mask(values.get(0).carrier())&(2|64))!=0,"Dynamic tag carrier");
        if(values.get(0).equals(Fact.NULL))check((mask(values.get(1).carrier())&64)!=0,"invalid null Dynamic pair");
    }
    private static void compatible(List<Fact> actual,List<Fact> expected,boolean typed) {
        if(!typed)return;
        check(actual.size()==expected.size(),"group height");
        for(int i=0;i<actual.size();i++) {
            var a=actual.get(i);var e=expected.get(i);
            if(e.component()==0&&e.type()!=null&&a.type()!=null&&a.origin()!=null&&a.component()==0&&a.width()==e.width()) {
                boolean complete=true;
                for(int n=0;n<e.width();n++) {
                    var member=actual.get(i+n);
                    complete&=Objects.equals(member.type(),a.type())&&Objects.equals(member.origin(),a.origin())&&member.component()==n;
                }
                // A full proven semantic group cannot silently become another type.
                if(complete) {
                    if(a.type()==-1)check(e.carrier().equals("i64|null")&&expected.get(i+1).carrier().equals("?"),"Dynamic semantic group mismatch");
                    else check(a.type().equals(e.type()),"proven semantic group mismatch");
                }
            }
            check((mask(a.carrier())&mask(e.carrier()))!=0,"proven carrier mismatch");
            if(e.carrier().equals("color")&&a.integer()!=null)check(a.integer()>=0&&a.integer()<=0xffffffffL,"color range");
            if(e.component()==0&&e.width()==2&&e.carrier().contains("|" )&&a.equals(Fact.NULL))
                check((mask(actual.get(i+1).carrier())&64)!=0,"invalid null group pair");
        }
    }
    private static void identitySource(LinkedRegistry r,int id){var body=type(r,id).body();check(body instanceof Struct||body instanceof Array||body instanceof Fn||body instanceof Trait||body instanceof Builtin builtin&&builtin.id()==0x16,"identity source category");}
    private static TypeDeclaration type(LinkedRegistry r,int id){check(id>=0&&id<r.types().size(),"TypeId");return r.types().get(id);}
    private static Fn fn(LinkedRegistry r,int id){check(type(r,id).body() instanceof Fn,"Fn category");return (Fn)type(r,id).body();}
    private static Method method(LinkedRegistry r,int id,int member){check(type(r,id).body() instanceof Trait,"Trait category");var t=(Trait)type(r,id).body();check(member>=0&&member<t.methods().size(),"method index");return t.methods().get(member);}
    private static NamedType field(LinkedRegistry r,int id,int member){check(type(r,id).body() instanceof Struct,"Struct category");var t=(Struct)type(r,id).body();check(member>=0&&member<t.fields().size(),"field index");return t.fields().get(member);}
    private static Array array(LinkedRegistry r,int id){check(type(r,id).body() instanceof Array,"Array category");return (Array)type(r,id).body();}
    private static int u16(byte[] code,int offset){return ByteBuffer.wrap(code,offset,2).order(ByteOrder.LITTLE_ENDIAN).getShort()&65535;}
    private static int i32(byte[] code,int offset){return ByteBuffer.wrap(code,offset,4).order(ByteOrder.LITTLE_ENDIAN).getInt();}
    static void checkResourceLimit(long actual, long limit, String resource) {
        if (actual > limit) throw new BytecodeMarshalingException(
                BytecodeMarshalingErrorCode.MARSHAL_VERIFY_REGISTRY_INVALID, "verification " + resource + " limit",
                FailureKind.VERIFICATION_LIMIT,
                Map.of("resource", resource, "actual", actual, "limit", limit));
    }
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}
