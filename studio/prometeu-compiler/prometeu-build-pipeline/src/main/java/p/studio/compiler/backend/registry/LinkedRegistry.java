package p.studio.compiler.backend.registry;

import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.utilities.structures.ReadOnlyList;
import java.util.*;

/** Immutable image type table and reference resolution. No language-specific type inference. */
public final class LinkedRegistry {
    public record TypeId(int index) { public TypeId { if (index < 0) throw new IllegalArgumentException("negative TypeId"); } }
    public record FunctionId(int index) { public FunctionId { if (index < 0) throw new IllegalArgumentException("negative FunctionId"); } }
    public record ImplementationId(int index) { public ImplementationId { if (index < 0) throw new IllegalArgumentException("negative ImplementationId"); } }
    private final ReadOnlyList<TypeDeclaration> types;
    private final Map<TypeRef, TypeId> references;

    private LinkedRegistry(List<TypeDeclaration> types, Map<TypeRef, TypeId> references) {
        this.types = ReadOnlyList.wrap(types);
        this.references = Map.copyOf(references);
    }
    public ReadOnlyList<TypeDeclaration> types() { return types; }
    public TypeId id(TypeRef reference) {
        final var id = references.get(reference);
        if (id == null) throw new IllegalArgumentException("undefined type declaration: " + reference);
        return id;
    }
    public TypeDeclaration type(TypeRef reference) { return types.get(id(reference).index()); }
    public int width(TypeRef reference) {
        return switch (type(reference).body()) {
            case Builtin b -> switch (b.id()) { case 2, 0x15 -> 2; case 3 -> 3; default -> 1; };
            case Trait ignored -> 2;
            default -> 1;
        };
    }
    public int parameterSlots(Signature signature) {
        var slots = 0;
        for (var p : signature.parameters()) slots = Math.addExact(slots, width(p.type()));
        return slots;
    }
    public int resultSlots(Signature signature) {
        var slots = 0;
        for (var r : signature.results()) slots = Math.addExact(slots, width(r));
        return slots;
    }
    public boolean sameSignature(Signature a, Signature b) {
        if (a.parameters().size() != b.parameters().size() || a.results().size() != b.results().size()) return false;
        for (int i=0; i<a.parameters().size(); i++) if (!id(a.parameters().get(i).type()).equals(id(b.parameters().get(i).type()))) return false;
        for (int i=0; i<a.results().size(); i++) if (!id(a.results().get(i)).equals(id(b.results().get(i)))) return false;
        return true;
    }
    public static LinkedRegistry link(IRRegistry source) {
        final var declarations = new TreeMap<String, TypeDeclaration>();
        for (var declaration : source.types()) {
            final var old = declarations.putIfAbsent(declaration.identity().declarationKey(), declaration);
            if (old != null && !old.equals(declaration)) throw new IllegalArgumentException("conflicting type declaration: " + declaration.identity());
        }
        if (declarations.size() > 65_536) throw new IllegalArgumentException("type record limit exceeded");
        final var output = new ArrayList<TypeDeclaration>();
        final var ids = new HashMap<TypeRef, TypeId>();
        final var structuralKeys = new HashMap<Object, TypeId>();
        final var remaining = new TreeMap<String, TypeDeclaration>();
        long names = 0, nested = 0;
        for (var d : declarations.values()) {
            names += nameBytes(d.name());
            for (var ref : references(d.body())) {
                if (!declarations.containsKey(ref.declarationKey())) throw new IllegalArgumentException("undefined type: " + ref);
            }
            switch (d.body()) {
                case Builtin b -> assign(d, List.of("builtin", b.id()), structuralKeys, output, ids);
                case Struct s -> { assign(d, d.identity(), structuralKeys, output, ids); nested += s.fields().size(); for(var f:s.fields()) names += nameBytes(f.name()); }
                case Trait t -> {
                    assign(d, d.identity(), structuralKeys, output, ids); nested += t.methods().size();
                    for(var m:t.methods()) { names += nameBytes(m.name()); nested += m.signature().parameters().size()+m.signature().results().size(); for(var p:m.signature().parameters()) names += nameBytes(p.name()); }
                }
                case Array ignored -> remaining.put(d.identity().declarationKey(), d);
                case Fn f -> { remaining.put(d.identity().declarationKey(), d); nested += f.signature().parameters().size()+f.signature().results().size(); for(var p:f.signature().parameters()) names += nameBytes(p.name()); }
            }
        }
        if (names > 4L*1024*1024 || nested > 1_048_576) throw new IllegalArgumentException("registry name/nested-record limit exceeded");
        // Kahn traversal avoids recursive expansion and accepts nominal anchors.
        final var pending = new HashMap<TypeRef, Integer>();
        final var dependents = new HashMap<TypeRef, List<TypeRef>>();
        final var ready = new PriorityQueue<TypeRef>(Comparator.comparing(TypeRef::declarationKey));
        for(var d:remaining.values()) {
            int count=0;
            for(var r:references(d.body())) if(!ids.containsKey(r)) { count++; dependents.computeIfAbsent(r, ignored -> new ArrayList<>()).add(d.identity()); }
            pending.put(d.identity(),count);
            if(count==0) ready.add(d.identity());
        }
        while(!ready.isEmpty()) {
            var reference=ready.remove(); var d=remaining.get(reference.declarationKey());
            Object key;
            if(d.body() instanceof Array a) key=List.of("array",ids.get(a.element()));
            else {
                var signature=((Fn)d.body()).signature();
                key=List.of("fn",signature.parameters().stream().map(p->ids.get(p.type())).toList(),signature.results().stream().map(ids::get).toList());
            }
            assign(d,key,structuralKeys,output,ids);
            for(var dependent:dependents.getOrDefault(reference,List.of())) if(pending.compute(dependent,(k,v)->v-1)==0) ready.add(dependent);
        }
        if(ids.size()!=declarations.size()) throw new IllegalArgumentException("structural Array/Fn cycle");
        return new LinkedRegistry(output,ids);
    }
    private static void assign(TypeDeclaration d,Object key,Map<Object,TypeId> keys,List<TypeDeclaration> output,Map<TypeRef,TypeId> ids) {
        var id=keys.get(key);
        if(id==null) { id=new TypeId(output.size()); output.add(d); keys.put(key,id); }
        ids.put(d.identity(),id);
    }
    private static List<TypeRef> references(TypeBody body) {
        final var result=new ArrayList<TypeRef>();
        switch(body) {
            case Struct s -> s.fields().forEach(f->result.add(f.type()));
            case Array a -> result.add(a.element());
            case Fn f -> signatureReferences(f.signature(),result);
            case Trait t -> t.methods().forEach(m->signatureReferences(m.signature(),result));
            case Builtin ignored -> { }
        }
        return result;
    }
    private static void signatureReferences(Signature signature,List<TypeRef> result) {
        signature.parameters().forEach(p->result.add(p.type())); result.addAll(signature.results().asList());
    }
    public static int nameBytes(String name) {
        if(name==null) return 0;
        try {
            int size=java.nio.charset.StandardCharsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(name)).remaining();
            if(size>4096) throw new IllegalArgumentException("name exceeds 4096 UTF-8 bytes");
            return size;
        } catch(java.nio.charset.CharacterCodingException e) { throw new IllegalArgumentException("invalid UTF-8 source string",e); }
    }
}
