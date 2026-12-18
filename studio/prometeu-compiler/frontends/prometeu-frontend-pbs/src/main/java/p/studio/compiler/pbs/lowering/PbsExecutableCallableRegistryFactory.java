package p.studio.compiler.pbs.lowering;

import static p.studio.compiler.pbs.lowering.PbsExecutableLoweringModels.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.PbsCallableSlotCounter;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.PbsTypeSubstitution;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsGlobalDependencySupport;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.*;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsExecutableCallableRegistryFactory {
    private final PbsCallableShapeSurfaceService callableShapeSurfaceService =
            new PbsCallableShapeSurfaceService();

    PbsExecutableCallableRegistry create(
            final PbsAst.File ast,
            final ModuleId moduleId,
            final NameTable nameTable,
            final Map<String, String> builtinCanonicalBySourceType,
            final ReadOnlyList<PbsFrontendCompiler.ImportedCallableSurface> importedCallables,
            final PbsRuntimeTypes types) {
        final var callableIdTable = new CallableTable();
        final var callableIdsByNameAndArity =
                new HashMap<PbsCallableResolutionKey, List<CallableId>>();
        final var callableIdByDeclaration = new HashMap<PbsLowerableCallable, CallableId>();
        final var returnSlotsByCallableId = new HashMap<CallableId, Integer>();
        final var returnOwnerByCallableId = new HashMap<CallableId, String>();
        final var tupleProjectionByCallableId = new HashMap<CallableId, PbsTupleProjection>();
        final var typeSurfaceTable = new TypeSurfaceTable();
        final var callableShapeTable = new CallableShapeTable();
        final var localCallables = collectLocalLowerableCallables(ast, types);

        registerLocalCallables(
                moduleId,
                nameTable,
                callableIdTable,
                callableIdsByNameAndArity,
                callableIdByDeclaration,
                returnSlotsByCallableId,
                returnOwnerByCallableId,
                tupleProjectionByCallableId,
                typeSurfaceTable,
                callableShapeTable,
                localCallables,
                builtinCanonicalBySourceType);
        registerImportedCallables(
                nameTable,
                callableIdTable,
                callableIdsByNameAndArity,
                returnSlotsByCallableId,
                tupleProjectionByCallableId,
                returnOwnerByCallableId,
                importedCallables,
                builtinCanonicalBySourceType);

        var ownerDeclarations = new HashMap<CallableId, Set<Span>>();
        for (var imported : importedCallables)
            if (!imported.ownerDeclaration().isNone()) {
                var id =
                        callableIdTable.register(
                                imported.moduleId(),
                                imported.targetName(),
                                imported.arity(),
                                imported.shapeSurface());
                ownerDeclarations
                        .computeIfAbsent(id, ignored -> new HashSet<>())
                        .add(imported.ownerDeclaration());
            }
        final var callableSignatureByCallableId = new HashMap<CallableId, CallableSignatureRef>();
        final var callableSignatures = new ArrayList<CallableSignatureRef>(callableIdTable.size());
        for (final var callableId : callableIdTable.identifiers()) {
            final var signature = callableIdTable.get(callableId);
            callableSignatureByCallableId.put(callableId, signature);
            callableSignatures.add(signature);
        }
        return new PbsExecutableCallableRegistry(
                localCallables,
                callableIdByDeclaration,
                callableIdsByNameAndArity,
                callableSignatureByCallableId,
                ownerDeclarations,
                returnSlotsByCallableId,
                returnOwnerByCallableId,
                tupleProjectionByCallableId,
                ReadOnlyList.wrap(callableSignatures));
    }

    private ReadOnlyList<PbsLowerableCallable> collectLocalLowerableCallables(
            final PbsAst.File ast, PbsRuntimeTypes types) {
        final var callables = new ArrayList<PbsLowerableCallable>();
        var globals = new LinkedHashMap<String, PbsAst.GlobalDecl>();
        for (var declaration : ast.topDecls())
            if (declaration instanceof PbsAst.GlobalDecl global) globals.put(global.name(), global);
        if (!globals.isEmpty()) {
            var statements = new ArrayList<PbsAst.Statement>();
            var visited = new HashSet<String>();
            for (var name : globals.keySet())
                appendGlobalInitialization(name, globals, visited, statements);
            var name = "$globals." + ast.span().getFileId().getId();
            var function =
                    new PbsAst.FunctionDecl(
                            name,
                            ReadOnlyList.empty(),
                            PbsAst.ReturnKind.EXPLICIT_UNIT,
                            PbsAst.TypeRef.unit(ast.span()),
                            null,
                            ReadOnlyList.empty(),
                            PbsAst.LifecycleMarker.NONE,
                            new PbsAst.Block(ReadOnlyList.wrap(statements), null, ast.span()),
                            ast.span());
            callables.add(new PbsLowerableCallable(name, function));
        }
        for (final var functionDecl : ast.functions()) {
            callables.add(new PbsLowerableCallable(functionDecl.name(), functionDecl));
        }
        for (final var topDecl : ast.topDecls()) {
            if (topDecl instanceof PbsAst.StructDecl struct) {
                for (var method : struct.methods())
                    callables.add(
                            new PbsLowerableCallable(
                                    struct.name() + "." + method.name(),
                                    withReceiver(method, struct.name(), "this")));
                for (var ctor : struct.ctors()) {
                    var statements = new ArrayList<PbsAst.Statement>();
                    for (var field : struct.fields()) {
                        if (field.defaultValue() == null) continue;
                        statements.add(
                                new PbsAst.AssignStatement(
                                        new PbsAst.LValue(
                                                "this",
                                                ReadOnlyList.from(field.name()),
                                                field.span()),
                                        PbsAst.AssignOperator.ASSIGN,
                                        field.defaultValue(),
                                        field.span()));
                    }
                    statements.addAll(ctor.body().statements().asList());
                    var body =
                            new PbsAst.Block(
                                    ReadOnlyList.wrap(statements),
                                    ctor.body().tailExpression(),
                                    ctor.body().span());
                    var function =
                            new PbsAst.FunctionDecl(
                                    ctor.name(),
                                    ctor.parameters(),
                                    PbsAst.ReturnKind.EXPLICIT_UNIT,
                                    PbsAst.TypeRef.unit(ctor.span()),
                                    null,
                                    ReadOnlyList.empty(),
                                    PbsAst.LifecycleMarker.NONE,
                                    body,
                                    ctor.span());
                    callables.add(
                            new PbsLowerableCallable(
                                    struct.name() + ".$ctor." + ctor.name(),
                                    withReceiver(function, struct.name(), "this")));
                }
            }
            if (topDecl instanceof PbsAst.ImplementsDecl implementation) {
                for (var method : implementation.methods())
                    callables.add(
                            new PbsLowerableCallable(
                                    types.implementationCallableName(implementation, method.name()),
                                    withReceiver(
                                            method,
                                            implementation.ownerName(),
                                            implementation.binderName())));
            }
            if (!(topDecl instanceof PbsAst.ServiceDecl serviceDecl)) {
                continue;
            }
            callables.add(
                    new PbsLowerableCallable(
                            serviceDecl.name() + ".$instance", singletonAccessor(serviceDecl)));
            for (final var method : serviceDecl.methods()) {
                callables.add(
                        new PbsLowerableCallable(
                                serviceDecl.name() + "." + method.name(),
                                PbsTypeSubstitution.forOwner(method, serviceDecl.name())));
            }
        }
        return ReadOnlyList.wrap(callables);
    }

    private void appendGlobalInitialization(
            String name,
            Map<String, PbsAst.GlobalDecl> globals,
            Set<String> visited,
            ArrayList<PbsAst.Statement> statements) {
        if (!visited.add(name)) return;
        var global = globals.get(name);
        for (var dependency :
                PbsGlobalDependencySupport.collectDependencies(
                        global.initializer(), ModuleId.none(), globals.keySet(), Map.of()))
            if (globals.containsKey(dependency.globalName()))
                appendGlobalInitialization(dependency.globalName(), globals, visited, statements);
        statements.add(
                new PbsAst.AssignStatement(
                        new PbsAst.LValue(name, ReadOnlyList.empty(), global.span()),
                        PbsAst.AssignOperator.ASSIGN,
                        global.initializer(),
                        global.span()));
    }

    public static PbsAst.FunctionDecl singletonAccessor(PbsAst.ServiceDecl service) {
        var span = service.span();
        return new PbsAst.FunctionDecl(
                "$instance",
                ReadOnlyList.empty(),
                PbsAst.ReturnKind.PLAIN,
                PbsRuntimeTypes.type(service.name()),
                null,
                ReadOnlyList.empty(),
                PbsAst.LifecycleMarker.NONE,
                new PbsAst.Block(
                        ReadOnlyList.from(
                                new PbsAst.ReturnStatement(new PbsAst.ThisExpr(span), span)),
                        null,
                        span),
                span);
    }

    public static PbsAst.FunctionDecl withReceiver(
            PbsAst.FunctionDecl function, String owner, String receiver) {
        var params = new ArrayList<PbsAst.Parameter>();
        params.add(
                new PbsAst.Parameter(
                        receiver, PbsAst.TypeRef.simple(owner, function.span()), function.span()));
        for (var p : function.parameters())
            params.add(
                    new PbsAst.Parameter(
                            p.name(),
                            PbsTypeSubstitution.replaceSelf(p.typeRef(), owner),
                            p.span()));
        return new PbsAst.FunctionDecl(
                function.name(),
                ReadOnlyList.wrap(params),
                function.returnKind(),
                PbsTypeSubstitution.replaceSelf(function.returnType(), owner),
                function.resultErrorType(),
                function.attributes(),
                function.lifecycleMarker(),
                function.body(),
                function.span());
    }

    private void registerLocalCallables(
            final ModuleId moduleId,
            final NameTable nameTable,
            final CallableTable callableIdTable,
            final Map<PbsCallableResolutionKey, List<CallableId>> callableIdsByNameAndArity,
            final Map<PbsLowerableCallable, CallableId> callableIdByDeclaration,
            final Map<CallableId, Integer> returnSlotsByCallableId,
            final Map<CallableId, String> returnOwnerByCallableId,
            final Map<CallableId, PbsTupleProjection> tupleProjectionByCallableId,
            final TypeSurfaceTable typeSurfaceTable,
            final CallableShapeTable callableShapeTable,
            final ReadOnlyList<PbsLowerableCallable> localCallables,
            final Map<String, String> builtinCanonicalBySourceType) {
        for (final var declaredCallable : localCallables) {
            final var declaredFn = declaredCallable.functionDecl();
            final var callableShapeId =
                    callableShapeSurfaceService.callableShapeId(
                            declaredFn, typeSurfaceTable, callableShapeTable);
            final var callableId =
                    callableIdTable.register(
                            moduleId,
                            declaredCallable.callableName(),
                            declaredFn.parameters().size(),
                            callableShapeSurfaceService.callableShapeSurface(
                                    callableShapeId, typeSurfaceTable, callableShapeTable));
            callableIdByDeclaration.put(declaredCallable, callableId);
            callableIdsByNameAndArity
                    .computeIfAbsent(
                            new PbsCallableResolutionKey(
                                    nameTable.register(declaredCallable.callableName()),
                                    declaredFn.parameters().size()),
                            ignored -> new ArrayList<>())
                    .add(callableId);
            returnSlotsByCallableId.put(callableId, returnSlotsFor(declaredFn));
            final var returnOwner =
                    inferCallableReturnOwner(
                            declaredFn.returnKind(),
                            declaredFn.returnType(),
                            builtinCanonicalBySourceType);
            if (!returnOwner.isBlank()) {
                returnOwnerByCallableId.put(callableId, returnOwner);
            }
            final var tupleProjection =
                    tupleProjectionOf(declaredFn.returnKind(), declaredFn.returnType());
            if (tupleProjection != null) {
                tupleProjectionByCallableId.put(callableId, tupleProjection);
            }
        }
    }

    private void registerImportedCallables(
            final NameTable nameTable,
            final CallableTable callableIdTable,
            final Map<PbsCallableResolutionKey, List<CallableId>> callableIdsByNameAndArity,
            final Map<CallableId, Integer> returnSlotsByCallableId,
            final Map<CallableId, PbsTupleProjection> tupleProjectionByCallableId,
            final Map<CallableId, String> returnOwnerByCallableId,
            final ReadOnlyList<PbsFrontendCompiler.ImportedCallableSurface> importedCallables,
            final Map<String, String> builtinCanonicalBySourceType) {
        for (final var importedCallable : importedCallables) {
            final var callableId =
                    callableIdTable.register(
                            importedCallable.moduleId(),
                            importedCallable.targetName(),
                            importedCallable.arity(),
                            importedCallable.shapeSurface());
            callableIdsByNameAndArity
                    .computeIfAbsent(
                            new PbsCallableResolutionKey(
                                    nameTable.register(importedCallable.callableName()),
                                    importedCallable.arity()),
                            ignored -> new ArrayList<>())
                    .add(callableId);
            returnSlotsByCallableId.put(callableId, importedCallable.returnSlots());
            final var returnOwner =
                    inferCallableReturnOwner(
                            importedCallable.returnKind(),
                            importedCallable.returnType(),
                            builtinCanonicalBySourceType);
            if (!returnOwner.isBlank()) {
                returnOwnerByCallableId.put(callableId, returnOwner);
            }
            final var tupleProjection =
                    tupleProjectionOf(importedCallable.returnKind(), importedCallable.returnType());
            if (tupleProjection != null) {
                tupleProjectionByCallableId.put(callableId, tupleProjection);
            }
        }
    }

    private String inferCallableReturnOwner(
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final Map<String, String> builtinCanonicalBySourceType) {
        if (returnKind != PbsAst.ReturnKind.PLAIN
                || returnType == null
                || builtinCanonicalBySourceType == null) {
            return "";
        }
        final var unwrapped = unwrapGroup(returnType);
        if (unwrapped == null || unwrapped.kind() != PbsAst.TypeRefKind.SIMPLE) {
            return "";
        }
        return builtinCanonicalBySourceType.getOrDefault(unwrapped.name(), "");
    }

    private int returnSlotsFor(final PbsAst.FunctionDecl functionDecl) {
        return PbsCallableSlotCounter.returnSlots(
                functionDecl.returnKind(), functionDecl.returnType());
    }

    private PbsTupleProjection tupleProjectionOf(
            final PbsAst.ReturnKind returnKind, final PbsAst.TypeRef returnType) {
        if (returnKind != PbsAst.ReturnKind.PLAIN) {
            return null;
        }
        final var unwrapped = unwrapGroup(returnType);
        if (unwrapped == null || unwrapped.kind() != PbsAst.TypeRefKind.NAMED_TUPLE) {
            return null;
        }
        final var fieldsByLabel = new HashMap<String, PbsTupleFieldProjection>();
        var slotOffset = 0;
        for (final var field : unwrapped.fields()) {
            final var fieldSlotCount =
                    Math.max(
                            1,
                            PbsCallableSlotCounter.returnSlots(
                                    PbsAst.ReturnKind.PLAIN, field.typeRef()));
            if (field.label() != null && !field.label().isBlank()) {
                fieldsByLabel.put(
                        field.label(),
                        new PbsTupleFieldProjection(field.label(), slotOffset, fieldSlotCount));
            }
            slotOffset += fieldSlotCount;
        }
        return new PbsTupleProjection(slotOffset, Map.copyOf(fieldsByLabel));
    }

    private PbsAst.TypeRef unwrapGroup(final PbsAst.TypeRef typeRef) {
        if (typeRef == null) {
            return null;
        }
        if (typeRef.kind() != PbsAst.TypeRefKind.GROUP) {
            return typeRef;
        }
        return unwrapGroup(typeRef.inner());
    }
}
