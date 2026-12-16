package p.studio.compiler.pbs.lowering;

import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.NameId;
import p.studio.compiler.source.tables.IntrinsicTable;
import p.studio.compiler.source.tables.NameTable;

import java.util.*;

import static p.studio.compiler.pbs.lowering.PbsExecutableLoweringModels.*;

final class PbsExecutableLoweringContext {
    private final DiagnosticSink diagnostics;
    private final NameTable nameTable;
    private final PbsExecutableMetadataIndex metadataIndex;
    private final PbsExecutableCallableRegistry callableRegistry;
    private final IntrinsicTable intrinsicIdTable;
    final String closureNamespace;
    private final Map<NameId, Integer> localSlotByNameId;
    private final Map<NameId, PbsTupleProjection> localTupleProjectionByNameId = new HashMap<>();
    private final Map<NameId, String> localOwnerByNameId;
    private final ArrayList<IRBackendExecutableFunction.Instruction> instructions = new ArrayList<>();
    private final ArrayDeque<PbsLoopTargets> loopTargets = new ArrayDeque<>();
    final ArrayList<Map<String, Object>> debugLocals = new ArrayList<>();
    final ArrayDeque<Long> debugScopeEnds = new ArrayDeque<>();
    final Map<String, p.studio.compiler.pbs.ast.PbsAst.TypeRef> localTypes = new HashMap<>();
    p.studio.compiler.pbs.ast.PbsAst.TypeRef expectedType;
    p.studio.compiler.pbs.ast.PbsAst.TypeRef returnType;
    PbsExecutableCallableRegistry callableRegistry() { return callableRegistry; }
    PbsRuntimeTypes types() { return metadataIndex.types(); }
    p.studio.compiler.pbs.ast.PbsAst.ReturnKind returnKind;
    p.studio.compiler.pbs.ast.PbsAst.TypeRef resultErrorType;
    String serviceOwner;
    java.util.Map<String, Object> lastCallFacts = java.util.Map.of();
    private int nextLabelId = 0;
    private int nextLocalSlot;

    PbsExecutableLoweringContext(
            final DiagnosticSink diagnostics,
            final NameTable nameTable,
            final PbsExecutableMetadataIndex metadataIndex,
            final PbsExecutableCallableRegistry callableRegistry,
            final IntrinsicTable intrinsicIdTable,
            final String closureNamespace,
            final Map<NameId, Integer> localSlotByNameId,
            final Map<NameId, String> localOwnerByNameId,
            final int initialLocalSlot) {
        this.diagnostics = diagnostics;
        this.nameTable = nameTable;
        this.metadataIndex = metadataIndex;
        this.callableRegistry = callableRegistry;
        this.intrinsicIdTable = intrinsicIdTable;
        this.closureNamespace = closureNamespace;
        this.localSlotByNameId = localSlotByNameId == null ? new HashMap<>() : localSlotByNameId;
        this.localOwnerByNameId = localOwnerByNameId == null ? new HashMap<>() : localOwnerByNameId;
        this.nextLocalSlot = Math.max(0, initialLocalSlot);
    }

    DiagnosticSink diagnostics() {
        return diagnostics;
    }

    NameTable nameTable() {
        return nameTable;
    }

    Map<NameId, List<p.studio.compiler.models.IRReservedMetadata.HostMethodBinding>> hostByMethodName() {
        return metadataIndex.hostByMethodName();
    }

    Map<NameId, String> builtinConstOwnerByNameId() {
        return metadataIndex.builtinConstOwnerByNameId();
    }

    Map<NameId, p.studio.compiler.models.IRReservedMetadata.BuiltinConstSurface> builtinConstByNameId() {
        return metadataIndex.builtinConstByNameId();
    }

    Map<NameId, Integer> globalSlotByNameId() {
        return metadataIndex.globalSlotByNameId();
    }

    Map<NameId, p.studio.compiler.pbs.ast.PbsAst.ConstDecl> constDeclByNameId() {
        return metadataIndex.constDeclByNameId();
    }

    Map<String, Addressable> addressableByAddress() {
        return metadataIndex.addressableByAddress();
    }

    Map<String, String> builtinCanonicalBySourceType() {
        return metadataIndex.builtinCanonicalBySourceType();
    }

    Map<PbsIntrinsicOwnerMethodKey, List<p.studio.compiler.models.IRReservedMetadata.IntrinsicSurface>> intrinsicByOwnerAndMethod() {
        return metadataIndex.intrinsicByOwnerAndMethod();
    }

    Map<PbsIntrinsicCanonicalKey, String> intrinsicReturnOwnerByCanonical() {
        return metadataIndex.intrinsicReturnOwnerByCanonical();
    }

    p.studio.compiler.source.identifiers.CallableId exactLocalCallable(String name,
            java.util.List<p.studio.compiler.pbs.ast.PbsAst.TypeRef> parameterTypes,
            p.studio.compiler.pbs.ast.PbsAst.TypeRef returnType) {
        return exactLocalCallable(name, parameterTypes, returnType, p.studio.compiler.pbs.ast.PbsAst.ReturnKind.PLAIN, null);
    }

    p.studio.compiler.source.identifiers.CallableId exactLocalCallable(String name,
            java.util.List<p.studio.compiler.pbs.ast.PbsAst.TypeRef> parameterTypes,
            p.studio.compiler.pbs.ast.PbsAst.TypeRef returnType,
            p.studio.compiler.pbs.ast.PbsAst.ReturnKind kind,
            p.studio.compiler.pbs.ast.PbsAst.TypeRef errorType) {
        for (var callable : callableRegistry.localCallables()) {
            var parameters = callable.functionDecl().parameters();
            if (!callable.callableName().equals(name) || parameters.size() != parameterTypes.size()) continue;
            boolean matches = (callable.functionDecl().returnKind() == p.studio.compiler.pbs.ast.PbsAst.ReturnKind.RESULT)
                    == (kind == p.studio.compiler.pbs.ast.PbsAst.ReturnKind.RESULT)
                    && types().key(callable.functionDecl().resultErrorType()).equals(types().key(errorType));
            for (int i = 0; i < parameters.size(); i++)
                matches &= types().key(parameters.get(i).typeRef()).equals(types().key(parameterTypes.get(i)));
            matches &= types().shapeKey(callable.functionDecl().returnType()).equals(types().shapeKey(returnType));
            if (matches) return callableRegistry.callableIdByDeclaration().get(callable);
        }
        var formatter = new PbsCallableShapeSurfaceService();
        var inputs = "(" + parameterTypes.stream().map(formatter::typeSurfaceKey)
                .collect(java.util.stream.Collectors.joining(",")) + ")->";
        var output = returnType == null || returnType.kind() == p.studio.compiler.pbs.ast.PbsAst.TypeRefKind.UNIT
                ? "unit" : formatter.typeSurfaceKey(returnType);
        if (kind == p.studio.compiler.pbs.ast.PbsAst.ReturnKind.RESULT)
            output = "result<" + formatter.typeSurfaceKey(errorType) + ">" + formatter.typeSurfaceKey(returnType);
        final var expectedOutput = output;
        var importedIds = callableIdsByNameAndArity().getOrDefault(new PbsCallableResolutionKey(nameTable().register(name), parameterTypes.size()), java.util.List.of());
        var separator = name.indexOf('.');
        var ownerDeclaration = separator < 0 ? null : types().contractTypes.declaration(types().sourceType(name.substring(0,separator)));
        var candidates = callableSignatureByCallableId().entrySet().stream().filter(entry ->
                importedIds.contains(entry.getKey()) && entry.getValue().arity() == parameterTypes.size()
                && (ownerDeclaration == null || callableRegistry.ownerDeclarations().getOrDefault(entry.getKey(), java.util.Set.of()).isEmpty()
                    || callableRegistry.ownerDeclarations().get(entry.getKey()).contains(ownerDeclaration.span()))
                && normalizeShape(entry.getValue().typeShape()).equals(normalizeShape(inputs + expectedOutput))).toList();
        if (candidates.size() == 1) return candidates.getFirst().getKey();
        return null;
    }

    private String normalizeShape(String shape) {
        var normalized = shape.replace(" ", "");
        for (var alias : types().aliases.entrySet()) normalized = normalized.replaceAll(
                "simple:" + java.util.regex.Pattern.quote(alias.getKey()) + "(?=[<>,()]|$)",
                java.util.regex.Matcher.quoteReplacement("simple:" + alias.getValue()));
        return normalized;
    }

    Map<PbsCallableResolutionKey, List<p.studio.compiler.source.identifiers.CallableId>> callableIdsByNameAndArity() {
        return callableRegistry.callableIdsByNameAndArity();
    }

    Map<p.studio.compiler.source.identifiers.CallableId, p.studio.compiler.source.tables.CallableSignatureRef> callableSignatureByCallableId() {
        return callableRegistry.callableSignatureByCallableId();
    }

    Map<p.studio.compiler.source.identifiers.CallableId, Integer> returnSlotsByCallableId() {
        return callableRegistry.returnSlotsByCallableId();
    }

    Map<p.studio.compiler.source.identifiers.CallableId, String> returnOwnerByCallableId() {
        return callableRegistry.returnOwnerByCallableId();
    }

    Map<p.studio.compiler.source.identifiers.CallableId, PbsTupleProjection> tupleProjectionByCallableId() {
        return callableRegistry.tupleProjectionByCallableId();
    }

    IntrinsicTable intrinsicIdTable() {
        return intrinsicIdTable;
    }

    Map<NameId, Integer> localSlotByNameId() {
        return localSlotByNameId;
    }

    String resolveLocalOwner(final String localName) {
        if (localName == null || localName.isBlank()) {
            return "";
        }
        return localOwnerByNameId.getOrDefault(nameTable.register(localName), "");
    }

    void bindLocalOwner(
            final String localName,
            final String ownerCanonicalName) {
        if (localName == null || localName.isBlank()) {
            return;
        }
        final var nameId = nameTable.register(localName);
        if (ownerCanonicalName == null || ownerCanonicalName.isBlank()) {
            localOwnerByNameId.remove(nameId);
            return;
        }
        localOwnerByNameId.put(nameId, ownerCanonicalName);
    }

    Integer resolveLocalSlot(final String localName) {
        if (localName == null || localName.isBlank()) {
            return null;
        }
        return localSlotByNameId.get(nameTable.register(localName));
    }

    PbsTupleProjection resolveLocalTupleProjection(final String localName) {
        if (localName == null || localName.isBlank()) {
            return null;
        }
        return localTupleProjectionByNameId.get(nameTable.register(localName));
    }

    Integer resolveGlobalSlot(final String globalName) {
        if (globalName == null || globalName.isBlank()) {
            return null;
        }
        return globalSlotByNameId().get(nameTable.register(globalName));
    }

    p.studio.compiler.pbs.ast.PbsAst.ConstDecl resolveConstDecl(final String constName) {
        if (constName == null || constName.isBlank()) {
            return null;
        }
        return constDeclByNameId().get(nameTable.register(constName));
    }

    Integer resolveIntegerMember(String address) {
        if (address == null) return null;
        int separator = address.indexOf('/');
        if (separator < 0) return null;
        var owner = addressableByAddress().get(address.substring(0, separator));
        return owner == null ? null : owner.integerMembers().get(address.substring(separator + 1));
    }

    Integer resolveAssetId(final String address) {
        if (address == null || address.isBlank()) {
            return null;
        }
        final var addressable = addressableByAddress().get(address);
        return addressable == null ? null : addressable.assetId();
    }

    int declareLocalSlot(final String localName) {
        return declareLocalSlots(localName, 1);
    }

    int declareLocalSlots(
            final String localName,
            final int slotCount) {
        final var nameId = nameTable.register(localName);
        final var existing = localSlotByNameId.get(nameId);
        if (existing != null) {
            return existing;
        }
        final var slot = nextLocalSlot;
        nextLocalSlot += Math.max(1, slotCount);
        localSlotByNameId.put(nameId, slot);
        return slot;
    }

    void bindLocalTupleProjection(
            final String localName,
            final PbsTupleProjection tupleProjection) {
        if (localName == null || localName.isBlank()) {
            return;
        }
        final var nameId = nameTable.register(localName);
        if (tupleProjection == null) {
            localTupleProjectionByNameId.remove(nameId);
            return;
        }
        localTupleProjectionByNameId.put(nameId, tupleProjection);
    }

    record ScopeSnapshot(Map<NameId, Integer> slots, Map<NameId, String> owners,
            Map<NameId, PbsTupleProjection> projections,
            Map<String, p.studio.compiler.pbs.ast.PbsAst.TypeRef> types) {}

    ScopeSnapshot snapshotScope() {
        return new ScopeSnapshot(new HashMap<>(localSlotByNameId), new HashMap<>(localOwnerByNameId),
                new HashMap<>(localTupleProjectionByNameId), new HashMap<>(localTypes));
    }

    void restoreScope(ScopeSnapshot scope) {
        localSlotByNameId.clear(); localSlotByNameId.putAll(scope.slots());
        localOwnerByNameId.clear(); localOwnerByNameId.putAll(scope.owners());
        localTupleProjectionByNameId.clear(); localTupleProjectionByNameId.putAll(scope.projections());
        localTypes.clear(); localTypes.putAll(scope.types());
    }

    int nextLocalSlot() {
        return nextLocalSlot;
    }

    ArrayList<IRBackendExecutableFunction.Instruction> instructions() {
        return instructions;
    }

    ArrayDeque<PbsLoopTargets> loopTargets() {
        return loopTargets;
    }

    void pushLoop(
            final String continueLabel,
            final String breakLabel) {
        loopTargets.push(new PbsLoopTargets(continueLabel, breakLabel));
    }

    void popLoop() {
        loopTargets.pop();
    }

    String nextLabel(final String prefix) {
        return "__" + prefix + "_" + nextLabelId++;
    }
}
