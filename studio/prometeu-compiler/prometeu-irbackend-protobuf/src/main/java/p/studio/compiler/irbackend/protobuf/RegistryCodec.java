package p.studio.compiler.irbackend.protobuf;

import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.utilities.structures.ReadOnlyList;

/** Mapping of the neutral registry, preserving declared order and nullable names. */
final class RegistryCodec {
    private RegistryCodec() {}

    static IRBackendWire.Signature encodeSignature(IRRegistry.Signature signature) {
        var b = IRBackendWire.Signature.newBuilder();
        for (var p : signature.parameters()) {
            var item = IRBackendWire.NamedType.newBuilder().setType(p.type().declarationKey());
            if (p.name() != null) item.setName(p.name());
            b.addParameters(item);
        }
        for (var result : signature.results()) b.addResults(result.declarationKey());
        return b.build();
    }

    static IRRegistry.Signature decodeSignature(IRBackendWire.Signature signature) {
        var parameters =
                signature.getParametersList().stream()
                        .map(
                                p ->
                                        new IRRegistry.NamedType(
                                                new IRRegistry.TypeRef(p.getType()),
                                                p.hasName() ? p.getName() : null))
                        .toList();
        return new IRRegistry.Signature(
                ReadOnlyList.wrap(parameters),
                ReadOnlyList.wrap(
                        signature.getResultsList().stream().map(IRRegistry.TypeRef::new).toList()));
    }

    static IRBackendWire.FunctionMetadata encodeMetadata(IRRegistry.FunctionMetadata metadata) {
        var b =
                IRBackendWire.FunctionMetadata.newBuilder()
                        .setSignature(encodeSignature(metadata.signature()))
                        .setRole(metadata.role().name());
        for (var capture : metadata.captures()) b.addCaptures(capture.declarationKey());
        if (metadata.name() != null) b.setName(metadata.name());
        return b.build();
    }

    static IRRegistry.FunctionMetadata decodeMetadata(IRBackendWire.FunctionMetadata metadata) {
        if (!metadata.hasSignature())
            throw new IllegalArgumentException("missing function signature");
        return new IRRegistry.FunctionMetadata(
                decodeSignature(metadata.getSignature()),
                ReadOnlyList.wrap(
                        metadata.getCapturesList().stream().map(IRRegistry.TypeRef::new).toList()),
                IRRegistry.Role.valueOf(metadata.getRole()),
                metadata.hasName() ? metadata.getName() : null);
    }

    static IRBackendWire.Registry encode(IRRegistry registry) {
        var b = IRBackendWire.Registry.newBuilder();
        for (var d : registry.types()) {
            var t =
                    IRBackendWire.TypeDeclaration.newBuilder()
                            .setIdentity(d.identity().declarationKey());
            if (d.name() != null) t.setName(d.name());
            switch (d.body()) {
                case IRRegistry.Builtin x -> t.setBuiltin(x.id());
                case IRRegistry.Struct x -> {
                    var fields = IRBackendWire.TypeFields.newBuilder();
                    for (var f : x.fields()) {
                        var field =
                                IRBackendWire.NamedType.newBuilder()
                                        .setType(f.type().declarationKey());
                        if (f.name() != null) field.setName(f.name());
                        fields.addFields(field);
                    }
                    t.setStruct(fields);
                }
                case IRRegistry.Array x ->
                        t.setArray(
                                IRBackendWire.TypeArray.newBuilder()
                                        .setElement(x.element().declarationKey()));
                case IRRegistry.Trait x -> {
                    var trait = IRBackendWire.TypeTrait.newBuilder();
                    for (var m : x.methods()) {
                        var method =
                                IRBackendWire.Method.newBuilder()
                                        .setSignature(encodeSignature(m.signature()));
                        if (m.name() != null) method.setName(m.name());
                        trait.addMethods(method);
                    }
                    t.setTrait(trait);
                }
                case IRRegistry.Fn x -> t.setFunction(encodeSignature(x.signature()));
            }
            b.addTypes(t);
        }
        for (var impl : registry.implementations()) {
            var i =
                    IRBackendWire.Implementation.newBuilder()
                            .setIdentity(impl.declarationKey())
                            .setOwner(impl.owner().declarationKey())
                            .setTrait(impl.trait().declarationKey());
            for (var method : impl.methods()) i.addMethods(method.getIndex());
            b.addImplementations(i);
        }
        return b.build();
    }

    static IRRegistry decode(IRBackendWire.Registry registry) {
        var types = new java.util.ArrayList<IRRegistry.TypeDeclaration>();
        for (var d : registry.getTypesList()) {
            IRRegistry.TypeBody body =
                    switch (d.getBodyCase()) {
                        case BUILTIN -> new IRRegistry.Builtin(d.getBuiltin());
                        case STRUCT ->
                                new IRRegistry.Struct(
                                        ReadOnlyList.wrap(
                                                d.getStruct().getFieldsList().stream()
                                                        .map(
                                                                f ->
                                                                        new IRRegistry.NamedType(
                                                                                new IRRegistry
                                                                                        .TypeRef(
                                                                                        f
                                                                                                .getType()),
                                                                                f.hasName()
                                                                                        ? f
                                                                                                .getName()
                                                                                        : null))
                                                        .toList()));
                        case ARRAY ->
                                new IRRegistry.Array(
                                        new IRRegistry.TypeRef(d.getArray().getElement()));
                        case TRAIT ->
                                new IRRegistry.Trait(
                                        ReadOnlyList.wrap(
                                                d.getTrait().getMethodsList().stream()
                                                        .map(
                                                                m -> {
                                                                    if (!m.hasSignature())
                                                                        throw new IllegalArgumentException(
                                                                                "missing trait"
                                                                                    + " method"
                                                                                    + " signature");
                                                                    return new IRRegistry.Method(
                                                                            m.hasName()
                                                                                    ? m.getName()
                                                                                    : null,
                                                                            decodeSignature(
                                                                                    m
                                                                                            .getSignature()));
                                                                })
                                                        .toList()));
                        case FUNCTION -> new IRRegistry.Fn(decodeSignature(d.getFunction()));
                        case BODY_NOT_SET ->
                                throw new IllegalArgumentException("missing registry type variant");
                    };
            types.add(
                    new IRRegistry.TypeDeclaration(
                            new IRRegistry.TypeRef(d.getIdentity()),
                            d.hasName() ? d.getName() : null,
                            body));
        }
        var implementations =
                registry.getImplementationsList().stream()
                        .map(
                                i ->
                                        new IRRegistry.Implementation(
                                                i.getIdentity(),
                                                new IRRegistry.TypeRef(i.getOwner()),
                                                new IRRegistry.TypeRef(i.getTrait()),
                                                ReadOnlyList.wrap(
                                                        i.getMethodsList().stream()
                                                                .map(CallableId::new)
                                                                .toList())))
                        .toList();
        return new IRRegistry(ReadOnlyList.wrap(types), ReadOnlyList.wrap(implementations));
    }
}
