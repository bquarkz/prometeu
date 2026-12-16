package p.studio.compiler.irbackend.protobuf;

import static p.studio.compiler.irbackend.protobuf.WireSupport.*;

import com.google.protobuf.ByteString;

import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.*;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.*;
import p.studio.utilities.structures.ReadOnlyList;

final class GraphCodec {
    private GraphCodec() {}

    static IRBackendWire.Backend encode(IRBackend graph) {
        var b =
                IRBackendWire.Backend.newBuilder()
                        .setEntryModuleId(graph.getEntryPointModuleId().getId())
                        .setEntryCallableName(graph.getEntryPointCallableName())
                        .setRegistry(RegistryCodec.encode(graph.getRegistry()))
                        .setReservedMetadata(
                                ReservedMetadataCodec.encode(graph.getReservedMetadata()));
        for (var x : graph.getModulePool())
            b.addModules(
                    IRBackendWire.Module.newBuilder()
                            .setProject(x.project())
                            .addAllPathSegments(x.pathSegments().asList()));
        for (var x : graph.getCallableSignatures())
            b.addCallables(
                    IRBackendWire.Callable.newBuilder()
                            .setModuleId(x.moduleId().getId())
                            .setName(x.callableName())
                            .setArity(x.arity())
                            .setTypeShape(x.typeShape()));
        for (var x : graph.getIntrinsicPool())
            b.addIntrinsics(
                    IRBackendWire.Intrinsic.newBuilder()
                            .setName(x.canonicalName())
                            .setVersion(x.canonicalVersion()));
        for (var x : graph.getFunctions()) {
            var summary =
                    IRBackendWire.FunctionSummary.newBuilder()
                            .setParameterCount(x.parameterCount())
                            .setExplicitReturnType(x.hasExplicitReturnType());
            if (x.fileId() != null) summary.setFileId(x.fileId().getId());
            if (x.name() != null) summary.setName(x.name());
            if (x.span() != null) summary.setSpan(span(x.span()));
            b.addSummaries(summary);
        }
        for (var x : graph.getGlobals()) {
            var o = x.origin();
            var origin =
                    IRBackendWire.GlobalOrigin.newBuilder()
                            .setFileId(o.derivedFromFile().getId())
                            .setModuleId(o.derivedFromModule().getId())
                            .setUserSymbol(o.derivedFromUserSymbol())
                            .setSpan(span(o.primarySpan()))
                            .setFallbackLabel(o.fallbackSyntheticLabel());
            b.addGlobals(
                    IRBackendWire.Global.newBuilder()
                            .setFileId(x.fileId().getId())
                            .setModuleId(x.moduleId().getId())
                            .setName(x.name())
                            .setTypeSurface(x.declaredTypeSurface())
                            .setSlot(x.slot())
                            .setVisibility(x.visibility().name())
                            .setHidden(x.isHidden())
                            .setHiddenKind(x.hiddenKind().name())
                            .setOrigin(origin)
                            .setSpan(span(x.span())));
        }
        for (var x : graph.getSyntheticFunctions()) {
            var o = x.origin();
            b.addSyntheticFunctions(
                    IRBackendWire.Synthetic.newBuilder()
                            .setModuleId(x.moduleId().getId())
                            .setName(x.callableName())
                            .setKind(x.kind().name())
                            .setOriginFileId(o.fileId().getId())
                            .setAnchor(o.anchorCallableName())
                            .setSpan(span(o.span())));
        }
        for (var x : graph.getExecutableFunctions()) {
            var f =
                    IRBackendWire.Function.newBuilder()
                            .setFileId(x.fileId().getId())
                            .setModuleId(x.moduleId().getId())
                            .setName(x.callableName())
                            .setCallableId(x.callableId().getIndex())
                            .setSourceStart(x.sourceStart())
                            .setSourceEnd(x.sourceEnd())
                            .setParamSlots(x.paramSlots())
                            .setLocalSlots(x.localSlots())
                            .setReturnSlots(x.returnSlots())
                            .setMaxStackSlots(x.maxStackSlots())
                            .setSpan(span(x.span()))
                            .setMetadata(RegistryCodec.encodeMetadata(x.metadata()))
                            .setSemanticFacts(FactsCodec.encode(x.semanticFacts()));
            for (var i : x.instructions()) f.addInstructions(InstructionCodec.encode(i));
            b.addFunctions(f);
        }
        var lifecycle = graph.getLifecycleDeclaration();
        if (lifecycle != null) {
            var l = IRBackendWire.Lifecycle.newBuilder();
            for (var m : lifecycle.modules()) {
                var x =
                        IRBackendWire.LifecycleModule.newBuilder()
                                .setModuleId(m.moduleId().getId());
                for (var ref : m.fileInitFragments()) x.addFileInitializers(ref(ref));
                l.addModules(x);
            }
            if (lifecycle.projectInit() != null) l.setProjectInit(ref(lifecycle.projectInit()));
            if (lifecycle.frameRoot() != null) l.setFrameRoot(ref(lifecycle.frameRoot()));
            for (var h : lifecycle.bootstrapCalls()) l.addBootstrapCalls(InstructionCodec.host(h));
            b.setLifecycle(l);
        }
        for (var x : graph.getRomAssets()) {
            var r =
                    IRBackendWire.RomAsset.newBuilder()
                            .setId(x.assetId())
                            .setPayload(ByteString.copyFrom(x.bytes()));
            for (var f : x.stringFields())
                r.addRelocations(
                        IRBackendWire.Relocation.newBuilder()
                                .setOffset(f.offset())
                                .setText(f.text()));
            b.addRomAssets(r);
        }
        return b.build();
    }

    private static IRBackendWire.LifecycleRef ref(IRLifecycleCallableReference x) {
        return IRBackendWire.LifecycleRef.newBuilder()
                .setModuleId(x.moduleId().getId())
                .setFileId(x.fileId().getId())
                .setCallableId(x.callableId().getIndex())
                .setRole(x.role().name())
                .setOrigin(span(x.origin()))
                .build();
    }

    private static IRLifecycleCallableReference ref(IRBackendWire.LifecycleRef x) {
        require(
                x.hasModuleId()
                        && x.hasFileId()
                        && x.hasCallableId()
                        && x.getCallableId() >= 0
                        && x.hasOrigin(),
                "invalid lifecycle reference");
        return new IRLifecycleCallableReference(
                module(x.getModuleId()),
                file(x.getFileId()),
                new CallableId(x.getCallableId()),
                IRLifecycleCallableRole.valueOf(x.getRole()),
                decodeSpan(x.getOrigin()));
    }

    static IRBackend decode(IRBackendWire.Backend w) {
        require(
                w.hasEntryModuleId() && w.hasRegistry() && w.hasReservedMetadata(),
                "missing backend fields");
        var modules =
                w.getModulesList().stream()
                        .map(
                                x ->
                                        new ModuleReference(
                                                x.getProject(),
                                                ReadOnlyList.wrap(x.getPathSegmentsList())))
                        .toList();
        var callables =
                w.getCallablesList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasModuleId() && x.hasArity() && x.getArity() >= 0,
                                            "invalid callable");
                                    return new CallableSignatureRef(
                                            module(x.getModuleId()),
                                            x.getName(),
                                            x.getArity(),
                                            x.getTypeShape());
                                })
                        .toList();
        var intrinsics =
                w.getIntrinsicsList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasVersion() && x.getVersion() >= 0,
                                            "invalid intrinsic");
                                    return new IntrinsicReference(x.getName(), x.getVersion());
                                })
                        .toList();
        var summaries =
                w.getSummariesList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasParameterCount()
                                                    && x.getParameterCount() >= 0
                                                    && x.hasExplicitReturnType(),
                                            "invalid function summary");
                                    return new IRFunction(
                                            x.hasFileId() ? file(x.getFileId()) : null,
                                            x.hasName() ? x.getName() : null,
                                            x.getParameterCount(),
                                            x.getExplicitReturnType(),
                                            x.hasSpan() ? decodeSpan(x.getSpan()) : null);
                                })
                        .toList();
        var globals =
                w.getGlobalsList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasFileId()
                                                    && x.hasModuleId()
                                                    && x.hasSlot()
                                                    && x.getSlot() >= 0
                                                    && x.hasHidden()
                                                    && x.hasOrigin()
                                                    && x.hasSpan(),
                                            "invalid global");
                                    var o = x.getOrigin();
                                    require(
                                            o.hasFileId() && o.hasModuleId() && o.hasSpan(),
                                            "invalid global origin");
                                    return new IRGlobal(
                                            file(x.getFileId()),
                                            module(x.getModuleId()),
                                            x.getName(),
                                            x.getTypeSurface(),
                                            x.getSlot(),
                                            IRGlobalVisibility.valueOf(x.getVisibility()),
                                            x.getHidden(),
                                            IRHiddenGlobalKind.valueOf(x.getHiddenKind()),
                                            new IRGlobalOrigin(
                                                    file(o.getFileId()),
                                                    module(o.getModuleId()),
                                                    o.getUserSymbol(),
                                                    decodeSpan(o.getSpan()),
                                                    o.getFallbackLabel()),
                                            decodeSpan(x.getSpan()));
                                })
                        .toList();
        var synthetic =
                w.getSyntheticFunctionsList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasModuleId() && x.hasOriginFileId() && x.hasSpan(),
                                            "invalid synthetic");
                                    return new IRSyntheticFunction(
                                            module(x.getModuleId()),
                                            x.getName(),
                                            IRSyntheticCallableKind.valueOf(x.getKind()),
                                            new IRSyntheticOrigin(
                                                    file(x.getOriginFileId()),
                                                    x.getAnchor(),
                                                    decodeSpan(x.getSpan())));
                                })
                        .toList();
        var functions =
                w.getFunctionsList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasFileId()
                                                    && x.hasModuleId()
                                                    && x.hasCallableId()
                                                    && x.getCallableId() >= 0
                                                    && x.hasSourceStart()
                                                    && x.hasSourceEnd()
                                                    && x.hasParamSlots()
                                                    && x.hasLocalSlots()
                                                    && x.hasReturnSlots()
                                                    && x.hasMaxStackSlots()
                                                    && x.getParamSlots() >= 0
                                                    && x.getLocalSlots() >= 0
                                                    && x.getReturnSlots() >= 0
                                                    && x.getMaxStackSlots() >= 0
                                                    && x.hasSpan()
                                                    && x.hasMetadata()
                                                    && x.hasSemanticFacts(),
                                            "invalid function");
                                    return new IRBackendExecutableFunction(
                                            file(x.getFileId()),
                                            module(x.getModuleId()),
                                            x.getName(),
                                            new CallableId(x.getCallableId()),
                                            x.getSourceStart(),
                                            x.getSourceEnd(),
                                            x.getParamSlots(),
                                            x.getLocalSlots(),
                                            x.getReturnSlots(),
                                            x.getMaxStackSlots(),
                                            ReadOnlyList.wrap(
                                                    x.getInstructionsList().stream()
                                                            .map(InstructionCodec::decode)
                                                            .toList()),
                                            decodeSpan(x.getSpan()),
                                            RegistryCodec.decodeMetadata(x.getMetadata()),
                                            FactsCodec.decode(x.getSemanticFacts()));
                                })
                        .toList();
        IRLifecycleDeclaration lifecycle = null;
        if (w.hasLifecycle()) {
            var l = w.getLifecycle();
            var lm =
                    l.getModulesList().stream()
                            .map(
                                    x -> {
                                        require(x.hasModuleId(), "missing lifecycle module");
                                        return new IRLifecycleModuleDeclaration(
                                                module(x.getModuleId()),
                                                ReadOnlyList.wrap(
                                                        x.getFileInitializersList().stream()
                                                                .map(GraphCodec::ref)
                                                                .toList()));
                                    })
                            .toList();
            lifecycle =
                    new IRLifecycleDeclaration(
                            ReadOnlyList.wrap(lm),
                            l.hasProjectInit() ? ref(l.getProjectInit()) : null,
                            l.hasFrameRoot() ? ref(l.getFrameRoot()) : null,
                            ReadOnlyList.wrap(
                                    l.getBootstrapCallsList().stream()
                                            .map(InstructionCodec::host)
                                            .toList()));
        }
        var rom =
                w.getRomAssetsList().stream()
                        .map(
                                x -> {
                                    require(
                                            x.hasId() && x.getId() > 0 && x.hasPayload(),
                                            "invalid ROM asset");
                                    var fields =
                                            x.getRelocationsList().stream()
                                                    .map(
                                                            f -> {
                                                                require(
                                                                        f.hasOffset()
                                                                                && f.getOffset()
                                                                                        >= 0,
                                                                        "invalid relocation");
                                                                return new IRRomAsset.StringField(
                                                                        f.getOffset(), f.getText());
                                                            })
                                                    .toList();
                                    return new IRRomAsset(
                                            x.getId(),
                                            x.getPayload().toByteArray(),
                                            ReadOnlyList.wrap(fields));
                                })
                        .toList();
        return IRBackend.builder()
                .entryPointModuleId(module(w.getEntryModuleId()))
                .entryPointCallableName(w.getEntryCallableName())
                .modulePool(ReadOnlyList.wrap(modules))
                .callableSignatures(ReadOnlyList.wrap(callables))
                .intrinsicPool(ReadOnlyList.wrap(intrinsics))
                .functions(ReadOnlyList.wrap(summaries))
                .globals(ReadOnlyList.wrap(globals))
                .syntheticFunctions(ReadOnlyList.wrap(synthetic))
                .executableFunctions(ReadOnlyList.wrap(functions))
                .registry(RegistryCodec.decode(w.getRegistry()))
                .reservedMetadata(ReservedMetadataCodec.decode(w.getReservedMetadata()))
                .lifecycleDeclaration(lifecycle)
                .romAssets(ReadOnlyList.wrap(rom))
                .build();
    }
}
