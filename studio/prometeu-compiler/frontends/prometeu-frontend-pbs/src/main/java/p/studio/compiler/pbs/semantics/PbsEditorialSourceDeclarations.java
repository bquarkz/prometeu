package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Model;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialSourceDeclarations {
    private final PbsAst.File ast;
    private final ReadOnlyList<PbsAst.TopDecl> editorialSupplementalTopDecls;
    private final Map<String, TopDeclSymbol> importedSymbols;
    private final Map<String, TopDeclSymbol> supplementalSymbols;
    private final Map<String, TopDeclSymbol> topLevelSymbols;
    private final Map<String, PbsAst.TypeRef> aliasedTypeRefs;
    private final Map<String, PbsAst.TopDecl> concreteSymbols;
    private final Model model;
    private final Runnable check;

    PbsEditorialSourceDeclarations(
            PbsAst.File ast,
            ReadOnlyList<PbsAst.TopDecl> editorialSupplementalTopDecls,
            Map<String, TopDeclSymbol> importedSymbols,
            Map<String, PbsAst.TopDecl> concreteSymbols,
            Model model,
            Runnable check) {
        this.ast = ast;
        this.editorialSupplementalTopDecls = editorialSupplementalTopDecls;
        this.importedSymbols = importedSymbols;
        this.concreteSymbols = concreteSymbols;
        this.model = model;
        this.check = check;
        this.topLevelSymbols = buildTopLevelSymbols();
        this.supplementalSymbols = buildSupplementalSymbols();
        this.aliasedTypeRefs = buildAliasedTypeRefs();
    }

    Map<String, TopDeclSymbol> importedSymbols() {
        return importedSymbols;
    }

    Map<String, TopDeclSymbol> supplementalSymbols() {
        return supplementalSymbols;
    }

    Map<String, TopDeclSymbol> topLevelSymbols() {
        return topLevelSymbols;
    }

    private Map<String, TopDeclSymbol> buildTopLevelSymbols() {
        final Map<String, TopDeclSymbol> symbols = new LinkedHashMap<>();
        for (final var topDecl : ast.topDecls()) {
            check.run();
            final String name = topDeclName(topDecl);
            if (name == null || symbols.containsKey(name)) {
                continue;
            }
            symbols.put(name, new TopDeclSymbol(name, topDecl, "current module"));
        }
        return Map.copyOf(symbols);
    }

    static Map<String, TopDeclSymbol> buildImportedSymbols(
            PbsAst.File ast, ArrayList<PbsAst.TopDecl> expandedSupplementals, Runnable check) {
        final Map<String, TopDeclSymbol> symbols = new LinkedHashMap<>();
        for (final var importDecl : ast.imports()) {
            check.run();
            final String moduleLabel = formatModuleRef(importDecl.moduleRef());
            for (final var item : importDecl.items()) {
                check.run();
                final String localName =
                        item.alias() == null || item.alias().isBlank()
                                ? item.name()
                                : item.alias();
                final var bindings =
                        expandedSupplementals.stream()
                                .filter(d ->
                                        d instanceof PbsAst.TypeBindingDecl b
                                                && b.name().equals(localName)
                                                && b.span()
                                                        .getFileId()
                                                        .equals(ast.span().getFileId()))
                                .map(d -> ((PbsAst.TypeBindingDecl) d).declaration())
                                .distinct()
                                .toList();
                final PbsAst.TopDecl target =
                        bindings.size() == 1
                                ? bindings.getFirst()
                                : bindings.isEmpty()
                                        ? findSupplementalTopDecl(
                                                item.name(), expandedSupplementals)
                                        : null;
                if (target == null) {
                    continue;
                }
                symbols.put(
                        localName,
                        new TopDeclSymbol(
                                localName,
                                cloneTopDeclWithName(target, localName),
                                moduleLabel));
                if (!localName.equals(item.name())) {
                    expandedSupplementals.add(cloneTopDeclWithName(target, localName));
                }
            }
        }
        return Map.copyOf(symbols);
    }

    private Map<String, TopDeclSymbol> buildSupplementalSymbols() {
        final Map<String, TopDeclSymbol> symbols = new LinkedHashMap<>();
        for (final var topDecl : editorialSupplementalTopDecls) {
            check.run();
            final String name = topDeclName(topDecl);
            if (name == null
                    || importedSymbols.containsKey(name)
                    || symbols.containsKey(name)) {
                continue;
            }
            symbols.put(name, new TopDeclSymbol(name, topDecl, "imported context"));
        }
        return Map.copyOf(symbols);
    }

    private Map<String, PbsAst.TypeRef> buildAliasedTypeRefs() {
        final Map<String, PbsAst.TypeRef> typeRefs = new HashMap<>();
        for (final var entry : importedSymbols.entrySet()) {
            if (entry.getValue().decl() instanceof PbsAst.StructDecl structDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(structDecl.name(), structDecl.span()));
            } else if (entry.getValue().decl()
                    instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(builtinTypeDecl.name(), builtinTypeDecl.span()));
            } else if (entry.getValue().decl() instanceof PbsAst.ServiceDecl serviceDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(serviceDecl.name(), serviceDecl.span()));
            } else if (entry.getValue().decl() instanceof PbsAst.HostDecl hostDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(hostDecl.name(), hostDecl.span()));
            } else if (entry.getValue().decl() instanceof PbsAst.ContractDecl contractDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(contractDecl.name(), contractDecl.span()));
            } else if (entry.getValue().decl() instanceof PbsAst.EnumDecl enumDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(enumDecl.name(), enumDecl.span()));
            } else if (entry.getValue().decl() instanceof PbsAst.ErrorDecl errorDecl) {
                typeRefs.put(
                        entry.getKey(),
                        PbsAst.TypeRef.simple(errorDecl.name(), errorDecl.span()));
            }
        }
        return Map.copyOf(typeRefs);
    }

    Set<String> topLevelBindingNames() {
        final LinkedHashSet<String> names = new LinkedHashSet<>();
        names.addAll(topLevelSymbols.keySet());
        names.addAll(supplementalSymbols.keySet());
        names.addAll(importedSymbols.keySet());
        return names;
    }

    PbsAst.TypeRef aliasExpandedTypeRef(final PbsAst.TypeRef typeRef) {
        if (typeRef == null) {
            return null;
        }
        return switch (typeRef.kind()) {
            case SIMPLE -> {
                var base = aliasedTypeRefs.getOrDefault(typeRef.name(), typeRef);
                var origin = model.contractTypes.declaration(typeRef);
                if (origin != null && topDeclName(origin) != null) {
                    base = PbsAst.TypeRef.simple(topDeclName(origin), origin.span());
                }
                yield typeRef.arguments().isEmpty()
                        ? base
                        : PbsAst.TypeRef.applied(
                                base.name(),
                                ReadOnlyList.wrap(
                                        typeRef.arguments().stream()
                                                .map(this::aliasExpandedTypeRef)
                                                .toList()),
                                base.span());
            }
            case FN ->
                    PbsAst.TypeRef.function(
                            ReadOnlyList.wrap(
                                    typeRef.fields().stream()
                                            .map(f ->
                                                    new PbsAst.NamedTypeField(
                                                            null,
                                                            aliasExpandedTypeRef(f.typeRef()),
                                                            f.span()))
                                            .toList()),
                            aliasExpandedTypeRef(typeRef.inner()),
                            typeRef.span());
            case ARRAY ->
                    PbsAst.TypeRef.array(aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
            case ROM_ARRAY ->
                    PbsAst.TypeRef.romArray(
                            aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
            case ROM_TABLE -> PbsAst.TypeRef.romTable(typeRef.span());
            case ROM_MAP ->
                    PbsAst.TypeRef.romMap(
                            aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
            case OPTIONAL ->
                    PbsAst.TypeRef.optional(
                            aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
            case GROUP ->
                    PbsAst.TypeRef.group(aliasExpandedTypeRef(typeRef.inner()), typeRef.span());
            case NAMED_TUPLE -> {
                final ArrayList<PbsAst.NamedTypeField> fields =
                        new ArrayList<>(typeRef.fields().size());
                for (final var field : typeRef.fields()) {
                    fields.add(
                            new PbsAst.NamedTypeField(
                                    field.label(),
                                    aliasExpandedTypeRef(field.typeRef()),
                                    field.span()));
                }
                yield new PbsAst.TypeRef(
                        PbsAst.TypeRefKind.NAMED_TUPLE,
                        typeRef.name(),
                        ReadOnlyList.wrap(fields),
                        null,
                        typeRef.span());
            }
            case UNIT, SELF, ERROR -> typeRef;
        };
    }

    private static PbsAst.TopDecl findSupplementalTopDecl(
            final String name, final List<PbsAst.TopDecl> supplementals) {
        PbsAst.TopDecl found = null;
        for (final var topDecl : supplementals) {
            if (name.equals(topDeclName(topDecl))) {
                if (found != null && found != topDecl) return null;
                found = topDecl;
            }
        }
        return found;
    }

    static String topDeclName(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.RomDecl romDecl) {
            return romDecl.name();
        }
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            return functionDecl.name();
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            return structDecl.name();
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return builtinTypeDecl.name();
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

        if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
            return enumDecl.name();
        }
        if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
            return errorDecl.name();
        }
        if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
            return globalDecl.name();
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl) {
            return constDecl.name();
        }
        return null;
    }

    private static String formatModuleRef(final PbsAst.ModuleRef moduleRef) {
        if (moduleRef == null) {
            return "";
        }
        if (moduleRef.pathSegments().isEmpty()) {
            return "@%s:<root>".formatted(PbsSourceNames.project(moduleRef.project()));
        }
        return "@%s:%s"
                .formatted(
                        PbsSourceNames.project(moduleRef.project()),
                        String.join("/", moduleRef.pathSegments().asList()));
    }

    private static PbsAst.TopDecl cloneTopDeclWithName(
            final PbsAst.TopDecl topDecl, final String newName) {
        if (topDecl instanceof PbsAst.RomDecl rom) {
            return new PbsAst.RomDecl(
                    newName,
                    rom.fields(),
                    rom.attributes(),
                    rom.fieldAttributes(),
                    rom.fieldDefaults(),
                    rom.span());
        }
        if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
            return new PbsAst.FunctionDecl(
                    newName,
                    functionDecl.typeParameters(),
                    functionDecl.parameters(),
                    functionDecl.returnKind(),
                    functionDecl.returnType(),
                    functionDecl.resultErrorType(),
                    functionDecl.attributes(),
                    functionDecl.lifecycleMarker(),
                    functionDecl.body(),
                    functionDecl.applicationOrigin(),
                    functionDecl.span());
        }
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            return new PbsAst.StructDecl(
                    newName,
                    structDecl.typeParameters(),
                    structDecl.fields(),
                    structDecl.methods(),
                    structDecl.ctors(),
                    structDecl.hasBody(),
                    structDecl.attributes(),
                    structDecl.applicationOrigin(),
                    structDecl.span());
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return new PbsAst.BuiltinTypeDecl(
                    newName,
                    builtinTypeDecl.fields(),
                    builtinTypeDecl.signatures(),
                    builtinTypeDecl.attributes(),
                    builtinTypeDecl.span());
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            return new PbsAst.ServiceDecl(
                    newName,
                    serviceDecl.methods(),
                    serviceDecl.constants(),
                    serviceDecl.attributes(),
                    serviceDecl.span());
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            return new PbsAst.HostDecl(
                    newName, hostDecl.signatures(), hostDecl.attributes(), hostDecl.span());
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            return new PbsAst.ContractDecl(
                    newName,
                    contractDecl.typeParameters(),
                    contractDecl.signatures(),
                    contractDecl.attributes(),
                    contractDecl.span());
        }

        if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
            return new PbsAst.EnumDecl(
                    newName, enumDecl.cases(), enumDecl.attributes(), enumDecl.span());
        }
        if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
            return new PbsAst.ErrorDecl(
                    newName, errorDecl.cases(), errorDecl.attributes(), errorDecl.span());
        }
        if (topDecl instanceof PbsAst.GlobalDecl globalDecl) {
            return new PbsAst.GlobalDecl(
                    newName,
                    globalDecl.explicitType(),
                    globalDecl.initializer(),
                    globalDecl.span());
        }
        if (topDecl instanceof PbsAst.ConstDecl constDecl) {
            return new PbsAst.ConstDecl(
                    newName,
                    constDecl.explicitType(),
                    constDecl.initializer(),
                    constDecl.attributes(),
                    constDecl.span());
        }
        return topDecl;
    }

    TopDeclSymbol resolveTopDeclSymbol(final String symbolName) {
        var concrete = concreteSymbols.get(symbolName);
        if (concrete != null)
            return new TopDeclSymbol(symbolName, concrete, "generic application");
        final TopDeclSymbol importedSymbol = importedSymbols.get(symbolName);
        if (importedSymbol != null) {
            return importedSymbol;
        }
        final TopDeclSymbol topLevelSymbol = topLevelSymbols.get(symbolName);
        if (topLevelSymbol != null) {
            return topLevelSymbol;
        }
        return supplementalSymbols.get(symbolName);
    }

    record TopDeclSymbol(String localName, PbsAst.TopDecl decl, String origin) {}
}
