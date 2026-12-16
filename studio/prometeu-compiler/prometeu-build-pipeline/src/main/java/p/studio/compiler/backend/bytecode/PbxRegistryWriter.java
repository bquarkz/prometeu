package p.studio.compiler.backend.bytecode;

import p.studio.compiler.backend.registry.LinkedRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.utilities.structures.ReadOnlyList;
import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Current PBX v0 field encoding. Never serialize a native layout or infer a semantic type. */
final class PbxRegistryWriter {
    private final BytecodeModule module;
    private final LinkedRegistry registry;
    private final Set<Role> roles = EnumSet.noneOf(Role.class);
    private long nested, names;
    private PbxRegistryWriter(BytecodeModule module) {
        this.module=module;
        this.registry=LinkedRegistry.link(module.registry());
    }
    static byte[] write(BytecodeModule module) {
        try { return new PbxRegistryWriter(module).write(); }
        catch (IllegalArgumentException | ArithmeticException error) {
            throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_FORMAT_REGISTRY_INVALID, error.getMessage());
        }
    }
    private byte[] write() {
        require(module.version()==0,"PBX version must be zero");
        require(module.code().length<=32*1024*1024,"Code limit");
        require(module.functions().size()<=65_536,"function limit");
        require(module.registry().implementations().size()<=262_144,"implementation limit");
        var sections=new TreeMap<Integer,byte[]>();
        sections.put(0,constants()); sections.put(1,functions()); sections.put(2,module.code());
        if(module.debugInfo()!=null) sections.put(3,debug());
        sections.put(4,exports()); sections.put(5,syscalls()); sections.put(6,types());
        sections.put(7,implementations()); sections.put(8,captures());
        if (!module.romAssets().isEmpty()) sections.put(9, dataRom());
        require(nested<=1_048_576,"nested record limit"); require(names<=4*1024*1024,"Registry name limit");
        long total=32+12L*sections.size(); for(var bytes:sections.values()) total+=bytes.length;
        require(total<=64*1024*1024,"PBX file limit");
        var out=new Bytes();out.raw(new byte[]{'P','B','X',0});out.u16(0);out.u8(0);out.u8(0);out.u32(sections.size());out.raw(new byte[20]);
        int offset=32+12*sections.size();
        for(var section:sections.entrySet()) {out.u32(section.getKey());out.u32(offset);out.u32(section.getValue().length);offset+=section.getValue().length;}
        sections.values().forEach(out::raw);return out.bytes();
    }
    private void optionalName(Bytes out,String name) {
        names+=LinkedRegistry.nameBytes(name);out.u8(name==null?0:1);if(name!=null)out.text32(name);
    }
    private void parameters(Bytes out,ReadOnlyList<NamedType> values) {
        nested+=values.size();out.u32(values.size());for(var p:values) {out.u32(registry.id(p.type()).index());optionalName(out,p.name());}
    }
    private void results(Bytes out,ReadOnlyList<TypeRef> values) {
        nested+=values.size();out.u32(values.size());for(var r:values)out.u32(registry.id(r).index());
    }
    private void signature(Bytes out,Signature signature) {
        require(registry.parameterSlots(signature)<=16_384,"signature parameter limit");
        require(registry.resultSlots(signature)<=1024,"signature result limit");
        parameters(out,signature.parameters());results(out,signature.results());
    }
    private byte[] types() {
        var out=new Bytes();out.u32(registry.types().size());
        for(var t:registry.types()) {
            int tag=switch(t.body()){case Builtin b->0;case Struct s->1;case Array a->2;case Trait t1->3;case Fn f->4;};
            out.u8(tag);optionalName(out,t.name());
            switch(t.body()) {
                case Builtin b -> out.u32(b.id());
                case Struct s -> parameters(out,s.fields());
                case Array a -> out.u32(registry.id(a.element()).index());
                case Fn f -> signature(out,f.signature());
                case Trait t1 -> {nested+=t1.methods().size();out.u32(t1.methods().size());for(var m:t1.methods()){optionalName(out,m.name());signature(out,m.signature());}}
            }
        }
        return out.bytes();
    }
    private byte[] functions() {
        var out=new Bytes();out.u32(module.functions().size());long previousEnd=0;
        for(int i=0;i<module.functions().size();i++) {
            var f=module.functions().get(i);var m=f.metadata();require(m!=null,"typed function metadata required");
            int p=registry.parameterSlots(m.signature()),r=registry.resultSlots(m.signature());
            require(p==f.paramSlots()&&r==f.returnSlots(),"slot cache differs from typed signature");
            require(f.localSlots()>=0&&f.maxStackSlots()>=0&&(long)p+f.localSlots()+f.maxStackSlots()<=16_384&&r<=1024,"frame/result limit");
            long end=(long)f.codeOffset()+f.codeLen();
            require(f.codeOffset()>=previousEnd&&f.codeLen()>0&&end<=module.code().length,"invalid function Code range");previousEnd=end;
            if(i==0)require(m.captures().isEmpty(),"boot function must have no captures");
            if(m.role()!=Role.NONE) {
                require(roles.add(m.role()),"duplicate lifecycle role");require(i!=0&&m.captures().isEmpty(),"invalid lifecycle target");
                if(m.role()==Role.MEMCARD_BOOT) require(m.signature().parameters().size()==1&&m.signature().results().size()==1
                    &&isBuiltin(m.signature().parameters().getFirst().type(),0x11)&&isBuiltin(m.signature().results().getFirst(),0x10),"MemcardBoot signature");
                else require(p==0&&r==0,"pause/resume signature");
            }
            out.u8(m.role().wire());optionalName(out,m.name());signature(out,m.signature());
            out.u32(f.codeOffset());out.u32(f.codeLen());out.u32(f.localSlots());out.u32(f.maxStackSlots());
        }
        return out.bytes();
    }
    private boolean isBuiltin(TypeRef type,int expected) {return registry.type(type).body() instanceof Builtin b&&b.id()==expected;}
    private byte[] captures(){var out=new Bytes();out.u32(module.functions().size());for(var f:module.functions())results(out,f.metadata().captures());return out.bytes();}
    private byte[] implementations() {
        var out=new Bytes();var declarations=new TreeMap<String,Implementation>();
        for(var impl:module.registry().implementations()) {
            var old=declarations.putIfAbsent(impl.declarationKey(),impl);require(old==null||old.equals(impl),"conflicting implementation declaration");
        }
        out.u32(declarations.size());var pairs=new HashSet<List<Integer>>();
        for(var impl:declarations.values()) {
            require(registry.type(impl.owner()).body() instanceof Struct,"implementation owner must be Struct");
            require(registry.type(impl.trait()).body() instanceof Trait,"implementation trait category");
            var trait=(Trait)registry.type(impl.trait()).body();int owner=registry.id(impl.owner()).index(),traitId=registry.id(impl.trait()).index();
            require(pairs.add(List.of(owner,traitId)),"duplicate implementation pair");
            require(trait.methods().size()==impl.methods().size(),"implementation method count");
            out.u32(owner);out.u32(traitId);out.u32(impl.methods().size());nested+=impl.methods().size();
            for(int i=0;i<impl.methods().size();i++) {
                int function=impl.methods().get(i).getIndex();require(function<module.functions().size(),"implementation FunctionId");
                var metadata=module.functions().get(function).metadata();var actual=metadata.signature();var expected=trait.methods().get(i).signature();
                require(metadata.captures().isEmpty()&&!actual.parameters().isEmpty()&&registry.id(actual.parameters().getFirst().type()).index()==owner,"implementation receiver/captures");
                require(registry.sameSignature(new Signature(actual.parameters().immutableSubList(1,actual.parameters().size()),actual.results()),expected),"implementation signature mismatch");out.u32(function);
            }
        }
        return out.bytes();
    }
    private byte[] dataRom() {
        var instances = module.romAssets();
        var out = new Bytes();
        out.u32(instances.size());
        int offset = 0;
        int previousId = 0;
        for (var asset : instances) {
            require(asset.assetId() > previousId, "ROM assets must have unique ascending IDs");
            previousId = asset.assetId();
            out.u32(asset.assetId());
            out.u32(offset);
            out.u32(asset.byteSize());
            offset = Math.addExact(offset, asset.byteSize());
        }
        instances.forEach(asset -> out.raw(asset.bytes()));
        return out.bytes();
    }

    private byte[] constants(){
        var out=new Bytes();require(module.constPool().size()<=1_048_576,"constant count");out.u32(module.constPool().size());long strings=0;
        for(var c:module.constPool())switch(c){
            case BytecodeModule.NullConstant n->out.u8(0);
            case BytecodeModule.Int64Constant n->{out.u8(1);out.i64(n.value());}
            case BytecodeModule.Float64Constant n->{require(Double.isFinite(n.value()),"nonfinite Float constant");out.u8(2);out.i64(Double.doubleToRawLongBits(n.value()));}
            case BytecodeModule.BooleanConstant n->{out.u8(3);out.u8(n.value()?1:0);}
            case BytecodeModule.StringConstant n->{var bytes=Bytes.utf8(n.value());require(bytes.length<=4*1024*1024,"individual string limit");strings+=bytes.length;require(strings<=64*1024*1024,"constant string limit");out.u8(4);out.u32(bytes.length);out.raw(bytes);}
            case BytecodeModule.Int32Constant n->{out.u8(5);out.i32(n.value());}
        }return out.bytes();
    }
    private byte[] exports(){var out=new Bytes();out.u32(module.exports().size());for(var e:module.exports()){require(e.funcIdx()>=0&&e.funcIdx()<module.functions().size(),"export FunctionId");out.u32(e.funcIdx());out.text32(e.symbol());}return out.bytes();}
    private byte[] debug(){
        var out=new Bytes();var d=module.debugInfo();out.u32(d.pcToSpan().size());
        for(var p:d.pcToSpan()){require(p.pc()>=0&&p.pc()<module.code().length&&p.span().start()>=0&&p.span().end()>=p.span().start(),"debug span range");out.u32(p.pc());out.i32(p.span().fileId());out.u32(p.span().start());out.u32(p.span().end());}
        out.u32(d.functionNames().size());for(var n:d.functionNames()){require(n.funcIdx()>=0&&n.funcIdx()<module.functions().size(),"debug FunctionId");out.u32(n.funcIdx());out.text32(n.name());}return out.bytes();
    }
    private byte[] syscalls(){var out=new Bytes();var identities=new HashSet<List<Object>>();out.u32(module.syscalls().size());
        for(var s:module.syscalls()){require(identities.add(List.of(s.module(),s.name(),s.version())),"duplicate syscall declaration");if(Bytes.utf8(s.module()).length>65535)throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_FORMAT_SYSC_MODULE_TOO_LONG,"syscall module name exceeds u16");
            if(Bytes.utf8(s.name()).length>65535)throw new BytecodeMarshalingException(BytecodeMarshalingErrorCode.MARSHAL_FORMAT_SYSC_NAME_TOO_LONG,"syscall name exceeds u16");
            out.text16(s.module());out.text16(s.name());out.u16(s.version());out.u16(s.argSlots());out.u16(s.retSlots());}return out.bytes();}
    static void require(boolean condition,String message){if(!condition)throw new IllegalArgumentException(message);}
    private static final class Bytes {
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        void u8(int v){require(v>=0&&v<=255,"u8 range");out.write(v);}
        void u16(int v){require(v>=0&&v<=65535,"u16 range");out.write(v);out.write(v>>>8);}
        void u32(int v){require(v>=0,"u32 range/product limit");i32(v);}
        void i32(int v){for(int i=0;i<4;i++)out.write(v>>>(8*i));}
        void i64(long v){for(int i=0;i<8;i++)out.write((int)(v>>>(8*i)));}
        void raw(byte[] v){out.writeBytes(v);}
        void text32(String v){var b=utf8(v);u32(b.length);raw(b);}
        void text16(String v){var b=utf8(v);u16(b.length);raw(b);}
        byte[] bytes(){return out.toByteArray();}
        static byte[] utf8(String text){try{var b=StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));var bytes=new byte[b.remaining()];b.get(bytes);return bytes;}catch(CharacterCodingException e){throw new IllegalArgumentException("invalid UTF-8 source",e);}}
    }
}
