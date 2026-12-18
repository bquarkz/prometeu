package p.studio.compiler.services;

import java.util.*;
import p.studio.compiler.models.IRReservedMetadata;
import p.studio.compiler.pbs.PbsCallableSlotCounter;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.PbsReservedMetadataExtractor;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lowering.PbsExecutableCallableRegistryFactory;
import p.studio.compiler.pbs.semantics.PbsGlobalDependencySupport;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.ModuleTable;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsImportedSemanticContextService {
    private final PbsReservedMetadataExtractor reservedMetadataExtractor;
    private final PbsFrontendCompiler frontendCompiler;

    PbsImportedSemanticContextService(
            final PbsReservedMetadataExtractor reservedMetadataExtractor,
            final PbsFrontendCompiler frontendCompiler) {
        this.reservedMetadataExtractor = reservedMetadataExtractor;
        this.frontendCompiler = frontendCompiler;
    }

    Map<FileId, PbsImportedSemanticContext> build(
            final ReadOnlyList<PbsParsedSourceFile> parsedSourceFiles,
            final ModuleTable moduleTable,
            final Map<ModuleId, Set<Span>> siblingDeclarationsByModule) {
        final Map<ModuleId, ArrayList<PbsParsedSourceFile>> sourcesByModule = new HashMap<>();
        for (final var parsedSource : parsedSourceFiles) {
            sourcesByModule
                    .computeIfAbsent(parsedSource.moduleId(), ignored -> new ArrayList<>())
                    .add(parsedSource);
        }

        final Map<ModuleId, IRReservedMetadata> reservedMetadataByModule = new HashMap<>();
        for (final var entry : sourcesByModule.entrySet()) {
            var merged = IRReservedMetadata.empty();
            for (final var source : entry.getValue()) {
                final var extracted =
                        reservedMetadataExtractor.extract(source.ast(), source.sourceKind());
                merged = mergeReservedMetadata(merged, extracted);
            }
            reservedMetadataByModule.put(entry.getKey(), merged);
        }

        final Map<ModuleId, Map<String, ArrayList<PbsAst.TopDecl>>> topDeclsByNameByModule =
                new HashMap<>();
        for (final var entry : sourcesByModule.entrySet()) {
            topDeclsByNameByModule.put(entry.getKey(), indexTopDeclsByName(entry.getValue()));
        }
        var moduleBySource = new HashMap<FileId, ModuleId>();
        parsedSourceFiles.forEach(s -> moduleBySource.put(s.fileId(), s.moduleId()));
        boolean exportedContractsChanged;
        do {
            exportedContractsChanged = false;
            for (var source : parsedSourceFiles)
                for (var imported : source.ast().imports()) {
                    var target =
                            moduleTable.register(
                                    new ModuleReference(
                                            imported.moduleRef().project(),
                                            imported.moduleRef().pathSegments()));
                    var importedIndex = topDeclsByNameByModule.getOrDefault(target, Map.of());
                    var localIndex = topDeclsByNameByModule.get(source.moduleId());
                    for (var item : imported.items())
                        for (var declaration :
                                new ArrayList<>(
                                        importedIndex.getOrDefault(item.name(), new ArrayList<>())))
                            if (declaration instanceof PbsAst.ContractDecl
                                    || declaration instanceof PbsAst.RomDecl
                                    || declaration instanceof PbsAst.StructDecl
                                    || declaration instanceof PbsAst.BuiltinTypeDecl
                                    || declaration instanceof PbsAst.FunctionDecl) {
                                var candidates =
                                        localIndex.computeIfAbsent(
                                                importItemLocalName(item),
                                                ignored -> new ArrayList<>());
                                if (candidates.stream()
                                        .noneMatch(d -> d.span().equals(declaration.span()))) {
                                    candidates.add(declaration);
                                    exportedContractsChanged = true;
                                }
                            }
                }
        } while (exportedContractsChanged);
        final var globalInfosByRef =
                indexGlobalInfos(sourcesByModule, topDeclsByNameByModule, moduleTable);

        final Map<FileId, PbsImportedSemanticContext> contexts = new HashMap<>();
        for (final var parsedSource : parsedSourceFiles) {
            final var supplementalTopDecls = new ArrayList<PbsAst.TopDecl>();
            final var importedCallables =
                    new ArrayList<PbsFrontendCompiler.ImportedCallableSurface>();
            final var importedGlobals = new ArrayList<PbsFrontendCompiler.ImportedGlobalSurface>();
            final var importedCallableKeys = new HashSet<String>();
            final var importedGlobalKeys = new HashSet<String>();
            final var supplementalKeys = new HashSet<String>();
            var importedReservedMetadata = IRReservedMetadata.empty();
            final var directlyVisibleGlobalRefs =
                    new LinkedHashMap<String, PbsGlobalDependencySupport.GlobalRef>();

            for (var sibling :
                    sourcesByModule.getOrDefault(parsedSource.moduleId(), new ArrayList<>())) {
                if (sibling.fileId().equals(parsedSource.fileId())) continue;
                for (var declaration : sibling.ast().topDecls()) {
                    boolean admitted =
                            siblingDeclarationsByModule
                                    .getOrDefault(parsedSource.moduleId(), Set.of())
                                    .contains(declaration.span());
                    if (admitted) {
                        if (isTypeDecl(declaration)
                                || declaration instanceof PbsAst.FunctionDecl f
                                        && !f.typeParameters().isEmpty())
                            appendSupplementalTopDecl(
                                    new PbsAst.TypeBindingDecl(
                                            topDeclName(declaration),
                                            declaration,
                                            parsedSource.ast().span(),
                                            true),
                                    supplementalTopDecls,
                                    supplementalKeys);
                        else
                            appendSupplementalTopDecl(
                                    declaration, supplementalTopDecls, supplementalKeys);
                        appendTypeDependencyDecls(
                                declaration,
                                topDeclsByNameByModule.get(parsedSource.moduleId()),
                                supplementalTopDecls,
                                supplementalKeys);
                        if (declaration instanceof PbsAst.FunctionDecl function
                                && function.typeParameters().isEmpty())
                            appendImportedCallable(
                                    importedCallables,
                                    importedCallableKeys,
                                    new PbsFrontendCompiler.ImportedCallableSurface(
                                            parsedSource.moduleId(),
                                            function.name(),
                                            function.parameters().size(),
                                            returnSlotsFor(function),
                                            function.returnKind(),
                                            function.returnType(),
                                            frontendCompiler.callableShapeSurfaceOf(function),
                                            function.name()));
                        if (declaration instanceof PbsAst.GlobalDecl global)
                            directlyVisibleGlobalRefs.putIfAbsent(
                                    global.name(),
                                    new PbsGlobalDependencySupport.GlobalRef(
                                            parsedSource.moduleId(), global.name()));
                        if (declaration instanceof PbsAst.ServiceDecl service) {
                            var accessor =
                                    PbsExecutableCallableRegistryFactory.singletonAccessor(service);
                            appendImportedCallable(
                                    importedCallables,
                                    importedCallableKeys,
                                    new PbsFrontendCompiler.ImportedCallableSurface(
                                            parsedSource.moduleId(),
                                            service.name() + ".$instance",
                                            0,
                                            1,
                                            accessor.returnKind(),
                                            accessor.returnType(),
                                            frontendCompiler.callableShapeSurfaceOf(accessor),
                                            service.name() + ".$instance",
                                            service.span()));
                            for (var method : service.methods())
                                appendImportedCallable(
                                        importedCallables,
                                        importedCallableKeys,
                                        new PbsFrontendCompiler.ImportedCallableSurface(
                                                parsedSource.moduleId(),
                                                service.name() + "." + method.name(),
                                                method.parameters().size(),
                                                returnSlotsFor(method),
                                                method.returnKind(),
                                                method.returnType(),
                                                frontendCompiler.callableShapeSurfaceOf(method),
                                                service.name() + "." + method.name(),
                                                service.span()));
                        }
                    }
                    if (declaration instanceof PbsAst.ImplementsDecl implementation) {
                        boolean ownerVisible =
                                parsedSource.ast().topDecls().stream()
                                                .anyMatch(d ->
                                                        implementation
                                                                .ownerName()
                                                                .equals(topDeclName(d)))
                                        || sourcesByModule.get(parsedSource.moduleId()).stream()
                                                .flatMap(source -> source.ast().topDecls().stream())
                                                .anyMatch(d ->
                                                        implementation
                                                                        .ownerName()
                                                                        .equals(topDeclName(d))
                                                                && siblingDeclarationsByModule
                                                                        .getOrDefault(
                                                                                parsedSource
                                                                                        .moduleId(),
                                                                                Set.of())
                                                                        .contains(d.span()));
                        if (ownerVisible) {
                            appendSupplementalTopDecl(
                                    implementation, supplementalTopDecls, supplementalKeys);
                            appendTypeDependencyDecls(
                                    implementation,
                                    topDeclsByNameByModule.get(parsedSource.moduleId()),
                                    supplementalTopDecls,
                                    supplementalKeys);
                        }
                    }
                }
            }

            for (final var importDecl : parsedSource.ast().imports()) {
                final var moduleRef = importDecl.moduleRef();
                final var importedModuleId =
                        moduleTable.register(
                                new ModuleReference(moduleRef.project(), moduleRef.pathSegments()));
                final var importedSources = sourcesByModule.get(importedModuleId);
                if (importedSources == null || importedSources.isEmpty()) {
                    continue;
                }
                final var importedTopDeclsByName = topDeclsByNameByModule.get(importedModuleId);
                if (importedTopDeclsByName == null) {
                    continue;
                }
                importedReservedMetadata =
                        mergeReservedMetadata(
                                importedReservedMetadata,
                                reservedMetadataByModule.getOrDefault(
                                        importedModuleId, IRReservedMetadata.empty()));

                for (final var importItem : importDecl.items()) {
                    final var importName = importItem.name();
                    final var localName = importItemLocalName(importItem);
                    final var directDecls =
                            importedTopDeclsByName.getOrDefault(importName, new ArrayList<>());
                    for (final var topDecl : directDecls) {
                        appendSupplementalTopDecl(topDecl, supplementalTopDecls, supplementalKeys);
                        if (!localName.equals(importName)
                                && topDecl instanceof PbsAst.FunctionDecl f
                                && f.typeParameters().isEmpty())
                            appendSupplementalTopDecl(
                                    new PbsAst.FunctionDecl(
                                            localName,
                                            f.typeParameters(),
                                            f.parameters(),
                                            f.returnKind(),
                                            f.returnType(),
                                            f.resultErrorType(),
                                            f.attributes(),
                                            f.lifecycleMarker(),
                                            f.body(),
                                            f.applicationOrigin(),
                                            f.span()),
                                    supplementalTopDecls,
                                    supplementalKeys);
                        if (isTypeDecl(topDecl)
                                || topDecl instanceof PbsAst.FunctionDecl f
                                        && !f.typeParameters().isEmpty())
                            appendSupplementalTopDecl(
                                    new PbsAst.TypeBindingDecl(
                                            localName, topDecl, importItem.span()),
                                    supplementalTopDecls,
                                    supplementalKeys);
                        var definingModule =
                                moduleBySource.getOrDefault(
                                        topDecl.span().getFileId(), importedModuleId);
                        appendTypeDependencyDecls(
                                topDecl,
                                topDeclsByNameByModule.getOrDefault(
                                        definingModule, importedTopDeclsByName),
                                supplementalTopDecls,
                                supplementalKeys);
                        if (topDecl instanceof PbsAst.StructDecl
                                || topDecl instanceof PbsAst.ServiceDecl) {
                            for (var ownerSource : importedSources)
                                for (var declaration : ownerSource.ast().topDecls())
                                    if (declaration instanceof PbsAst.ImplementsDecl implementation
                                            && implementation
                                                    .ownerType()
                                                    .name()
                                                    .equals(importName)) {
                                        appendSupplementalTopDecl(
                                                implementation,
                                                supplementalTopDecls,
                                                supplementalKeys);
                                        appendTypeDependencyDecls(
                                                implementation,
                                                importedTopDeclsByName,
                                                supplementalTopDecls,
                                                supplementalKeys);
                                    }
                        }
                        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                            var accessor =
                                    PbsExecutableCallableRegistryFactory.singletonAccessor(
                                            serviceDecl);
                            appendImportedCallable(
                                    importedCallables,
                                    importedCallableKeys,
                                    new PbsFrontendCompiler.ImportedCallableSurface(
                                            importedModuleId,
                                            localName + ".$instance",
                                            0,
                                            1,
                                            accessor.returnKind(),
                                            accessor.returnType(),
                                            frontendCompiler.callableShapeSurfaceOf(accessor),
                                            serviceDecl.name() + ".$instance",
                                            serviceDecl.span()));
                            for (final var method : serviceDecl.methods()) {
                                appendImportedCallable(
                                        importedCallables,
                                        importedCallableKeys,
                                        new PbsFrontendCompiler.ImportedCallableSurface(
                                                importedModuleId,
                                                localName + "." + method.name(),
                                                method.parameters().size(),
                                                returnSlotsFor(method),
                                                method.returnKind(),
                                                method.returnType(),
                                                frontendCompiler.callableShapeSurfaceOf(method),
                                                serviceDecl.name() + "." + method.name(),
                                                serviceDecl.span()));
                            }
                            continue;
                        }
                        if (topDecl instanceof PbsAst.StructDecl structDecl) {
                            var methods =
                                    new ArrayList<PbsAst.FunctionDecl>(
                                            structDecl.methods().asList());
                            for (var ctor : structDecl.ctors())
                                methods.add(
                                        new PbsAst.FunctionDecl(
                                                "$ctor." + ctor.name(),
                                                ctor.parameters(),
                                                PbsAst.ReturnKind.EXPLICIT_UNIT,
                                                PbsAst.TypeRef.unit(ctor.span()),
                                                null,
                                                ReadOnlyList.empty(),
                                                PbsAst.LifecycleMarker.NONE,
                                                ctor.body(),
                                                ctor.span()));
                            for (var method : methods) {
                                var executable =
                                        PbsExecutableCallableRegistryFactory.withReceiver(
                                                method, structDecl.name(), "this");
                                appendImportedCallable(
                                        importedCallables,
                                        importedCallableKeys,
                                        new PbsFrontendCompiler.ImportedCallableSurface(
                                                importedModuleId,
                                                localName + "." + method.name(),
                                                executable.parameters().size(),
                                                returnSlotsFor(executable),
                                                executable.returnKind(),
                                                executable.returnType(),
                                                frontendCompiler.callableShapeSurfaceOf(executable),
                                                structDecl.name() + "." + method.name(),
                                                structDecl.span()));
                            }
                            continue;
                        }
                        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                            appendImportedCallable(
                                    importedCallables,
                                    importedCallableKeys,
                                    new PbsFrontendCompiler.ImportedCallableSurface(
                                            importedModuleId,
                                            localName,
                                            functionDecl.parameters().size(),
                                            returnSlotsFor(functionDecl),
                                            functionDecl.returnKind(),
                                            functionDecl.returnType(),
                                            frontendCompiler.callableShapeSurfaceOf(functionDecl),
                                            functionDecl.name()));
                            continue;
                        }
                        if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
                            directlyVisibleGlobalRefs.putIfAbsent(
                                    localName,
                                    new PbsGlobalDependencySupport.GlobalRef(
                                            importedModuleId, globalDecl.name()));
                        }
                    }
                }
            }

            final var reachableImportedGlobals =
                    collectReachableImportedGlobals(directlyVisibleGlobalRefs, globalInfosByRef);
            for (final var entry : directlyVisibleGlobalRefs.entrySet()) {
                final var info = globalInfosByRef.get(entry.getValue());
                if (info == null) {
                    continue;
                }
                appendImportedGlobal(
                        importedGlobals,
                        importedGlobalKeys,
                        toImportedGlobalSurface(info, entry.getKey(), true));
            }
            for (final var reachableRef : reachableImportedGlobals) {
                final var info = globalInfosByRef.get(reachableRef);
                if (info == null) {
                    continue;
                }
                appendImportedGlobal(
                        importedGlobals,
                        importedGlobalKeys,
                        toImportedGlobalSurface(info, info.globalDecl().name(), false));
            }

            contexts.put(
                    parsedSource.fileId(),
                    new PbsImportedSemanticContext(
                            ReadOnlyList.wrap(supplementalTopDecls),
                            ReadOnlyList.wrap(importedCallables),
                            ReadOnlyList.wrap(importedGlobals),
                            importedReservedMetadata));
        }

        // Preserve lexical bindings of provider signatures, including transitive imported aliases.
        boolean changed;
        do {
            changed = false;
            for (var source : parsedSourceFiles) {
                var context = contexts.get(source.fileId());
                var declarations = new ArrayList<>(context.supplementalTopDecls().asList());
                var keys = new HashSet<String>();
                declarations.forEach(d -> keys.add(topDeclKey(d)));
                // Materialized mixin implementations may be visible to sibling files.
                // Their synthetic type names belong to the declaring file, so carry
                // those generated bindings with them without exposing ordinary imports.
                for (var sibling :
                        sourcesByModule.getOrDefault(source.moduleId(), new ArrayList<>())) {
                    for (var declaration : contexts.get(sibling.fileId()).supplementalTopDecls()) {
                        if (declaration instanceof PbsAst.TypeBindingDecl binding
                                && binding.name().startsWith("$mixinRef$")
                                && keys.add(topDeclKey(declaration))) {
                            declarations.add(declaration);
                            changed = true;
                        }
                    }
                }
                for (var imported : source.ast().imports()) {
                    var target =
                            moduleTable.register(
                                    new ModuleReference(
                                            imported.moduleRef().project(),
                                            imported.moduleRef().pathSegments()));
                    for (var provider : sourcesByModule.getOrDefault(target, new ArrayList<>()))
                        for (var declaration :
                                contexts.get(provider.fileId()).supplementalTopDecls())
                            if (declaration instanceof PbsAst.TypeBindingDecl
                                    && keys.add(topDeclKey(declaration))) {
                                declarations.add(declaration);
                                changed = true;
                            }
                }
                if (declarations.size() != context.supplementalTopDecls().size())
                    contexts.put(
                            source.fileId(),
                            new PbsImportedSemanticContext(
                                    ReadOnlyList.wrap(declarations),
                                    context.importedCallables(),
                                    context.importedGlobals(),
                                    context.importedReservedMetadata()));
            }
        } while (changed);
        // Factories expose usable concrete values even when callers do not import the
        // return type explicitly. Preserve the declaring module for all such methods.
        for (var source : parsedSourceFiles) {
            var context = contexts.get(source.fileId());
            var declarations = new ArrayList<>(context.supplementalTopDecls().asList());
            var declarationKeys = new HashSet<String>();
            declarations.forEach(d -> declarationKeys.add(topDeclKey(d)));
            var callables = new ArrayList<>(context.importedCallables().asList());
            var callableKeys = new HashSet<String>();
            callables.forEach(c ->
                    callableKeys.add(
                            c.moduleId().getIndex()
                                    + "#"
                                    + c.callableName()
                                    + "#"
                                    + c.arity()
                                    + "#"
                                    + c.shapeSurface()));
            for (int index = 0; index < declarations.size(); index++) {
                var bound = declarations.get(index);
                var declaration =
                        bound instanceof PbsAst.TypeBindingDecl binding
                                ? binding.declaration()
                                : bound;
                if (!(declaration instanceof PbsAst.StructDecl struct)
                        || struct.span().getFileId().equals(source.fileId())) continue;
                var definingModule = moduleBySource.get(struct.span().getFileId());
                if (definingModule == null) continue;
                // An imported struct can itself be reached through another module's field or
                // factory. Its layout still uses types visible in its own defining module.
                appendTypeDependencyDecls(
                        struct,
                        topDeclsByNameByModule.get(definingModule),
                        declarations,
                        declarationKeys);
                String local =
                        bound instanceof PbsAst.TypeBindingDecl binding
                                ? binding.name()
                                : struct.name();
                var methods = new ArrayList<>(struct.methods().asList());
                for (var ctor : struct.ctors())
                    methods.add(
                            new PbsAst.FunctionDecl(
                                    "$ctor." + ctor.name(),
                                    ctor.parameters(),
                                    PbsAst.ReturnKind.EXPLICIT_UNIT,
                                    PbsAst.TypeRef.unit(ctor.span()),
                                    null,
                                    ReadOnlyList.empty(),
                                    PbsAst.LifecycleMarker.NONE,
                                    ctor.body(),
                                    ctor.span()));
                for (var method : methods) {
                    var executable =
                            PbsExecutableCallableRegistryFactory.withReceiver(
                                    method, struct.name(), "this");
                    appendImportedCallable(
                            callables,
                            callableKeys,
                            new PbsFrontendCompiler.ImportedCallableSurface(
                                    definingModule,
                                    local + "." + method.name(),
                                    executable.parameters().size(),
                                    returnSlotsFor(executable),
                                    executable.returnKind(),
                                    executable.returnType(),
                                    frontendCompiler.callableShapeSurfaceOf(executable),
                                    struct.name() + "." + method.name(),
                                    struct.span()));
                }
                for (var provider : sourcesByModule.getOrDefault(definingModule, new ArrayList<>()))
                    for (var member : provider.ast().topDecls())
                        if (member instanceof PbsAst.ImplementsDecl implementation
                                && implementation.ownerName().equals(struct.name())) {
                            appendSupplementalTopDecl(
                                    implementation, declarations, declarationKeys);
                            appendTypeDependencyDecls(
                                    implementation,
                                    topDeclsByNameByModule.getOrDefault(definingModule, Map.of()),
                                    declarations,
                                    declarationKeys);
                        }
            }
            contexts.put(
                    source.fileId(),
                    new PbsImportedSemanticContext(
                            ReadOnlyList.wrap(declarations),
                            ReadOnlyList.wrap(callables),
                            context.importedGlobals(),
                            context.importedReservedMetadata()));
        }
        return contexts;
    }

    private Map<String, ArrayList<PbsAst.TopDecl>> indexTopDeclsByName(
            final List<PbsParsedSourceFile> moduleSources) {
        final Map<String, ArrayList<PbsAst.TopDecl>> index = new HashMap<>();
        for (final var source : moduleSources) {
            for (final var topDecl : source.ast().topDecls()) {
                if (topDecl instanceof PbsAst.TypeBindingDecl binding) {
                    index.computeIfAbsent(binding.name(), ignored -> new ArrayList<>())
                            .add(binding.declaration());
                    continue;
                }
                final var declName = topDeclName(topDecl);
                if (declName == null || declName.isBlank()) {
                    continue;
                }
                index.computeIfAbsent(declName, ignored -> new ArrayList<>()).add(topDecl);
            }
        }
        return index;
    }

    private void appendTypeDependencyDecls(
            final PbsAst.TopDecl rootDecl,
            final Map<String, ArrayList<PbsAst.TopDecl>> topDeclsByName,
            final ArrayList<PbsAst.TopDecl> supplementalTopDecls,
            final Set<String> supplementalKeys) {
        final var pendingTypeNames = new ArrayDeque<String>();
        final var visitedTypeNames = new HashSet<String>();
        collectReferencedTypeNames(rootDecl, pendingTypeNames);
        while (!pendingTypeNames.isEmpty()) {
            final var typeName = pendingTypeNames.removeFirst();
            if (!visitedTypeNames.add(typeName)) {
                continue;
            }
            final var candidates = topDeclsByName.get(typeName);
            if (candidates == null) {
                continue;
            }
            for (final var candidate : candidates) {
                if (!isTypeDecl(candidate)) {
                    continue;
                }
                appendSupplementalTopDecl(candidate, supplementalTopDecls, supplementalKeys);
                collectReferencedTypeNames(candidate, pendingTypeNames);
            }
        }
    }

    private void collectReferencedTypeNames(
            final PbsAst.TopDecl topDecl, final ArrayDeque<String> sink) {
        if (topDecl instanceof PbsAst.RomDecl rom) {
            rom.fields().forEach(field -> collectReferencedTypeNames(field.typeRef(), sink));
            return;
        }
        if (topDecl instanceof PbsAst.ImplementsDecl implementation) {
            collectReferencedTypeNames(implementation.contractType(), sink);
            sink.add(implementation.ownerName());
            implementation.methods().forEach(m -> collectReferencedTypeNames(m, sink));
            return;
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            for (final var field : structDecl.fields()) {
                collectReferencedTypeNames(field.typeRef(), sink);
            }
            for (final var method : structDecl.methods()) {
                collectReferencedTypeNames(method, sink);
            }
            for (final var ctor : structDecl.ctors()) {
                for (final var parameter : ctor.parameters()) {
                    collectReferencedTypeNames(parameter.typeRef(), sink);
                }
            }
            return;
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            for (final var field : builtinTypeDecl.fields()) {
                collectReferencedTypeNames(field.typeRef(), sink);
            }
            for (final var signature : builtinTypeDecl.signatures()) {
                collectReferencedTypeNames(signature, sink);
            }
            return;
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            for (final var method : serviceDecl.methods()) {
                collectReferencedTypeNames(method, sink);
            }
            return;
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            for (final var signature : hostDecl.signatures()) {
                collectReferencedTypeNames(signature, sink);
            }
            return;
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            for (final var signature : contractDecl.signatures()) {
                collectReferencedTypeNames(signature, sink);
            }
            return;
        }

        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            collectReferencedTypeNames(functionDecl, sink);
            return;
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl && constDecl.explicitType() != null) {
            collectReferencedTypeNames(constDecl.explicitType(), sink);
            return;
        }
        if (topDecl instanceof PbsAst.GlobalDecl globalDecl && globalDecl.explicitType() != null) {
            collectReferencedTypeNames(globalDecl.explicitType(), sink);
        }
    }

    private void collectReferencedTypeNames(
            final PbsAst.FunctionDecl functionDecl, final ArrayDeque<String> sink) {
        collectReferencedTypeNames(
                functionDecl.parameters(),
                functionDecl.returnType(),
                functionDecl.resultErrorType(),
                sink);
    }

    private void collectReferencedTypeNames(
            final PbsAst.FunctionSignature functionSignature, final ArrayDeque<String> sink) {
        collectReferencedTypeNames(
                functionSignature.parameters(),
                functionSignature.returnType(),
                functionSignature.resultErrorType(),
                sink);
    }

    private void collectReferencedTypeNames(
            final ReadOnlyList<PbsAst.Parameter> parameters,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType,
            final ArrayDeque<String> sink) {
        for (final var parameter : parameters) {
            collectReferencedTypeNames(parameter.typeRef(), sink);
        }
        collectReferencedTypeNames(returnType, sink);
        collectReferencedTypeNames(resultErrorType, sink);
    }

    private void collectReferencedTypeNames(
            final PbsAst.TypeRef typeRef, final ArrayDeque<String> sink) {
        if (typeRef == null) {
            return;
        }
        for (var argument : typeRef.arguments()) collectReferencedTypeNames(argument, sink);
        switch (typeRef.kind()) {
            case SIMPLE -> {
                final var simpleName = typeRef.name();
                if (!isPrimitiveTypeName(simpleName)) {
                    sink.addLast(simpleName);
                }
            }
            case FN -> {
                collectReferencedTypeNames(typeRef.inner(), sink);
                for (var parameter : typeRef.fields())
                    collectReferencedTypeNames(parameter.typeRef(), sink);
            }
            case ARRAY, ROM_ARRAY, ROM_MAP, OPTIONAL, GROUP ->
                    collectReferencedTypeNames(typeRef.inner(), sink);
            case NAMED_TUPLE -> {
                for (final var field : typeRef.fields()) {
                    collectReferencedTypeNames(field.typeRef(), sink);
                }
            }
            case UNIT, SELF, ERROR -> {}
        }
    }

    private boolean isPrimitiveTypeName(final String typeName) {
        return "long".equals(typeName)
                || "int".equals(typeName)
                || "float".equals(typeName)
                || "bool".equals(typeName)
                || "str".equals(typeName)
                || "unit".equals(typeName);
    }

    private boolean isTypeDecl(final PbsAst.TopDecl topDecl) {
        return topDecl instanceof PbsAst.RomDecl
                || topDecl instanceof PbsAst.StructDecl
                || topDecl instanceof PbsAst.BuiltinTypeDecl
                || topDecl instanceof PbsAst.ServiceDecl
                || topDecl instanceof PbsAst.HostDecl
                || topDecl instanceof PbsAst.ContractDecl
                || topDecl instanceof PbsAst.EnumDecl
                || topDecl instanceof PbsAst.ErrorDecl;
    }

    private void appendSupplementalTopDecl(
            final PbsAst.TopDecl topDecl,
            final ArrayList<PbsAst.TopDecl> supplementalTopDecls,
            final Set<String> supplementalKeys) {
        final var key = topDeclKey(topDecl);
        if (key == null || key.isBlank()) {
            return;
        }
        if (supplementalKeys.add(key)) {
            supplementalTopDecls.add(topDecl);
        }
    }

    private void appendImportedCallable(
            final ArrayList<PbsFrontendCompiler.ImportedCallableSurface> importedCallables,
            final Set<String> importedCallableKeys,
            final PbsFrontendCompiler.ImportedCallableSurface importedCallableSurface) {
        final var callableKey =
                importedCallableSurface.moduleId().getIndex()
                        + "#"
                        + importedCallableSurface.callableName()
                        + "#"
                        + importedCallableSurface.arity()
                        + "#"
                        + importedCallableSurface.shapeSurface();
        if (importedCallableKeys.add(callableKey)) {
            importedCallables.add(importedCallableSurface);
        }
    }

    private void appendImportedGlobal(
            final ArrayList<PbsFrontendCompiler.ImportedGlobalSurface> importedGlobals,
            final Set<String> importedGlobalKeys,
            final PbsFrontendCompiler.ImportedGlobalSurface importedGlobalSurface) {
        final var globalKey =
                importedGlobalSurface.ownerModuleId().getIndex()
                        + "#"
                        + importedGlobalSurface.globalName()
                        + "#"
                        + importedGlobalSurface.localName()
                        + "#"
                        + importedGlobalSurface.directlyVisible();
        if (importedGlobalKeys.add(globalKey)) {
            importedGlobals.add(importedGlobalSurface);
        }
    }

    private String topDeclKey(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.TypeBindingDecl binding)
            return "binding:"
                    + binding.span().getFileId().getId()
                    + ":"
                    + binding.name()
                    + ":"
                    + sourceKey(binding.declaration().span());
        if (topDecl instanceof PbsAst.ImplementsDecl implementation)
            return "implementation:"
                    + sourceKey(implementation.span())
                    + ":"
                    + sourceKey(implementation.ownerType().span());
        final var declName = topDeclName(topDecl);
        if (declName == null || declName.isBlank()) {
            return null;
        }
        return topDecl.getClass().getSimpleName()
                + ":"
                + declName
                + ":"
                + sourceKey(topDecl.span());
    }

    private static String sourceKey(Span span) {
        return span.getFileId().getId() + ":" + span.getStart() + ":" + span.getEnd();
    }

    private String topDeclName(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.RomDecl rom) return rom.name();
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            return structDecl.name();
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return builtinTypeDecl.name();
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl) {
            return constDecl.name();
        }
        if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
            return globalDecl.name();
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            return serviceDecl.name();
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            return hostDecl.name();
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            return contractDecl.name();
        }
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            return functionDecl.name();
        }

        if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
            return enumDecl.name();
        }
        if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
            return errorDecl.name();
        }
        return null;
    }

    private IRReservedMetadata mergeReservedMetadata(
            final IRReservedMetadata left, final IRReservedMetadata right) {
        final var hostBindings = new ArrayList<IRReservedMetadata.HostMethodBinding>();
        hostBindings.addAll(left.hostMethodBindings().asList());
        hostBindings.addAll(right.hostMethodBindings().asList());

        final var builtinTypeSurfaces = new ArrayList<IRReservedMetadata.BuiltinTypeSurface>();
        builtinTypeSurfaces.addAll(left.builtinTypeSurfaces().asList());
        builtinTypeSurfaces.addAll(right.builtinTypeSurfaces().asList());

        final var builtinConstSurfaces = new ArrayList<IRReservedMetadata.BuiltinConstSurface>();
        builtinConstSurfaces.addAll(left.builtinConstSurfaces().asList());
        builtinConstSurfaces.addAll(right.builtinConstSurfaces().asList());

        final var requiredCapabilities = new HashSet<String>();
        requiredCapabilities.addAll(left.requiredCapabilities().asList());
        requiredCapabilities.addAll(right.requiredCapabilities().asList());

        return new IRReservedMetadata(
                ReadOnlyList.wrap(hostBindings),
                ReadOnlyList.wrap(builtinTypeSurfaces),
                ReadOnlyList.wrap(builtinConstSurfaces),
                ReadOnlyList.wrap(requiredCapabilities.stream().toList()));
    }

    private int returnSlotsFor(final PbsAst.FunctionDecl functionDecl) {
        return PbsCallableSlotCounter.returnSlots(
                functionDecl.returnKind(), functionDecl.returnType());
    }

    private String importItemLocalName(final PbsAst.ImportItem importItem) {
        if (importItem.alias() == null || importItem.alias().isBlank()) {
            return importItem.name();
        }
        return importItem.alias();
    }

    private Map<PbsGlobalDependencySupport.GlobalRef, GlobalInfo> indexGlobalInfos(
            final Map<ModuleId, ArrayList<PbsParsedSourceFile>> sourcesByModule,
            final Map<ModuleId, Map<String, ArrayList<PbsAst.TopDecl>>> topDeclsByNameByModule,
            final ModuleTable moduleTable) {
        final Map<PbsGlobalDependencySupport.GlobalRef, GlobalInfo> globalsByRef =
                new LinkedHashMap<>();
        for (final var entry : sourcesByModule.entrySet()) {
            final var moduleId = entry.getKey();
            for (final var source : entry.getValue()) {
                final var importedGlobalsByLocalName =
                        directImportedGlobalsFor(source.ast(), topDeclsByNameByModule, moduleTable);
                for (final var topDecl : source.ast().topDecls()) {
                    if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
                        globalsByRef.putIfAbsent(
                                new PbsGlobalDependencySupport.GlobalRef(
                                        moduleId, globalDecl.name()),
                                new GlobalInfo(moduleId, globalDecl, importedGlobalsByLocalName));
                    }
                }
            }
        }
        return globalsByRef;
    }

    private Map<String, PbsGlobalDependencySupport.GlobalRef> directImportedGlobalsFor(
            final PbsAst.File ast,
            final Map<ModuleId, Map<String, ArrayList<PbsAst.TopDecl>>> topDeclsByNameByModule,
            final ModuleTable moduleTable) {
        final Map<String, PbsGlobalDependencySupport.GlobalRef> importedGlobalsByLocalName =
                new LinkedHashMap<>();
        for (final var importDecl : ast.imports()) {
            final var importedModuleId =
                    moduleTable.register(
                            new ModuleReference(
                                    importDecl.moduleRef().project(),
                                    importDecl.moduleRef().pathSegments()));
            final var importedTopDeclsByName = topDeclsByNameByModule.get(importedModuleId);
            if (importedTopDeclsByName == null) {
                continue;
            }
            for (final var importItem : importDecl.items()) {
                final var candidates =
                        importedTopDeclsByName.getOrDefault(importItem.name(), new ArrayList<>());
                for (final var topDecl : candidates) {
                    if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
                        importedGlobalsByLocalName.putIfAbsent(
                                importItemLocalName(importItem),
                                new PbsGlobalDependencySupport.GlobalRef(
                                        importedModuleId, globalDecl.name()));
                        break;
                    }
                }
            }
        }
        return importedGlobalsByLocalName;
    }

    private LinkedHashSet<PbsGlobalDependencySupport.GlobalRef> collectReachableImportedGlobals(
            final Map<String, PbsGlobalDependencySupport.GlobalRef> directlyVisibleGlobalRefs,
            final Map<PbsGlobalDependencySupport.GlobalRef, GlobalInfo> globalInfosByRef) {
        final var visited = new LinkedHashSet<PbsGlobalDependencySupport.GlobalRef>();
        final var pending =
                new ArrayDeque<PbsGlobalDependencySupport.GlobalRef>(
                        directlyVisibleGlobalRefs.values());
        while (!pending.isEmpty()) {
            final var current = pending.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            final var info = globalInfosByRef.get(current);
            if (info == null) {
                continue;
            }
            final var globalsInSameModule = new LinkedHashSet<String>();
            for (final var entry : globalInfosByRef.entrySet()) {
                if (entry.getKey().moduleId().equals(info.moduleId())) {
                    globalsInSameModule.add(entry.getKey().globalName());
                }
            }
            pending.addAll(
                    PbsGlobalDependencySupport.collectDependencies(
                            info.globalDecl().initializer(),
                            info.moduleId(),
                            globalsInSameModule,
                            info.importedGlobalsByLocalName()));
        }
        return visited;
    }

    private PbsFrontendCompiler.ImportedGlobalSurface toImportedGlobalSurface(
            final GlobalInfo info, final String localName, final boolean directlyVisible) {
        final var importedDependencies =
                new ArrayList<PbsFrontendCompiler.ImportedGlobalDependency>();
        for (final var entry : info.importedGlobalsByLocalName().entrySet()) {
            importedDependencies.add(
                    new PbsFrontendCompiler.ImportedGlobalDependency(
                            entry.getKey(),
                            entry.getValue().moduleId(),
                            entry.getValue().globalName()));
        }
        return new PbsFrontendCompiler.ImportedGlobalSurface(
                info.moduleId(),
                info.globalDecl().name(),
                localName,
                info.globalDecl().explicitType(),
                info.globalDecl().initializer(),
                ReadOnlyList.wrap(importedDependencies),
                info.globalDecl().span(),
                directlyVisible);
    }

    private record GlobalInfo(
            ModuleId moduleId,
            PbsAst.GlobalDecl globalDecl,
            Map<String, PbsGlobalDependencySupport.GlobalRef> importedGlobalsByLocalName) {}
}
