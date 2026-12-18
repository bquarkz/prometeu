package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.utilities.structures.ReadOnlyList;

class RegistryCodecTest {
    @Test
    void preservesAllTypeVariantsOrderedMethodsAndCaptures() {
        var builtin = IRRegistry.TypeRef.builtin(0x10);
        var struct = new IRRegistry.TypeRef("example.Struct");
        var array = new IRRegistry.TypeRef("example.Array");
        var trait = new IRRegistry.TypeRef("example.Trait");
        var fn = new IRRegistry.TypeRef("example.Function");
        var sig =
                new IRRegistry.Signature(
                        ReadOnlyList.from(
                                new IRRegistry.NamedType(builtin, null),
                                new IRRegistry.NamedType(struct, "x")),
                        ReadOnlyList.from(array, builtin));
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new IRRegistry.TypeDeclaration(
                                        builtin, null, new IRRegistry.Builtin(0x10)),
                                new IRRegistry.TypeDeclaration(
                                        struct,
                                        "Struct",
                                        new IRRegistry.Struct(
                                                ReadOnlyList.from(
                                                        new IRRegistry.NamedType(
                                                                builtin, "field")))),
                                new IRRegistry.TypeDeclaration(
                                        array, "Array", new IRRegistry.Array(struct)),
                                new IRRegistry.TypeDeclaration(
                                        trait,
                                        "Trait",
                                        new IRRegistry.Trait(
                                                ReadOnlyList.from(
                                                        new IRRegistry.Method(null, sig),
                                                        new IRRegistry.Method("second", sig)))),
                                new IRRegistry.TypeDeclaration(
                                        fn, "Function", new IRRegistry.Fn(sig))),
                        ReadOnlyList.from(
                                new IRRegistry.Implementation(
                                        "impl",
                                        struct,
                                        trait,
                                        ReadOnlyList.from(new CallableId(2), new CallableId(1)))));
        var wire = RegistryCodec.encode(registry);
        var decoded = RegistryCodec.decode(wire);
        assertEquals(wire, RegistryCodec.encode(decoded));
        assertEquals(2, decoded.implementations().get(0).methods().get(0).getIndex());
        for (var role : IRRegistry.Role.values()) {
            var metadata =
                    new IRRegistry.FunctionMetadata(
                            sig, ReadOnlyList.from(array, struct), role, null);
            var actual = RegistryCodec.decodeMetadata(RegistryCodec.encodeMetadata(metadata));
            assertEquals(metadata, actual);
        }
    }

    @Test
    void rejectsMissingVariantsAndInvalidReferences() {
        var missing =
                IRBackendWire.Registry.newBuilder()
                        .addTypes(IRBackendWire.TypeDeclaration.newBuilder().setIdentity("a"))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> RegistryCodec.decode(missing));
        var blank =
                IRBackendWire.Registry.newBuilder()
                        .addTypes(
                                IRBackendWire.TypeDeclaration.newBuilder()
                                        .setIdentity("a")
                                        .setArray(
                                                IRBackendWire.TypeArray.newBuilder()
                                                        .setElement("")))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> RegistryCodec.decode(blank));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        RegistryCodec.decodeMetadata(
                                IRBackendWire.FunctionMetadata.newBuilder()
                                        .setRole("NONE")
                                        .build()));
    }
}
