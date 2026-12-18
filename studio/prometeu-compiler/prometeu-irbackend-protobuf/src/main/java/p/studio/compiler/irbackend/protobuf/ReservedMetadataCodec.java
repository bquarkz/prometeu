package p.studio.compiler.irbackend.protobuf;

import java.util.ArrayList;
import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.IRReservedMetadata;
import p.studio.utilities.structures.ReadOnlyList;

final class ReservedMetadataCodec {
    private ReservedMetadataCodec() {}

    static IRBackendWire.ReservedMetadata encode(IRReservedMetadata input) {
        var out = IRBackendWire.ReservedMetadata.newBuilder();
        for (var x : input.hostMethodBindings()) {
            var b =
                    IRBackendWire.HostBinding.newBuilder()
                            .setOwner(x.ownerName())
                            .setSourceMethod(x.sourceMethodName())
                            .setAbiModule(x.abiModule())
                            .setAbiMethod(x.abiMethod())
                            .setVersion(x.abiVersion())
                            .setRetSlots(x.retSlots())
                            .setCapabilityDeclared(x.capabilityDeclared())
                            .addAllCapabilities(x.requiredCapabilities().asCollection());
            if (x.assetLoweringParam() != null) b.setAssetParam(x.assetLoweringParam());
            b.setSpan(WireSupport.span(x.span()));
            out.addHostBindings(b);
        }
        for (var x : input.builtinTypeSurfaces()) {
            var b =
                    IRBackendWire.BuiltinType.newBuilder()
                            .setSourceName(x.sourceTypeName())
                            .setCanonicalName(x.canonicalTypeName())
                            .setVersion(x.canonicalVersion())
                            .setSpan(WireSupport.span(x.span()));
            for (var f : x.fields())
                b.addFields(
                        IRBackendWire.BuiltinField.newBuilder()
                                .setName(f.fieldName())
                                .setTypeSurface(f.declaredTypeSurface())
                                .setSlotStart(f.slotStart())
                                .setSpan(WireSupport.span(f.span())));
            for (var f : x.intrinsics())
                b.addIntrinsics(
                        IRBackendWire.IntrinsicSurface.newBuilder()
                                .setSourceMethod(f.sourceMethodName())
                                .setName(f.canonicalName())
                                .setVersion(f.canonicalVersion())
                                .setArgSlots(f.argSlots())
                                .setRetSlots(f.retSlots())
                                .setSpan(WireSupport.span(f.span())));
            out.addBuiltinTypes(b);
        }
        for (var x : input.builtinConstSurfaces())
            out.addBuiltinConstants(
                    IRBackendWire.BuiltinConst.newBuilder()
                            .setSourceName(x.sourceConstName())
                            .setTarget(x.canonicalTarget())
                            .setName(x.canonicalName())
                            .setVersion(x.canonicalVersion())
                            .setSpan(WireSupport.span(x.span())));
        out.addAllRequiredCapabilities(input.requiredCapabilities().asCollection());
        return out.build();
    }

    static IRReservedMetadata decode(IRBackendWire.ReservedMetadata input) {
        var hosts = new ArrayList<IRReservedMetadata.HostMethodBinding>();
        for (var x : input.getHostBindingsList()) {
            if (!x.hasVersion() || !x.hasRetSlots() || !x.hasCapabilityDeclared() || !x.hasSpan())
                throw new IllegalArgumentException("incomplete host binding");
            hosts.add(
                    new IRReservedMetadata.HostMethodBinding(
                            x.getOwner(),
                            x.getSourceMethod(),
                            x.getAbiModule(),
                            x.getAbiMethod(),
                            x.getVersion(),
                            x.getRetSlots(),
                            x.hasAssetParam() ? x.getAssetParam() : null,
                            x.getCapabilityDeclared(),
                            ReadOnlyList.wrap(x.getCapabilitiesList()),
                            WireSupport.decodeSpan(x.getSpan())));
        }
        var types = new ArrayList<IRReservedMetadata.BuiltinTypeSurface>();
        for (var x : input.getBuiltinTypesList()) {
            if (!x.hasVersion() || !x.hasSpan())
                throw new IllegalArgumentException("incomplete builtin type");
            var fields = new ArrayList<IRReservedMetadata.BuiltinFieldSurface>();
            for (var f : x.getFieldsList()) {
                if (!f.hasSlotStart() || !f.hasSpan())
                    throw new IllegalArgumentException("incomplete builtin field");
                fields.add(
                        new IRReservedMetadata.BuiltinFieldSurface(
                                f.getName(),
                                f.getTypeSurface(),
                                f.getSlotStart(),
                                WireSupport.decodeSpan(f.getSpan())));
            }
            var intrinsics = new ArrayList<IRReservedMetadata.IntrinsicSurface>();
            for (var f : x.getIntrinsicsList()) {
                if (!f.hasVersion() || !f.hasArgSlots() || !f.hasRetSlots() || !f.hasSpan())
                    throw new IllegalArgumentException("incomplete intrinsic surface");
                intrinsics.add(
                        new IRReservedMetadata.IntrinsicSurface(
                                f.getSourceMethod(),
                                f.getName(),
                                f.getVersion(),
                                f.getArgSlots(),
                                f.getRetSlots(),
                                WireSupport.decodeSpan(f.getSpan())));
            }
            types.add(
                    new IRReservedMetadata.BuiltinTypeSurface(
                            x.getSourceName(),
                            x.getCanonicalName(),
                            x.getVersion(),
                            ReadOnlyList.wrap(fields),
                            ReadOnlyList.wrap(intrinsics),
                            WireSupport.decodeSpan(x.getSpan())));
        }
        var constants = new ArrayList<IRReservedMetadata.BuiltinConstSurface>();
        for (var x : input.getBuiltinConstantsList()) {
            if (!x.hasVersion() || !x.hasSpan())
                throw new IllegalArgumentException("incomplete builtin constant");
            constants.add(
                    new IRReservedMetadata.BuiltinConstSurface(
                            x.getSourceName(),
                            x.getTarget(),
                            x.getName(),
                            x.getVersion(),
                            WireSupport.decodeSpan(x.getSpan())));
        }
        return new IRReservedMetadata(
                ReadOnlyList.wrap(hosts),
                ReadOnlyList.wrap(types),
                ReadOnlyList.wrap(constants),
                ReadOnlyList.wrap(input.getRequiredCapabilitiesList()));
    }
}
