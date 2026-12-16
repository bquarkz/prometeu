package p.studio.compiler.backend.registry;

import org.junit.jupiter.api.Test;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.utilities.structures.ReadOnlyList;
import static org.junit.jupiter.api.Assertions.*;

class LinkedRegistryTest {
    private static TypeRef ref(String key) { return new TypeRef(key); }
    private static TypeDeclaration decl(String key, TypeBody body) { return new TypeDeclaration(ref(key), "same display name", body); }
    private static IRRegistry source(TypeDeclaration... types) { return new IRRegistry(ReadOnlyList.from(types), null); }

    @Test void nominalIdentityIsNotNameOrShapeAndRepeatedDeclarationsConverge() {
        var a=decl("module:a",new Struct(null)); var b=decl("module:b",new Struct(null));
        var linked=LinkedRegistry.link(source(a,b,a));
        assertEquals(2,linked.types().size());
        assertNotEquals(linked.id(a.identity()),linked.id(b.identity()));
        assertEquals(linked.types(),LinkedRegistry.link(source(b,a)).types());
    }
    @Test void importsArraysAndFnSignaturesCanonicalizeWithoutUsingParameterNames() {
        var signature=new Signature(ReadOnlyList.from(new NamedType(ref("v1"),"x")),ReadOnlyList.from(ref("v2")));
        var renamed=new Signature(ReadOnlyList.from(new NamedType(ref("v2"),"renamed")),ReadOnlyList.from(ref("v1")));
        var linked=LinkedRegistry.link(source(decl("v1",new Builtin(2)),decl("v2",new Builtin(2)),
                decl("a1",new Array(ref("v1"))),decl("a2",new Array(ref("v2"))),
                decl("f1",new Fn(signature)),decl("f2",new Fn(renamed))));
        assertEquals(3,linked.types().size());
        assertEquals(linked.id(ref("v1")),linked.id(ref("v2")));
        assertEquals(linked.id(ref("a1")),linked.id(ref("a2")));
        assertEquals(linked.id(ref("f1")),linked.id(ref("f2")));
        assertEquals(2,linked.parameterSlots(signature));
        assertEquals(2,linked.resultSlots(signature));
    }
    @Test void nominalAnchorsAllowForwardReferencesButStructuralCyclesReject() {
        var signature=new Signature(ReadOnlyList.from(new NamedType(ref("array"),null)),null);
        assertThrows(IllegalArgumentException.class,()->LinkedRegistry.link(source(
                decl("fn",new Fn(signature)),decl("array",new Array(ref("fn"))))));
        assertDoesNotThrow(()->LinkedRegistry.link(source(
                decl("fn",new Fn(signature)),decl("array",new Array(ref("node"))),
                decl("node",new Struct(ReadOnlyList.from(new NamedType(ref("fn"),null)))))));
    }
    @Test void missingReferencesConflictingDeclarationsAndRemovedImportsReject() {
        assertThrows(IllegalArgumentException.class,()->LinkedRegistry.link(source(decl("a",new Array(ref("missing"))))));
        assertThrows(IllegalArgumentException.class,()->LinkedRegistry.link(source(decl("a",new Builtin(1)),decl("a",new Builtin(2)))));
        assertThrows(IllegalArgumentException.class,()->new Builtin(0x100));
        assertEquals(1,LinkedRegistry.link(source(decl("random",new Builtin(0x16)))).width(ref("random")));
    }
    @Test void namesAreStrictUtf8AndBounded() {
        assertThrows(IllegalArgumentException.class,()->LinkedRegistry.nameBytes("\uD800"));
        assertThrows(IllegalArgumentException.class,()->LinkedRegistry.nameBytes("é".repeat(2049)));
        assertEquals(4096,LinkedRegistry.nameBytes("é".repeat(2048)));
    }
}
