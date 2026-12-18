package p.studio.compiler.pbs.lowering;

import static p.studio.compiler.pbs.lowering.PbsExecutableLoweringModels.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map.Entry;
import java.util.stream.IntStream;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRReservedMetadata;
import p.studio.compiler.models.registry.IRRegistry.Implementation;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.IntrinsicReference;
import p.studio.compiler.source.tables.IntrinsicTable;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.json.ImmutableJson;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsExecutableLoweringService {
    private final PbsCallableShapeSurfaceService callableShapeSurfaceService =
            new PbsCallableShapeSurfaceService();
    private final PbsExecutableMetadataIndexFactory metadataIndexFactory =
            new PbsExecutableMetadataIndexFactory();
    private final PbsExecutableCallableRegistryFactory callableRegistryFactory =
            new PbsExecutableCallableRegistryFactory();
    private final PbsExecutableBodyLowerer bodyLowerer = new PbsExecutableBodyLowerer();

    public PbsExecutableLoweringResult lower(
            final FileId fileId,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final ModuleId moduleId,
            final IRReservedMetadata reservedMetadata,
            final NameTable nameTable,
            final FESurfaceContext feSurfaceContext,
            final DiagnosticSink diagnostics,
            final ReadOnlyList<PbsFrontendCompiler.ImportedCallableSurface> importedCallables,
            final ReadOnlyList<PbsFrontendCompiler.ImportedGlobalSurface> importedGlobals) {
        final var normalizedModuleId = moduleId == null ? ModuleId.none() : moduleId;
        final var metadataIndex =
                metadataIndexFactory.create(
                        ast,
                        supplementalTopDecls,
                        reservedMetadata,
                        nameTable,
                        feSurfaceContext,
                        diagnostics,
                        importedGlobals);
        final var callableRegistry =
                callableRegistryFactory.create(
                        ast,
                        normalizedModuleId,
                        nameTable,
                        metadataIndex.builtinCanonicalBySourceType(),
                        importedCallables,
                        metadataIndex.types());
        for (var entry : callableRegistry.callableSignatureByCallableId().entrySet()) {
            var signature =
                    metadataIndex
                            .types()
                            .signatures
                            .get(entry.getValue().callableName() + "#" + entry.getValue().arity());
            if (signature != null)
                callableRegistry
                        .returnSlotsByCallableId()
                        .put(
                                entry.getKey(),
                                metadataIndex
                                        .types()
                                        .returnSlots(
                                                signature.returnKind(), signature.returnType()));
        }
        for (var callable : callableRegistry.localCallables()) {
            var f = callable.functionDecl();
            callableRegistry
                    .returnSlotsByCallableId()
                    .put(
                            callableRegistry.callableIdByDeclaration().get(callable),
                            metadataIndex.types().returnSlots(f.returnKind(), f.returnType()));
            metadataIndex
                    .types()
                    .signatures
                    .put(
                            callable.callableName() + "#" + f.parameters().size(),
                            new PbsAst.FunctionSignature(
                                    f.name(),
                                    f.parameters(),
                                    f.returnKind(),
                                    f.returnType(),
                                    f.resultErrorType(),
                                    f.attributes(),
                                    f.span()));
        }
        for (var implementation : metadataIndex.types().implementations) {
            var methods = new ArrayList<CallableId>();
            var contract = metadataIndex.types().contract(implementation.contractType());
            for (var signature : contract.signatures()) {
                var candidates =
                        callableRegistry.localCallables().stream()
                                .filter(callable ->
                                        callable.callableName()
                                                        .equals(
                                                                metadataIndex
                                                                        .types()
                                                                        .implementationCallableName(
                                                                                implementation,
                                                                                signature.name()))
                                                && callable.functionDecl().parameters().size()
                                                        == signature.parameters().size() + 1
                                                && callable.functionDecl().returnKind()
                                                        == signature.returnKind()
                                                && metadataIndex
                                                        .types()
                                                        .key(
                                                                callable.functionDecl()
                                                                        .resultErrorType())
                                                        .equals(
                                                                metadataIndex
                                                                        .types()
                                                                        .key(
                                                                                signature
                                                                                        .resultErrorType()))
                                                && metadataIndex
                                                        .types()
                                                        .shapeKey(
                                                                callable.functionDecl()
                                                                        .returnType())
                                                        .equals(
                                                                metadataIndex
                                                                        .types()
                                                                        .shapeKey(
                                                                                signature
                                                                                        .returnType()))
                                                && IntStream.range(0, signature.parameters().size())
                                                        .allMatch(i ->
                                                                metadataIndex
                                                                        .types()
                                                                        .key(
                                                                                callable.functionDecl()
                                                                                        .parameters()
                                                                                        .get(i + 1)
                                                                                        .typeRef())
                                                                        .equals(
                                                                                metadataIndex
                                                                                        .types()
                                                                                        .key(
                                                                                                signature
                                                                                                        .parameters()
                                                                                                        .get(
                                                                                                                i)
                                                                                                        .typeRef()))))
                                .toList();
                if (candidates.size() != 1)
                    throw new IllegalStateException(
                            "Implementation method requires exact callable resolution");
                methods.add(callableRegistry.callableIdByDeclaration().get(candidates.getFirst()));
            }
            metadataIndex
                    .types()
                    .runtimeImplementations
                    .add(
                            new Implementation(
                                    "pbs:impl:"
                                            + metadataIndex
                                                    .types()
                                                    .key(
                                                            PbsRuntimeTypes.type(
                                                                    implementation.ownerName()))
                                            + ":"
                                            + metadataIndex
                                                    .types()
                                                    .key(implementation.contractType()),
                                    metadataIndex
                                            .types()
                                            .registryType(
                                                    PbsRuntimeTypes.type(
                                                            implementation.ownerName())),
                                    metadataIndex
                                            .types()
                                            .registryType(implementation.contractType()),
                                    ReadOnlyList.wrap(methods)));
        }
        final var intrinsicIdTable = new IntrinsicTable();
        final var executableFunctions =
                new ArrayList<IRBackendExecutableFunction>(
                        callableRegistry.localCallables().size());

        for (final var callable : callableRegistry.localCallables()) {
            final var loweredFunction =
                    lowerExecutableFunction(
                            fileId,
                            normalizedModuleId,
                            callable,
                            callableRegistry,
                            diagnostics,
                            nameTable,
                            metadataIndex,
                            intrinsicIdTable);
            if (loweredFunction != null) {
                executableFunctions.add(loweredFunction);
            }
        }

        for (int i = 0; i < metadataIndex.types().closureBodies.size(); i++) {
            var generated = metadataIndex.types().closureBodies.get(i);
            var callable =
                    new PbsLowerableCallable(generated.function().name(), generated.function());
            var lowered =
                    lowerExecutableFunction(
                            fileId,
                            normalizedModuleId,
                            callable,
                            callableRegistry,
                            diagnostics,
                            nameTable,
                            metadataIndex,
                            intrinsicIdTable);
            if (lowered != null) executableFunctions.add(lowered);
        }

        final var intrinsicPool = new ArrayList<IntrinsicReference>(intrinsicIdTable.size());
        for (final var intrinsicId : intrinsicIdTable.identifiers()) {
            intrinsicPool.add(intrinsicIdTable.get(intrinsicId));
        }
        return new PbsExecutableLoweringResult(
                ReadOnlyList.wrap(executableFunctions),
                ReadOnlyList.wrap(
                        callableRegistry.callableSignatureByCallableId().entrySet().stream()
                                .sorted(Comparator.comparingInt(e -> e.getKey().getIndex()))
                                .map(Entry::getValue)
                                .toList()),
                ReadOnlyList.wrap(intrinsicPool),
                metadataIndex.types().registry());
    }

    public String callableShapeSurfaceOf(final PbsAst.FunctionDecl functionDecl) {
        return callableShapeSurfaceService.callableShapeSurfaceOf(functionDecl);
    }

    private IRBackendExecutableFunction lowerExecutableFunction(
            final FileId fileId,
            final ModuleId moduleId,
            final PbsLowerableCallable callable,
            final PbsExecutableCallableRegistry callableRegistry,
            final DiagnosticSink diagnostics,
            final NameTable nameTable,
            final PbsExecutableMetadataIndex metadataIndex,
            final IntrinsicTable intrinsicIdTable) {
        final var functionDecl = callable.functionDecl();
        final var functionCallableId = callableRegistry.callableIdByDeclaration().get(callable);
        if (functionCallableId == null) {
            return null;
        }
        final var loweredBody =
                bodyLowerer.lower(
                        functionDecl,
                        callable.callableName(),
                        fileId.getId() + "." + functionCallableId.getIndex(),
                        diagnostics,
                        nameTable,
                        metadataIndex,
                        callableRegistry,
                        intrinsicIdTable);
        if (loweredBody == null) {
            return null;
        }
        return new IRBackendExecutableFunction(
                fileId,
                moduleId,
                callable.callableName(),
                functionCallableId,
                safeToInt(functionDecl.span().getStart()),
                safeToInt(functionDecl.span().getEnd()),
                functionDecl.parameters().stream()
                        .mapToInt(p -> metadataIndex.types().slots(p.typeRef()))
                        .sum(),
                loweredBody.localSlots(),
                metadataIndex
                        .types()
                        .returnSlots(functionDecl.returnKind(), functionDecl.returnType()),
                loweredBody.maxStackSlots(),
                loweredBody.instructions(),
                functionDecl.span(),
                metadataIndex.types().metadata(functionDecl),
                ImmutableJson.fields(
                        "construction",
                        "function",
                        "symbol",
                        callable.callableName(),
                        "declaredTypes",
                        metadataIndex.types().canonical(functionDecl.returnType()),
                        "parameterTypes",
                        functionDecl.parameters().stream()
                                .map(p -> metadataIndex.types().canonical(p.typeRef()))
                                .toList(),
                        "debugLocals",
                        loweredBody.debugLocals()));
    }

    private int safeToInt(final long value) {
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }
}
