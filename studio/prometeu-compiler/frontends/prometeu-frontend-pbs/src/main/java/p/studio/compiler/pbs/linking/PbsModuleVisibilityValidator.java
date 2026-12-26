package p.studio.compiler.pbs.linking;

import static p.studio.compiler.pbs.PbsReservedMetadataExtractor.typeSurfaceKey;

import java.util.*;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.diagnostics.RelatedSpan;
import p.studio.compiler.source.diagnostics.Severity;
import p.studio.compiler.source.identifiers.CallableShapeId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.NameId;
import p.studio.compiler.source.identifiers.TypeSurfaceId;
import p.studio.compiler.source.tables.CallableShapeTable;
import p.studio.compiler.source.tables.NameTable;
import p.studio.compiler.source.tables.TypeSurfaceTable;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsModuleVisibilityValidator {

    /** Declaration/signature-level sibling admission, using the same keys as barrel validation. */
    public Set<Span> siblingDeclarations(ModuleUnit module, NameTable names) {
        return siblingDeclarations(module, names, () -> {});
    }

    public Set<Span> siblingDeclarations(
            ModuleUnit module, NameTable names, Runnable checkCancelled) {
        var interning = new SignatureInterning(new TypeSurfaceTable(), new CallableShapeTable());
        var declarations = collectDeclarations(module, names, interning, checkCancelled);
        var admitted = new HashSet<Span>();
        for (var barrel : module.barrelFiles())
            for (var item : barrel.ast().items()) {
                checkCancelled.run();
                admitted.addAll(matchingDeclarations(item, declarations, names, interning));
            }
        return Set.copyOf(admitted);
    }

    /** Admits a name for presentation when each of its matching signatures is unique. */
    public SiblingPresentation confirmedSiblingDeclarations(
            ModuleUnit module, NameTable names, Runnable checkCancelled) {
        var interning = new SignatureInterning(new TypeSurfaceTable(), new CallableShapeTable());
        var declarations = collectDeclarations(module, names, interning, checkCancelled);
        var candidates = new HashMap<String, Set<Span>>();
        var ambiguous = new HashSet<String>();
        for (var barrel : module.barrelFiles()) {
            for (var item : barrel.ast().items()) {
                checkCancelled.run();
                var matching = matchingDeclarations(item, declarations, names, interning);
                if (matching.size() > 1) {
                    ambiguous.add(item.name());
                } else if (matching.size() == 1) {
                    var spans = candidates.computeIfAbsent(item.name(), ignored -> new HashSet<>());
                    if (!spans.add(matching.getFirst())) ambiguous.add(item.name());
                }
            }
        }
        ambiguous.forEach(candidates::remove);
        var admitted = new HashSet<Span>();
        candidates.values().forEach(admitted::addAll);
        return new SiblingPresentation(Set.copyOf(admitted), Set.copyOf(ambiguous));
    }

    public record SiblingPresentation(Set<Span> admitted, Set<String> ambiguous) {}

    /** Barrel names and the unique authored declarations they export. */
    public Map<PbsAst.BarrelItem, Span> boundBarrelDeclarations(
            ReadOnlyList<ModuleUnit> modules, NameTable names) {
        return boundBarrelDeclarations(modules, names, () -> {});
    }

    public Map<PbsAst.BarrelItem, Span> boundBarrelDeclarations(
            ReadOnlyList<ModuleUnit> modules, NameTable names, Runnable checkCancelled) {
        final var units = new HashMap<ModuleRefKey, ModuleUnit>();
        for (final var module : modules) {
            checkCancelled.run();
            units.put(toModuleRef(module.coordinates()), module);
        }
        final var interning =
                new SignatureInterning(new TypeSurfaceTable(), new CallableShapeTable());
        final var bound = new HashMap<PbsAst.BarrelItem, Span>();
        for (final var module : modules) {
            checkCancelled.run();
            if (module.barrelFiles().isEmpty()) continue;
            final var declarations = collectDeclarations(module, names, interning, checkCancelled);
            checkCancelled.run();
            for (final var barrel : module.barrelFiles())
                for (final var item : barrel.ast().items()) {
                    checkCancelled.run();
                    final var matches =
                            exportedDeclarations(
                                    module,
                                    item,
                                    declarations,
                                    names,
                                    interning,
                                    units,
                                    checkCancelled);
                    checkCancelled.run();
                    if (matches.size() == 1) bound.put(item, matches.getFirst());
                }
        }
        return Map.copyOf(bound);
    }

    private List<Span> exportedDeclarations(
            ModuleUnit module,
            PbsAst.BarrelItem item,
            ModuleDeclarations declarations,
            NameTable names,
            SignatureInterning interning,
            Map<ModuleRefKey, ModuleUnit> units,
            Runnable checkCancelled) {
        final var local = matchingDeclarations(item, declarations, names, interning);
        if (item instanceof PbsAst.BarrelFunctionItem function) {
            if (!local.isEmpty() && function.typeParameters().isEmpty()) return local;
            final var key =
                    functionKey(
                            function.name(),
                            function.typeParameters().size(),
                            function.parameterTypes().asList(),
                            function.returnKind(),
                            function.returnType(),
                            function.resultErrorType(),
                            names,
                            interning);
            final var parameters =
                    function.typeParameters().stream().map(PbsAst.TypeParameter::name).toList();
            return resolveFunctionExport(
                            module, function.name(), units, new HashSet<>(), names, interning)
                    .stream()
                    .filter(candidate ->
                            candidate.typeParameters().stream()
                                    .map(PbsAst.TypeParameter::name)
                                    .toList()
                                    .equals(parameters))
                    .filter(candidate ->
                            key.equals(
                                    functionKey(
                                            function.name(),
                                            candidate.typeParameters().size(),
                                            candidate.parameters().stream()
                                                    .map(PbsAst.Parameter::typeRef)
                                                    .toList(),
                                            candidate.returnKind(),
                                            candidate.returnType(),
                                            candidate.resultErrorType(),
                                            names,
                                            interning)))
                    .map(PbsAst.FunctionDecl::span)
                    .distinct()
                    .toList();
        }
        return resolveNonFunctionExport(
                module, item, names, interning, units, new HashSet<>(), checkCancelled);
    }

    private List<Span> resolveNonFunctionExport(
            ModuleUnit module,
            PbsAst.BarrelItem item,
            NameTable names,
            SignatureInterning interning,
            Map<ModuleRefKey, ModuleUnit> units,
            Set<String> visited,
            Runnable checkCancelled) {
        checkCancelled.run();
        var key = module.coordinates() + ":" + nonFunctionKind(item) + ":" + item.name();
        if (!visited.add(key)) return List.of();
        var result =
                new HashSet<>(
                        matchingDeclarations(
                                item,
                                collectDeclarations(module, names, interning, checkCancelled),
                                names,
                                interning));
        for (var source : module.sourceFiles())
            for (var imported : source.ast().imports()) {
                if (imported.moduleRef() == null || imported.moduleRef().project() == null)
                    continue;
                for (var binding : imported.items()) {
                    checkCancelled.run();
                    var local = binding.alias() == null ? binding.name() : binding.alias();
                    if (!local.equals(item.name())) continue;
                    var target =
                            units.get(
                                    new ModuleRefKey(
                                            imported.moduleRef().project(),
                                            imported.moduleRef().pathSegments()));
                    if (target == null || target.barrelFiles().size() != 1) continue;
                    for (var exported : target.barrelFiles().getFirst().ast().items()) {
                        if (exported.visibility() == PbsAst.Visibility.PUB
                                && exported.name().equals(binding.name())
                                && !(exported instanceof PbsAst.BarrelFunctionItem)
                                && nonFunctionKind(exported) == nonFunctionKind(item))
                            result.addAll(
                                    resolveNonFunctionExport(
                                            target,
                                            exported,
                                            names,
                                            interning,
                                            units,
                                            new HashSet<>(visited),
                                            checkCancelled));
                    }
                }
            }
        return List.copyOf(result);
    }

    private List<Span> matchingDeclarations(
            PbsAst.BarrelItem item,
            ModuleDeclarations declarations,
            NameTable names,
            SignatureInterning interning) {
        if (item instanceof PbsAst.BarrelFunctionItem f) {
            var key =
                    functionKey(
                            f.name(),
                            f.typeParameters().size(),
                            f.parameterTypes().asList(),
                            f.returnKind(),
                            f.returnType(),
                            f.resultErrorType(),
                            names,
                            interning);
            return declarations.functionsBySignature.getOrDefault(key, List.of());
        }
        var key =
                new NonFunctionSymbolKey(
                        nonFunctionKind(item), names.register(nonFunctionName(item)));
        return declarations.nonFunctionsByKindAndName.getOrDefault(key, List.of());
    }

    public void validate(final ReadOnlyList<ModuleUnit> modules, final DiagnosticSink diagnostics) {
        validate(modules, new NameTable(), diagnostics);
    }

    public void validate(
            final ReadOnlyList<ModuleUnit> modules,
            final NameTable nameTable,
            final DiagnosticSink diagnostics) {
        validate(modules, nameTable, diagnostics, () -> {});
    }

    public void validate(
            ReadOnlyList<ModuleUnit> modules,
            NameTable nameTable,
            DiagnosticSink diagnostics,
            Runnable check) {
        final var signatureInterning =
                new SignatureInterning(new TypeSurfaceTable(), new CallableShapeTable());
        final var exportsByModule = new HashMap<ModuleRefKey, ModuleExports>();
        final var unitsByModule = new HashMap<ModuleRefKey, ModuleUnit>();
        for (var module : modules) unitsByModule.put(toModuleRef(module.coordinates()), module);

        for (final var module : modules) {
            check.run();
            final var exports =
                    validateModule(
                            module, nameTable, signatureInterning, diagnostics, unitsByModule);
            exportsByModule.put(toModuleRef(module.coordinates()), exports);
        }

        for (final var module : modules) {
            check.run();
            validateImplementationOwners(module, diagnostics);
            validateImports(module, exportsByModule, nameTable, diagnostics);
        }
    }

    private static String inputMigrationHint(String module, String name) {
        return "@sdk:input".equals(module)
                        && java.util.Set.of(
                                        "Input",
                                        "InputType",
                                        "InputPad",
                                        "InputTouch",
                                        "InputButton")
                                .contains(name)
                ? "; migrate to Pad.pressed/released/down/hold(Button.A) or Touch queries. Intermediate input objects are no longer values."
                : "";
    }

    private ModuleExports validateModule(
            final ModuleUnit module,
            final NameTable nameTable,
            final SignatureInterning signatureInterning,
            final DiagnosticSink diagnostics,
            final Map<ModuleRefKey, ModuleUnit> unitsByModule) {
        final var exports = new ModuleExports();

        if (module.sourceFiles().isEmpty()) {
            if (!module.barrelFiles().isEmpty()) {
                Diagnostics.error(
                        diagnostics,
                        PbsLinkErrors.E_LINK_BARREL_WITHOUT_SOURCE.name(),
                        "Module %s has mod.barrel but no .pbs source files"
                                .formatted(displayModule(module.coordinates())),
                        module.barrelFiles().getFirst().ast().span());
            }
            return exports;
        }

        if (module.barrelFiles().isEmpty()) {
            Diagnostics.error(
                    diagnostics,
                    PbsLinkErrors.E_LINK_MISSING_BARREL.name(),
                    "Module %s is missing mod.barrel"
                            .formatted(displayModule(module.coordinates())),
                    module.sourceFiles().getFirst().ast().span());
            return exports;
        }

        if (module.barrelFiles().size() > 1) {
            final var first = module.barrelFiles().getFirst();
            for (int i = 1; i < module.barrelFiles().size(); i++) {
                final var duplicate = module.barrelFiles().get(i);
                Diagnostics.report(
                        diagnostics,
                        Severity.Error,
                        PbsLinkErrors.E_LINK_DUPLICATE_BARREL_FILE.name(),
                        "Module %s has multiple mod.barrel files"
                                .formatted(displayModule(module.coordinates())),
                        duplicate.ast().span(),
                        List.of(new RelatedSpan("First mod.barrel is here", first.ast().span())));
            }
        }

        final var barrel = module.barrelFiles().getFirst();
        final var declarations = collectDeclarations(module, nameTable, signatureInterning);
        exports.declaredNameIds.addAll(declarations.declaredNameIds);
        final Map<NonFunctionSymbolKey, Span> seenNonFunctionEntries = new HashMap<>();
        final Map<FunctionSymbolKey, Span> seenFunctionEntries = new HashMap<>();

        for (final var item : barrel.ast().items()) {
            if (item
                    instanceof
                    PbsAst.BarrelFunctionItem(
                            PbsAst.Visibility visibility,
                            String name,
                            ReadOnlyList<PbsAst.TypeParameter> typeParameters,
                            ReadOnlyList<PbsAst.TypeRef> parameterTypes,
                            PbsAst.ReturnKind returnKind,
                            PbsAst.TypeRef returnType,
                            PbsAst.TypeRef resultErrorType,
                            Span span)) {
                final var functionKey =
                        functionKey(
                                name,
                                typeParameters.size(),
                                parameterTypes.asList(),
                                returnKind,
                                returnType,
                                resultErrorType,
                                nameTable,
                                signatureInterning);
                final var firstFunctionEntry = seenFunctionEntries.putIfAbsent(functionKey, span);
                if (firstFunctionEntry != null) {
                    Diagnostics.error(
                            diagnostics,
                            PbsLinkErrors.E_LINK_DUPLICATE_BARREL_ENTRY.name(),
                            "Duplicate barrel function entry '%s' in module %s"
                                    .formatted(name, displayModule(module.coordinates())),
                            span,
                            List.of(
                                    new RelatedSpan(
                                            "First barrel function entry is here",
                                            firstFunctionEntry)));
                    continue;
                }

                var matches =
                        exportedDeclarations(
                                module,
                                item,
                                declarations,
                                nameTable,
                                signatureInterning,
                                unitsByModule,
                                () -> {});
                if (matches.isEmpty()) {
                    Diagnostics.error(
                            diagnostics,
                            PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY.name(),
                            "Barrel function entry '%s' in module %s does not resolve to a declaration"
                                    .formatted(name, displayModule(module.coordinates())),
                            span);
                    continue;
                }
                if (matches.size() > 1) {
                    Diagnostics.error(
                            diagnostics,
                            PbsLinkErrors.E_LINK_AMBIGUOUS_BARREL_ENTRY.name(),
                            "Barrel function entry '%s' in module %s resolves ambiguously"
                                    .formatted(name, displayModule(module.coordinates())),
                            span,
                            List.of(
                                    new RelatedSpan(
                                            "One matching function declaration is here",
                                            matches.getFirst())));
                    continue;
                }

                if (visibility == PbsAst.Visibility.PUB) {
                    exports.publicNameIds.add(functionKey.nameId());
                }
                continue;
            }

            final var symbolKind = nonFunctionKind(item);
            if (symbolKind == null) {
                continue;
            }

            final var symbolKey =
                    new NonFunctionSymbolKey(symbolKind, nameTable.register(nonFunctionName(item)));
            final var firstNonFunctionEntry =
                    seenNonFunctionEntries.putIfAbsent(symbolKey, item.span());
            if (firstNonFunctionEntry != null) {
                Diagnostics.error(
                        diagnostics,
                        PbsLinkErrors.E_LINK_DUPLICATE_BARREL_ENTRY.name(),
                        "Duplicate barrel entry '%s' in module %s"
                                .formatted(
                                        nonFunctionName(item), displayModule(module.coordinates())),
                        item.span(),
                        List.of(
                                new RelatedSpan(
                                        "First barrel entry is here", firstNonFunctionEntry)));
                continue;
            }

            var matches =
                    exportedDeclarations(
                            module,
                            item,
                            declarations,
                            nameTable,
                            signatureInterning,
                            unitsByModule,
                            () -> {});
            var resolvedContract =
                    item instanceof PbsAst.BarrelContractItem contractItem
                            ? resolveContractExport(
                                    module, contractItem.name(), unitsByModule, new HashSet<>())
                            : null;
            var resolvedStruct =
                    item instanceof PbsAst.BarrelStructItem structItem
                            ? resolveStructExport(
                                    module, structItem.name(), unitsByModule, new HashSet<>())
                            : null;
            if (item instanceof PbsAst.BarrelStructItem struct
                    && resolvedStruct != null
                    && struct.mixin() != PbsMixins.isMixin(resolvedStruct)) {
                Diagnostics.error(
                        diagnostics,
                        "E_LINK_MIXIN_KIND",
                        "Barrel kind must match the declaration of " + struct.name(),
                        item.span());
                continue;
            }
            if (matches.isEmpty() && resolvedContract != null)
                matches = List.of(resolvedContract.span());
            if (matches.isEmpty() && resolvedStruct != null)
                matches = List.of(resolvedStruct.span());
            if (matches.isEmpty()) {
                Diagnostics.error(
                        diagnostics,
                        PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY.name(),
                        "Barrel entry '%s' in module %s does not resolve to a declaration"
                                .formatted(
                                        nonFunctionName(item), displayModule(module.coordinates())),
                        item.span());
                continue;
            }
            if (matches.size() > 1) {
                Diagnostics.error(
                        diagnostics,
                        PbsLinkErrors.E_LINK_AMBIGUOUS_BARREL_ENTRY.name(),
                        "Barrel entry '%s' in module %s resolves ambiguously"
                                .formatted(
                                        nonFunctionName(item), displayModule(module.coordinates())),
                        item.span(),
                        List.of(
                                new RelatedSpan(
                                        "One matching declaration is here", matches.getFirst())));
                continue;
            }

            if (item instanceof PbsAst.BarrelContractItem contractItem) {
                var expected = resolvedContract;
                if (expected != null
                        && !expected.typeParameters().stream()
                                .map(PbsAst.TypeParameter::name)
                                .toList()
                                .equals(
                                        contractItem.typeParameters().stream()
                                                .map(PbsAst.TypeParameter::name)
                                                .toList())) {
                    Diagnostics.error(
                            diagnostics,
                            "E_LINK_CONTRACT_PARAMETERS",
                            "Barrel contract parameters must preserve the declaration's ordered parameters",
                            contractItem.span());
                    continue;
                }
            }
            if (item instanceof PbsAst.BarrelStructItem structItem
                    && resolvedStruct != null
                    && !resolvedStruct.typeParameters().stream()
                            .map(PbsAst.TypeParameter::name)
                            .toList()
                            .equals(
                                    structItem.typeParameters().stream()
                                            .map(PbsAst.TypeParameter::name)
                                            .toList())) {
                Diagnostics.error(
                        diagnostics,
                        "E_LINK_STRUCT_PARAMETERS",
                        "Barrel struct parameters must preserve the declaration's ordered parameters",
                        structItem.span());
                continue;
            }
            if (nonFunctionVisibility(item) == PbsAst.Visibility.PUB) {
                exports.publicNameIds.add(symbolKey.nameId());
            }
        }

        return exports;
    }

    private PbsAst.StructDecl resolveStructExport(
            ModuleUnit module,
            String name,
            Map<ModuleRefKey, ModuleUnit> units,
            Set<String> visited) {
        if (!visited.add(module.coordinates() + ":" + name)) return null;
        for (var source : module.sourceFiles())
            for (var declaration : source.ast().topDecls())
                if (declaration instanceof PbsAst.StructDecl struct && struct.name().equals(name))
                    return struct;
        for (var source : module.sourceFiles())
            for (var imported : source.ast().imports())
                for (var item : imported.items()) {
                    if (!(item.alias() == null ? item.name() : item.alias()).equals(name)) continue;
                    var target =
                            units.get(
                                    new ModuleRefKey(
                                            imported.moduleRef().project(),
                                            imported.moduleRef().pathSegments()));
                    if (target != null
                            && target.barrelFiles().stream()
                                    .anyMatch(b ->
                                            b.ast().items().stream()
                                                    .anyMatch(i ->
                                                            i instanceof PbsAst.BarrelStructItem s
                                                                    && s.visibility()
                                                                            == PbsAst.Visibility.PUB
                                                                    && s.name()
                                                                            .equals(
                                                                                    item
                                                                                            .name())))) {
                        var resolved = resolveStructExport(target, item.name(), units, visited);
                        if (resolved != null) return resolved;
                    }
                }
        return null;
    }

    private List<PbsAst.FunctionDecl> resolveFunctionExport(
            ModuleUnit module,
            String name,
            Map<ModuleRefKey, ModuleUnit> units,
            Set<String> visited,
            NameTable names,
            SignatureInterning interning) {
        if (!visited.add(module.coordinates() + ":" + name)) return List.of();
        var result = new ArrayList<PbsAst.FunctionDecl>();
        for (var source : module.sourceFiles())
            for (var declaration : source.ast().topDecls())
                if (declaration instanceof PbsAst.FunctionDecl function
                        && function.name().equals(name)) result.add(function);
        if (!result.isEmpty()) return result;
        for (var source : module.sourceFiles())
            for (var imported : source.ast().imports())
                for (var item : imported.items()) {
                    if (!(item.alias() == null ? item.name() : item.alias()).equals(name)) continue;
                    var target =
                            units.get(
                                    new ModuleRefKey(
                                            imported.moduleRef().project(),
                                            imported.moduleRef().pathSegments()));
                    if (target != null) {
                        var candidates =
                                resolveFunctionExport(
                                        target,
                                        item.name(),
                                        units,
                                        new HashSet<>(visited),
                                        names,
                                        interning);
                        for (var candidate : candidates)
                            for (var barrel : target.barrelFiles())
                                for (var exported : barrel.ast().items())
                                    if (exported instanceof PbsAst.BarrelFunctionItem f
                                            && f.visibility() == PbsAst.Visibility.PUB
                                            && f.name().equals(item.name())
                                            && f.typeParameters().stream()
                                                    .map(PbsAst.TypeParameter::name)
                                                    .toList()
                                                    .equals(
                                                            candidate.typeParameters().stream()
                                                                    .map(PbsAst.TypeParameter::name)
                                                                    .toList())
                                            && functionKey(
                                                            f.name(),
                                                            f.typeParameters().size(),
                                                            f.parameterTypes().asList(),
                                                            f.returnKind(),
                                                            f.returnType(),
                                                            f.resultErrorType(),
                                                            names,
                                                            interning)
                                                    .equals(
                                                            functionKey(
                                                                    f.name(),
                                                                    candidate
                                                                            .typeParameters()
                                                                            .size(),
                                                                    candidate.parameters().stream()
                                                                            .map(
                                                                                    PbsAst.Parameter
                                                                                            ::typeRef)
                                                                            .toList(),
                                                                    candidate.returnKind(),
                                                                    candidate.returnType(),
                                                                    candidate.resultErrorType(),
                                                                    names,
                                                                    interning))) {
                                        result.add(candidate);
                                        break;
                                    }
                    }
                }
        return result;
    }

    private void validateImplementationOwners(ModuleUnit module, DiagnosticSink diagnostics) {
        var localOwners = new HashSet<String>();
        for (var source : module.sourceFiles())
            for (var declaration : source.ast().topDecls()) {
                if (declaration instanceof PbsAst.StructDecl s) localOwners.add(s.name());
                if (declaration instanceof PbsAst.ServiceDecl s) localOwners.add(s.name());
            }
        for (var source : module.sourceFiles())
            for (var declaration : source.ast().topDecls())
                if (declaration instanceof PbsAst.ImplementsDecl i
                        && !localOwners.contains(i.ownerType().name()))
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_CONTRACT_OWNER_MODULE",
                            "Contract implementations must be declared in the owner's module",
                            i.span());
    }

    private record ContractExportKey(ModuleRefKey module, String name) {}

    private PbsAst.ContractDecl resolveContractExport(
            ModuleUnit module,
            String name,
            Map<ModuleRefKey, ModuleUnit> units,
            Set<ContractExportKey> visited) {
        if (!visited.add(new ContractExportKey(toModuleRef(module.coordinates()), name)))
            return null;
        for (var source : module.sourceFiles())
            for (var declaration : source.ast().topDecls())
                if (declaration instanceof PbsAst.ContractDecl contract
                        && contract.name().equals(name)) return contract;
        for (var source : module.sourceFiles())
            for (var imported : source.ast().imports())
                for (var item : imported.items()) {
                    var local =
                            item.alias() == null || item.alias().isBlank()
                                    ? item.name()
                                    : item.alias();
                    if (!local.equals(name)) continue;
                    var target =
                            units.get(
                                    new ModuleRefKey(
                                            imported.moduleRef().project(),
                                            imported.moduleRef().pathSegments()));
                    if (target == null
                            || target.barrelFiles().stream()
                                    .noneMatch(b ->
                                            b.ast().items().stream()
                                                    .anyMatch(i ->
                                                            i instanceof PbsAst.BarrelContractItem c
                                                                    && c.visibility()
                                                                            == PbsAst.Visibility.PUB
                                                                    && c.name()
                                                                            .equals(item.name()))))
                        continue;
                    var contract = resolveContractExport(target, item.name(), units, visited);
                    if (contract != null) return contract;
                }
        return null;
    }

    private void validateImports(
            final ModuleUnit module,
            final Map<ModuleRefKey, ModuleExports> exportsByModule,
            final NameTable nameTable,
            final DiagnosticSink diagnostics) {
        for (final var source : module.sourceFiles()) {
            for (final var importDecl : source.ast().imports()) {
                final var targetModule =
                        new ModuleRefKey(
                                importDecl.moduleRef().project(),
                                importDecl.moduleRef().pathSegments());
                final var targetExports = exportsByModule.get(targetModule);
                if (targetExports == null) {
                    Diagnostics.error(
                            diagnostics,
                            PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND.name(),
                            "Import target module %s was not found"
                                    .formatted(displayModule(targetModule)),
                            importDecl.moduleRef().span());
                    continue;
                }

                if (importDecl.items().isEmpty()) {
                    continue;
                }

                for (final var importItem : importDecl.items()) {
                    final var importedNameId = nameTable.register(importItem.name());
                    if (targetExports.publicNameIds.contains(importedNameId)) {
                        continue;
                    }
                    if (!targetExports.declaredNameIds.contains(importedNameId)) {
                        Diagnostics.error(
                                diagnostics,
                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_UNRESOLVED.name(),
                                "Symbol '%s' does not exist in module %s"
                                                .formatted(
                                                        importItem.name(),
                                                        displayModule(targetModule))
                                        + inputMigrationHint(
                                                displayModule(targetModule), importItem.name()),
                                importItem.span());
                        continue;
                    }
                    if (!targetExports.publicNameIds.contains(importedNameId)) {
                        Diagnostics.error(
                                diagnostics,
                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC.name(),
                                "Symbol '%s' is not public in module %s"
                                        .formatted(importItem.name(), displayModule(targetModule)),
                                importItem.span());
                    }
                }
            }
        }
    }

    private ModuleDeclarations collectDeclarations(
            final ModuleUnit module,
            final NameTable nameTable,
            final SignatureInterning signatureInterning) {
        return collectDeclarations(module, nameTable, signatureInterning, () -> {});
    }

    private ModuleDeclarations collectDeclarations(
            final ModuleUnit module,
            final NameTable nameTable,
            final SignatureInterning signatureInterning,
            final Runnable checkCancelled) {
        final var declarations = new ModuleDeclarations();

        for (final var sourceFile : module.sourceFiles()) {
            checkCancelled.run();
            for (final var topDecl : sourceFile.ast().topDecls()) {
                checkCancelled.run();
                if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                    final var key =
                            functionKey(
                                    functionDecl.name(),
                                    functionDecl.typeParameters().size(),
                                    functionDecl.parameters().stream()
                                            .map(PbsAst.Parameter::typeRef)
                                            .toList(),
                                    functionDecl.returnKind(),
                                    functionDecl.returnType(),
                                    functionDecl.resultErrorType(),
                                    nameTable,
                                    signatureInterning);
                    declarations
                            .functionsBySignature
                            .computeIfAbsent(key, ignored -> new ArrayList<>())
                            .add(functionDecl.span());
                    declarations.declaredNameIds.add(key.nameId());
                    continue;
                }

                if (topDecl instanceof PbsAst.RomDecl rom) {
                    registerNonFunctionDeclaration(
                            declarations, NonFunctionKind.ROM, rom.name(), rom.span(), nameTable);
                } else if (topDecl instanceof PbsAst.StructDecl structDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.STRUCT,
                            structDecl.name(),
                            structDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.STRUCT,
                            builtinTypeDecl.name(),
                            builtinTypeDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.CONTRACT,
                            contractDecl.name(),
                            contractDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.HostDecl hostDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.HOST,
                            hostDecl.name(),
                            hostDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.ERROR,
                            errorDecl.name(),
                            errorDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.ENUM,
                            enumDecl.name(),
                            enumDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.SERVICE,
                            serviceDecl.name(),
                            serviceDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.GLOBAL,
                            globalDecl.name(),
                            globalDecl.span(),
                            nameTable);
                } else if (topDecl instanceof PbsAst.ConstDecl constDecl) {
                    registerNonFunctionDeclaration(
                            declarations,
                            NonFunctionKind.CONST,
                            constDecl.name(),
                            constDecl.span(),
                            nameTable);
                }
            }
        }

        return declarations;
    }

    private void registerNonFunctionDeclaration(
            final ModuleDeclarations declarations,
            final NonFunctionKind kind,
            final String name,
            final Span span,
            final NameTable nameTable) {
        final var key = new NonFunctionSymbolKey(kind, nameTable.register(name));
        declarations
                .nonFunctionsByKindAndName
                .computeIfAbsent(key, ignored -> new ArrayList<>())
                .add(span);
        declarations.declaredNameIds.add(key.nameId());
    }

    private FunctionSymbolKey functionKey(
            final String name,
            final int typeArity,
            final List<PbsAst.TypeRef> parameterTypes,
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType,
            final NameTable nameTable,
            final SignatureInterning signatureInterning) {
        return new FunctionSymbolKey(
                nameTable.register(name),
                callableShapeId(
                        parameterTypes,
                        returnKind,
                        returnType,
                        resultErrorType,
                        signatureInterning),
                typeArity);
    }

    private CallableShapeId callableShapeId(
            final List<PbsAst.TypeRef> parameterTypes,
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType,
            final SignatureInterning signatureInterning) {
        final var parameterSurfaceIds = new ArrayList<TypeSurfaceId>(parameterTypes.size());
        for (final var parameterType : parameterTypes) {
            parameterSurfaceIds.add(
                    signatureInterning.typeSurfaces().register(typeSurfaceKey(parameterType)));
        }
        final var outputSurfaceId =
                signatureInterning
                        .typeSurfaces()
                        .register(outputSurfaceKey(returnKind, returnType, resultErrorType));
        return signatureInterning
                .callableShapes()
                .register(ReadOnlyList.wrap(parameterSurfaceIds), outputSurfaceId);
    }

    private String outputSurfaceKey(
            final PbsAst.ReturnKind returnKind,
            final PbsAst.TypeRef returnType,
            final PbsAst.TypeRef resultErrorType) {
        return switch (returnKind) {
            case INFERRED_UNIT -> "infer_unit";
            case EXPLICIT_UNIT -> "unit";
            case PLAIN -> typeSurfaceKey(returnType);
            case RESULT ->
                    "result<" + typeSurfaceKey(resultErrorType) + ">" + typeSurfaceKey(returnType);
        };
    }

    private NonFunctionKind nonFunctionKind(final PbsAst.BarrelItem item) {
        if (item instanceof PbsAst.BarrelRomItem rom) return NonFunctionKind.ROM;
        if (item instanceof PbsAst.BarrelStructItem) {
            return NonFunctionKind.STRUCT;
        }
        if (item instanceof PbsAst.BarrelContractItem) {
            return NonFunctionKind.CONTRACT;
        }
        if (item instanceof PbsAst.BarrelHostItem) {
            return NonFunctionKind.HOST;
        }
        if (item instanceof PbsAst.BarrelErrorItem) {
            return NonFunctionKind.ERROR;
        }
        if (item instanceof PbsAst.BarrelEnumItem) {
            return NonFunctionKind.ENUM;
        }
        if (item instanceof PbsAst.BarrelServiceItem) {
            return NonFunctionKind.SERVICE;
        }
        if (item instanceof PbsAst.BarrelGlobalItem) {
            return NonFunctionKind.GLOBAL;
        }
        if (item instanceof PbsAst.BarrelConstItem) {
            return NonFunctionKind.CONST;
        }

        return null;
    }

    private String nonFunctionName(final PbsAst.BarrelItem item) {
        if (item instanceof PbsAst.BarrelRomItem rom) return rom.name();
        if (item instanceof PbsAst.BarrelStructItem structItem) {
            return structItem.name();
        }
        if (item instanceof PbsAst.BarrelContractItem contractItem) {
            return contractItem.name();
        }
        if (item instanceof PbsAst.BarrelHostItem hostItem) {
            return hostItem.name();
        }
        if (item instanceof PbsAst.BarrelErrorItem errorItem) {
            return errorItem.name();
        }
        if (item instanceof PbsAst.BarrelEnumItem enumItem) {
            return enumItem.name();
        }
        if (item instanceof PbsAst.BarrelServiceItem serviceItem) {
            return serviceItem.name();
        }
        if (item instanceof PbsAst.BarrelGlobalItem globalItem) {
            return globalItem.name();
        }
        if (item instanceof PbsAst.BarrelConstItem constItem) {
            return constItem.name();
        }

        return "<unknown>";
    }

    private PbsAst.Visibility nonFunctionVisibility(final PbsAst.BarrelItem item) {
        if (item instanceof PbsAst.BarrelRomItem rom) return rom.visibility();
        if (item instanceof PbsAst.BarrelStructItem structItem) {
            return structItem.visibility();
        }
        if (item instanceof PbsAst.BarrelContractItem contractItem) {
            return contractItem.visibility();
        }
        if (item instanceof PbsAst.BarrelHostItem hostItem) {
            return hostItem.visibility();
        }
        if (item instanceof PbsAst.BarrelErrorItem errorItem) {
            return errorItem.visibility();
        }
        if (item instanceof PbsAst.BarrelEnumItem enumItem) {
            return enumItem.visibility();
        }
        if (item instanceof PbsAst.BarrelServiceItem serviceItem) {
            return serviceItem.visibility();
        }
        if (item instanceof PbsAst.BarrelGlobalItem globalItem) {
            return globalItem.visibility();
        }
        if (item instanceof PbsAst.BarrelConstItem constItem) {
            return constItem.visibility();
        }

        return PbsAst.Visibility.MOD;
    }

    private ModuleRefKey toModuleRef(final ModuleCoordinates coordinates) {
        return new ModuleRefKey(coordinates.project(), coordinates.pathSegments());
    }

    private String displayModule(final ModuleCoordinates coordinates) {
        return displayModule(new ModuleRefKey(coordinates.project(), coordinates.pathSegments()));
    }

    private String displayModule(final ModuleRefKey moduleRef) {
        if (moduleRef.pathSegments().isEmpty()) {
            return "@%s:<root>".formatted(PbsSourceNames.project(moduleRef.project()));
        }
        return "@%s:%s"
                .formatted(
                        PbsSourceNames.project(moduleRef.project()),
                        String.join("/", moduleRef.pathSegments().asList()));
    }

    public record ModuleCoordinates(String project, ReadOnlyList<String> pathSegments) {}

    public record SourceFile(FileId fileId, PbsAst.File ast) {}

    public record BarrelFile(FileId fileId, PbsAst.BarrelFile ast) {}

    public record ModuleUnit(
            ModuleCoordinates coordinates,
            ReadOnlyList<SourceFile> sourceFiles,
            ReadOnlyList<BarrelFile> barrelFiles) {}

    private record ModuleRefKey(String project, ReadOnlyList<String> pathSegments) {}

    private enum NonFunctionKind {
        ROM,
        STRUCT,
        CONTRACT,
        HOST,
        ERROR,
        ENUM,
        SERVICE,
        GLOBAL,
        CONST
    }

    private record NonFunctionSymbolKey(NonFunctionKind kind, NameId nameId) {}

    private record FunctionSymbolKey(
            NameId nameId, CallableShapeId callableShapeId, int typeArity) {}

    private record SignatureInterning(
            TypeSurfaceTable typeSurfaces, CallableShapeTable callableShapes) {}

    private static final class ModuleDeclarations {
        private final Map<NonFunctionSymbolKey, List<Span>> nonFunctionsByKindAndName =
                new HashMap<>();
        private final Map<FunctionSymbolKey, List<Span>> functionsBySignature = new HashMap<>();
        private final Set<NameId> declaredNameIds = new HashSet<>();
    }

    private static final class ModuleExports {
        private final Set<NameId> declaredNameIds = new HashSet<>();
        private final Set<NameId> publicNameIds = new HashSet<>();
    }
}
