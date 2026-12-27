package p.studio.compiler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.semantics.PbsSourceBindings;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.compiler.services.PbsTypeDependencies;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

/** Resolves named imports only when a unique public barrel item binds to a declaration. */
final class PbsHighlightImports {
    private enum Purpose {
        STRICT,
        HIERARCHY,
        HIGHLIGHT,
        COMPLETION,
        SIGNATURE_HELP
    }

    static Map<Integer, PbsSemanticKind> resolve(
            FrontendHighlightSnapshot snapshot, PbsAst.File current, Runnable check) {
        return resolve(snapshot, current, check, ignored -> {}, Purpose.HIGHLIGHT);
    }

    static Map<Integer, PbsSemanticKind> resolve(
            FrontendHighlightSnapshot snapshot,
            PbsAst.File current,
            Runnable check,
            Consumer<PbsDeclarationContext> capture) {
        return resolve(snapshot, current, check, capture, Purpose.STRICT);
    }

    static Map<Integer, PbsSemanticKind> resolve(
            FrontendHighlightSnapshot snapshot,
            PbsAst.File current,
            Runnable check,
            Consumer<PbsDeclarationContext> capture,
            boolean completion) {
        return resolve(
                snapshot,
                current,
                check,
                capture,
                completion ? Purpose.COMPLETION : Purpose.STRICT);
    }

    static void captureSignatureHelp(
            FrontendHighlightSnapshot snapshot,
            PbsAst.File current,
            Runnable check,
            Consumer<PbsDeclarationContext> capture) {
        resolve(snapshot, current, check, capture, Purpose.SIGNATURE_HELP);
    }

    private static Map<Integer, PbsSemanticKind> resolve(
            FrontendHighlightSnapshot snapshot,
            PbsAst.File current,
            Runnable check,
            Consumer<PbsDeclarationContext> capture,
            Purpose purpose) {
        return resolve(snapshot, current, check, capture, purpose, index(snapshot, check, purpose));
    }

    static ModuleIndex hierarchyIndex(FrontendHighlightSnapshot snapshot, Runnable check) {
        return index(snapshot, check, Purpose.STRICT);
    }

    static PbsDeclarationContext hierarchyContext(
            FrontendHighlightSnapshot snapshot,
            PbsAst.File file,
            Runnable check,
            ModuleIndex index) {
        var result = new PbsDeclarationContext[1];
        resolve(snapshot, file, check, value -> result[0] = value, Purpose.HIERARCHY, index);
        return result[0];
    }

    static final class ModuleIndex {
        private final List<PbsModuleVisibilityValidator.ModuleUnit> units;
        private final Map<PbsAst.BarrelItem, Span> bound;
        private final Map<FileId, Path> paths;
        private final boolean incomplete;
        private final Map<List<String>, Map<String, List<String>>> importBindings;
        private final Map<List<String>, Set<String>> ambiguousNames;
        private PbsHighlightDependencyIndex dependencies;

        private ModuleIndex(
                List<PbsModuleVisibilityValidator.ModuleUnit> units,
                Map<PbsAst.BarrelItem, Span> bound,
                Map<FileId, Path> paths,
                boolean incomplete,
                Map<List<String>, Map<String, List<String>>> importBindings,
                Map<List<String>, Set<String>> ambiguousNames) {
            this.units = units;
            this.bound = bound;
            this.paths = paths;
            this.incomplete = incomplete;
            this.importBindings = importBindings;
            this.ambiguousNames = ambiguousNames;
        }

        // A module index belongs to the single worker processing a capture.
        private PbsHighlightDependencyIndex dependencies(Runnable check) {
            if (dependencies == null)
                dependencies =
                        PbsHighlightDependencyIndex.build(
                                units, bound, importBindings, ambiguousNames, check);
            return dependencies;
        }
    }

    static String moduleOwner(FrontendSourceDocument source) {
        var owner = source.moduleProject();
        // Keep local siblings together without exposing them through reserved SDK imports.
        if (("core".equals(owner) && !"CORE".equals(source.origin()))
                || ("sdk".equals(owner) && !"SDK".equals(source.origin()))) return "\0" + owner;
        return owner;
    }

    private static ModuleIndex index(
            FrontendHighlightSnapshot snapshot, Runnable check, Purpose purpose) {
        boolean completion = purpose == Purpose.COMPLETION;
        boolean highlight = purpose == Purpose.HIGHLIGHT;
        boolean signatureHelp = purpose == Purpose.SIGNATURE_HELP;
        var sources =
                new HashMap<List<String>, ArrayList<PbsModuleVisibilityValidator.SourceFile>>();
        var barrels =
                new HashMap<List<String>, ArrayList<PbsModuleVisibilityValidator.BarrelFile>>();
        var invalid = new HashSet<List<String>>();
        var unavailable = new HashSet<List<String>>();
        var importBindings = new HashMap<List<String>, Map<String, List<String>>>();
        var ambiguousNames = new HashMap<List<String>, Set<String>>();
        var paths = new HashMap<FileId, Path>();
        int nextId = 0;
        for (var source : snapshot.sources()) {
            check.run();
            if (!snapshot.document().languageId().equals(source.languageId())
                    || source.moduleProject() == null
                    || source.sourceRole() == FrontendSourceRole.UNKNOWN) continue;
            var key = new ArrayList<String>();
            key.add(moduleOwner(source));
            key.addAll(source.modulePath());
            var id = new FileId(nextId++);
            paths.put(id, source.path());
            var diagnostics = DiagnosticSink.empty();
            var tokens = PbsLexer.lex(source.text(), id, diagnostics, Integer.MAX_VALUE, check);
            var declarationsAreIntact = false;
            if (source.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                var ast = PbsBarrelParser.parse(tokens, id, diagnostics, check);
                barrels.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(new PbsModuleVisibilityValidator.BarrelFile(id, ast));
            } else {
                var mode =
                        source.origin().equals("SDK") || source.origin().equals("CORE")
                                ? PbsParser.ParseMode.INTERFACE_MODULE
                                : PbsParser.ParseMode.ORDINARY;
                PbsAst.File ast;
                if (highlight && source.path().equals(snapshot.document().path())) {
                    var parsed =
                            PbsParser.parseForHighlightDependencies(
                                    tokens, id, diagnostics, mode, check);
                    ast = parsed.file();
                    declarationsAreIntact = parsed.declarationsAreIntact();
                } else {
                    ast = PbsParser.parse(tokens, id, diagnostics, mode, check);
                }
                // The live document is already parsed separately for local scope. An
                // incomplete edit must not discard otherwise valid sibling sources.
                if ((completion || signatureHelp)
                        && source.path().equals(snapshot.document().path())
                        && diagnostics.hasErrors()) {
                    invalid.add(key);
                    continue;
                }
                var names = importBindings.computeIfAbsent(key, ignored -> new HashMap<>());
                for (var imp : ast.imports())
                    for (var item : imp.items()) {
                        check.run();
                        var localName = item.alias() == null ? item.name() : item.alias();
                        var target = new ArrayList<String>();
                        if (imp.moduleRef() == null || imp.moduleRef().project() == null) {
                            ambiguousNames
                                    .computeIfAbsent(key, ignored -> new HashSet<>())
                                    .add(localName);
                            continue;
                        }
                        target.add(imp.moduleRef().project());
                        target.addAll(imp.moduleRef().pathSegments().asList());
                        target.add(item.name());
                        var previous = names.putIfAbsent(localName, target);
                        if (previous != null && !previous.equals(target))
                            ambiguousNames
                                    .computeIfAbsent(key, ignored -> new HashSet<>())
                                    .add(localName);
                    }
                sources.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(new PbsModuleVisibilityValidator.SourceFile(id, ast));
            }
            if (diagnostics.hasErrors()) {
                invalid.add(key);
                // Recovery at confirmed expression boundaries preserves declaration
                // and import evidence for this document's module.
                if (!declarationsAreIntact) {
                    unavailable.add(key);
                }
            }
        }
        var units = new ArrayList<PbsModuleVisibilityValidator.ModuleUnit>();
        for (var key : barrels.keySet()) {
            check.run();
            if (unavailable.contains(key)) continue;
            units.add(
                    new PbsModuleVisibilityValidator.ModuleUnit(
                            new PbsModuleVisibilityValidator.ModuleCoordinates(
                                    key.getFirst(), ReadOnlyList.wrap(key.subList(1, key.size()))),
                            ReadOnlyList.wrap(sources.getOrDefault(key, new ArrayList<>())),
                            ReadOnlyList.wrap(barrels.get(key))));
        }
        // Individual declaration collection and export traversal remain indivisible.
        check.run();
        var bound =
                new PbsModuleVisibilityValidator()
                        .boundBarrelDeclarations(ReadOnlyList.wrap(units), new NameTable(), check);
        check.run();
        return new ModuleIndex(
                List.copyOf(units),
                bound,
                Map.copyOf(paths),
                !invalid.isEmpty(),
                importBindings,
                ambiguousNames);
    }

    private static Map<Integer, PbsSemanticKind> resolve(
            FrontendHighlightSnapshot snapshot,
            PbsAst.File current,
            Runnable check,
            Consumer<PbsDeclarationContext> capture,
            Purpose purpose,
            ModuleIndex moduleIndex) {
        boolean completion = purpose == Purpose.COMPLETION;
        boolean highlight = purpose == Purpose.HIGHLIGHT;
        boolean signatureHelp = purpose == Purpose.SIGNATURE_HELP;
        var units = moduleIndex.units;
        var bound = moduleIndex.bound;
        var paths = moduleIndex.paths;
        var importBindings = moduleIndex.importBindings;
        var ambiguousNames = moduleIndex.ambiguousNames;
        var exports = new HashMap<List<String>, List<String>>();
        if (completion)
            for (var unit : units) {
                check.run();
                if (unit.barrelFiles().size() != 1 || unit.coordinates().project().startsWith("\0"))
                    continue;
                var byName = new HashMap<String, List<PbsAst.BarrelItem>>();
                for (var export : unit.barrelFiles().getFirst().ast().items()) {
                    check.run();
                    if (export.visibility() == PbsAst.Visibility.PUB)
                        byName.computeIfAbsent(export.name(), ignored -> new ArrayList<>())
                                .add(export);
                }
                var key = new ArrayList<String>();
                key.add(unit.coordinates().project());
                key.addAll(unit.coordinates().pathSegments().asList());
                var names = new ArrayList<String>();
                for (var entry : byName.entrySet()) {
                    check.run();
                    var group = entry.getValue();
                    if (group.stream().anyMatch(export -> !bound.containsKey(export))) continue;
                    if (group.size() > 1
                            && group.stream()
                                    .anyMatch(export ->
                                            !(export instanceof PbsAst.BarrelFunctionItem)))
                        continue;
                    if (group.stream().map(bound::get).distinct().count() != group.size()) continue;
                    if (ambiguous(
                            key,
                            entry.getKey(),
                            importBindings,
                            ambiguousNames,
                            new HashSet<>(),
                            check)) continue;
                    names.add(entry.getKey());
                }
                names.sort(String::compareTo);
                exports.put(List.copyOf(key), List.copyOf(names));
            }
        var result = new HashMap<Integer, PbsSemanticKind>();
        var builtinSpans = new HashSet<Span>();
        for (var unit : units)
            for (var file : unit.sourceFiles())
                for (var top : file.ast().topDecls()) {
                    check.run();
                    if (top instanceof PbsAst.BuiltinTypeDecl) builtinSpans.add(top.span());
                }
        var selected = new HashMap<String, List<Span>>();
        var selectedKinds = new HashMap<String, PbsSemanticKind>();
        var importCounts = new HashMap<String, Integer>();
        var suppressedTypeImports = new HashSet<String>();
        var suppressedFunctionImports = new HashSet<String>();
        for (var imp : current.imports())
            for (var item : imp.items())
                importCounts.merge(
                        item.alias() == null ? item.name() : item.alias(), 1, Integer::sum);
        for (var imp : current.imports()) {
            check.run();
            if (imp.moduleRef() == null || imp.moduleRef().project() == null) continue;
            var moduleMatches =
                    units.stream()
                            .filter(unit ->
                                    unit.coordinates().project().equals(imp.moduleRef().project())
                                            && unit.coordinates()
                                                    .pathSegments()
                                                    .asList()
                                                    .equals(imp.moduleRef().pathSegments().asList())
                                            && unit.barrelFiles().size() == 1)
                            .count();
            if (moduleMatches == 1) {
                var currentTokens =
                        PbsLexer.lex(
                                snapshot.document().text(),
                                FileId.none(),
                                DiagnosticSink.empty(),
                                Integer.MAX_VALUE,
                                check);
                for (var token : currentTokens) {
                    check.run();
                    if (imp.moduleRef().span().contains(token.start())
                            && (token.kind() == PbsTokenKind.IDENTIFIER
                                    || token.kind() == PbsTokenKind.STRING_LITERAL))
                        result.put(token.start(), PbsSemanticKind.MODULE);
                }
            }
            for (var item : imp.items()) {
                check.run();
                var targetModule = new ArrayList<String>();
                targetModule.add(imp.moduleRef().project());
                targetModule.addAll(imp.moduleRef().pathSegments().asList());
                if (ambiguous(
                        targetModule,
                        item.name(),
                        importBindings,
                        ambiguousNames,
                        new HashSet<>(),
                        check)) continue;
                PbsSemanticKind found = null;
                var declarations = new ArrayList<Span>();
                boolean allFunctions = true;
                boolean invalidExport = false;
                for (var unit : units) {
                    check.run();
                    if (!unit.coordinates().project().equals(imp.moduleRef().project())
                            || !unit.coordinates()
                                    .pathSegments()
                                    .asList()
                                    .equals(imp.moduleRef().pathSegments().asList())) continue;
                    for (var barrel : unit.barrelFiles())
                        for (var export : barrel.ast().items()) {
                            check.run();
                            if (export.visibility() != PbsAst.Visibility.PUB
                                    || !export.name().equals(item.name())) continue;
                            if (!bound.containsKey(export)) {
                                invalidExport = true;
                                continue;
                            }
                            allFunctions &= export instanceof PbsAst.BarrelFunctionItem;
                            var kind = kind(export);
                            if (kind != null) {
                                found = kind;
                                declarations.add(bound.get(export));
                            }
                        }
                }
                if (!invalidExport
                        && (declarations.size() == 1 || (declarations.size() > 1 && allFunctions))
                        && new HashSet<>(declarations).size() == declarations.size()) {
                    if (declarations.size() == 1 && builtinSpans.contains(declarations.getFirst()))
                        found = PbsSemanticKind.BUILTIN_TYPE;
                    result.put((int) item.span().getStart(), found);
                    var localName = item.alias() == null ? item.name() : item.alias();
                    if (importCounts.getOrDefault(localName, 0) == 1) {
                        selected.put(localName, List.copyOf(declarations));
                        selectedKinds.put(localName, found);
                    } else if (signatureHelp) {
                        switch (found) {
                            case STRUCT, CONTRACT, BUILTIN_TYPE, SERVICE, ERROR, ENUM ->
                                    suppressedTypeImports.add(localName);
                            case FUNCTION -> suppressedFunctionImports.add(localName);
                            default -> {}
                        }
                    }
                }
            }
        }
        var siblingCounts = new HashMap<String, Integer>();
        var siblingSpans = new HashMap<String, List<Span>>();
        var siblingFunctions = new HashMap<String, Boolean>();
        var siblingKinds = new HashMap<String, PbsSemanticKind>();
        var ambiguousDependencies = new HashSet<String>();
        for (var unit : units) {
            check.run();
            if (snapshot.document().moduleProject() == null
                    || !unit.coordinates().project().equals(moduleOwner(snapshot.document()))
                    || !unit.coordinates()
                            .pathSegments()
                            .asList()
                            .equals(snapshot.document().modulePath())) continue;
            var validator = new PbsModuleVisibilityValidator();
            Set<Span> admitted;
            if (highlight || signatureHelp) {
                var presentation =
                        validator.confirmedSiblingDeclarations(unit, new NameTable(), check);
                admitted = presentation.admitted();
                presentation
                        .ambiguous()
                        .forEach(name -> {
                            selected.remove(name);
                            selectedKinds.remove(name);
                        });
            } else {
                admitted = validator.siblingDeclarations(unit, new NameTable(), check);
            }
            check.run();
            for (var file : unit.sourceFiles()) {
                if (snapshot.document().path().equals(paths.get(file.fileId()))) continue;
                for (var declaration : file.ast().topDecls()) {
                    check.run();
                    if (!admitted.contains(declaration.span())) continue;
                    String name = null;
                    PbsSemanticKind semantic = null;
                    if (declaration instanceof PbsAst.StructDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.STRUCT;
                    }
                    if (declaration instanceof PbsAst.RomDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.STRUCT;
                    }
                    if (declaration instanceof PbsAst.FunctionDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.FUNCTION;
                    }
                    if (declaration instanceof PbsAst.ContractDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.CONTRACT;
                    }
                    if (declaration instanceof PbsAst.HostDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.HOST;
                    }
                    if (declaration instanceof PbsAst.ServiceDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.SERVICE;
                    }
                    if (declaration instanceof PbsAst.ErrorDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.ERROR;
                    }
                    if (declaration instanceof PbsAst.EnumDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.ENUM;
                    }
                    if (declaration instanceof PbsAst.GlobalDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.GLOBAL;
                    }
                    if (declaration instanceof PbsAst.ConstDecl d) {
                        name = d.name();
                        semantic = PbsSemanticKind.CONST;
                    }
                    if (name != null) {
                        siblingCounts.merge(name, 1, Integer::sum);
                        siblingSpans
                                .computeIfAbsent(name, ignored -> new ArrayList<>())
                                .add(declaration.span());
                        siblingFunctions.merge(
                                name, declaration instanceof PbsAst.FunctionDecl, (a, b) -> a && b);
                        siblingKinds.put(name, semantic);
                    }
                }
            }
        }
        for (var entry : siblingCounts.entrySet()) {
            check.run();
            var name = entry.getKey();
            if ((entry.getValue() != 1 && !siblingFunctions.getOrDefault(name, false))
                    || importCounts.containsKey(name)) {
                selected.remove(name);
                selectedKinds.remove(name);
            } else {
                selected.put(name, siblingSpans.get(name));
                selectedKinds.put(name, siblingKinds.get(name));
            }
        }
        if (selected.isEmpty()) {
            capture.accept(
                    new PbsDeclarationContext(
                            List.of(),
                            new PbsSourceBindings(
                                    Map.of(), suppressedTypeImports, suppressedFunctionImports),
                            Map.copyOf(paths),
                            Map.of(),
                            Map.copyOf(exports),
                            moduleIndex.incomplete));
            return result;
        }
        var dependencies = moduleIndex.dependencies(check);
        var indexes = dependencies.indexes();
        var owners = dependencies.owners();
        var roots = new HashSet<Span>();
        selected.values().forEach(roots::addAll);
        var dependencySpans = new HashMap<String, Span>();
        var dependencyDeclarations = new HashMap<Span, PbsAst.TopDecl>();
        var dependencyBindings = new HashMap<String, PbsAst.TopDecl>();
        var ambiguousBindings = new HashSet<String>();
        for (var unit : units)
            for (var file : unit.sourceFiles())
                for (var root : file.ast().topDecls()) {
                    if (!roots.contains(root.span())) continue;
                    PbsTypeDependencies.visit(
                            root,
                            (owner, name) -> {
                                var index = indexes.get(owners.get(owner.span().getFileId()));
                                if (index == null) return List.of();
                                var candidates = index.get(name);
                                if (candidates != null && candidates.size() == 1) {
                                    var candidate = candidates.getFirst();
                                    if (!ambiguousBindings.contains(name)) {
                                        var previous =
                                                dependencyBindings.putIfAbsent(name, candidate);
                                        if (previous != null
                                                && !previous.span().equals(candidate.span())) {
                                            dependencyBindings.remove(name);
                                            ambiguousBindings.add(name);
                                        }
                                    }
                                }
                                return candidates != null && candidates.size() == 1
                                        ? candidates
                                        : List.of();
                            },
                            candidate -> {
                                dependencyDeclarations.put(candidate.span(), candidate);
                                if (!(candidate instanceof PbsAst.BuiltinTypeDecl builtin)
                                        || importCounts.containsKey(builtin.name())
                                        || ambiguousDependencies.contains(builtin.name())) return;
                                var previous =
                                        dependencySpans.putIfAbsent(builtin.name(), builtin.span());
                                if (previous != null && !previous.equals(builtin.span())) {
                                    dependencySpans.remove(builtin.name());
                                    ambiguousDependencies.add(builtin.name());
                                }
                            },
                            check);
                }
        var supplemental = new ArrayList<PbsAst.TopDecl>();
        supplemental.addAll(dependencyDeclarations.values());
        dependencyBindings.forEach((name, declaration) ->
                supplemental.add(
                        new PbsAst.TypeBindingDecl(name, declaration, declaration.span(), false)));
        for (var unit : units)
            for (var file : unit.sourceFiles())
                for (var declaration : file.ast().topDecls()) {
                    check.run();
                    if (roots.contains(declaration.span())) {
                        if (!dependencyDeclarations.containsKey(declaration.span()))
                            supplemental.add(declaration);
                        for (var entry : selected.entrySet()) {
                            check.run();
                            if (entry.getValue().contains(declaration.span())
                                    && importCounts.containsKey(entry.getKey()))
                                supplemental.add(
                                        new PbsAst.TypeBindingDecl(
                                                entry.getKey(),
                                                declaration,
                                                current.span(),
                                                false));
                        }
                    }
                }
        if (supplemental.isEmpty()) {
            capture.accept(
                    new PbsDeclarationContext(
                            List.of(),
                            new PbsSourceBindings(
                                    Map.of(), suppressedTypeImports, suppressedFunctionImports),
                            Map.copyOf(paths),
                            Map.copyOf(selected),
                            Map.copyOf(exports),
                            moduleIndex.incomplete));
            return result;
        }
        var sourceBindings = new HashMap<String, List<PbsAst.TopDecl>>();
        var declarationsBySpan = new HashMap<Span, PbsAst.TopDecl>();
        for (var unit : units)
            for (var file : unit.sourceFiles())
                for (var declaration : file.ast().topDecls()) {
                    check.run();
                    declarationsBySpan.put(declaration.span(), declaration);
                }
        for (var entry : selected.entrySet()) {
            check.run();
            for (var selectedSpan : entry.getValue()) {
                var declaration = declarationsBySpan.get(selectedSpan);
                if (declaration != null)
                    PbsSourceBindings.add(sourceBindings, entry.getKey(), declaration);
            }
        }
        capture.accept(
                new PbsDeclarationContext(
                        List.copyOf(supplemental),
                        new PbsSourceBindings(
                                sourceBindings, suppressedTypeImports, suppressedFunctionImports),
                        Map.copyOf(paths),
                        Map.copyOf(selected),
                        Map.copyOf(exports),
                        moduleIndex.incomplete));
        if (completion || signatureHelp || purpose == Purpose.HIERARCHY) return result;
        var members = new HashMap<Span, PbsSemanticKind>();
        var memberNames = new HashSet<String>();
        for (var declaration : supplemental) {
            check.run();
            if (declaration instanceof PbsAst.RomDecl rom) {
                var counts = new HashMap<String, Integer>();
                for (var field : rom.fields()) counts.merge(field.name(), 1, Integer::sum);
                for (var field : rom.fields())
                    if (counts.get(field.name()) == 1) {
                        members.put(field.span(), PbsSemanticKind.FIELD);
                        memberNames.add(field.name());
                    }
            }
            if (declaration instanceof PbsAst.StructDecl struct) {
                var counts = new HashMap<String, Integer>();
                for (var field : struct.fields()) counts.merge(field.name(), 1, Integer::sum);
                for (var method : struct.methods()) counts.merge(method.name(), 1, Integer::sum);
                for (var field : struct.fields())
                    if (counts.get(field.name()) == 1) {
                        members.put(field.span(), PbsSemanticKind.FIELD);
                        memberNames.add(field.name());
                    }
                for (var method : struct.methods())
                    if (counts.get(method.name()) == 1) {
                        members.put(method.span(), PbsSemanticKind.METHOD);
                        memberNames.add(method.name());
                    }
            }
            if (declaration instanceof PbsAst.ServiceDecl service) {
                var counts = new HashMap<String, Integer>();
                for (var method : service.methods()) counts.merge(method.name(), 1, Integer::sum);
                for (var constant : service.constants())
                    counts.merge(constant.name(), 1, Integer::sum);
                for (var method : service.methods())
                    if (counts.get(method.name()) == 1
                            && method.attributes().stream()
                                    .noneMatch(a -> a.name().equals("SdkPrivate"))) {
                        members.put(method.span(), PbsSemanticKind.METHOD);
                        memberNames.add(method.name());
                    }
                for (var constant : service.constants())
                    if (counts.get(constant.name()) == 1
                            && constant.attributes().stream()
                                    .noneMatch(a -> a.name().equals("SdkPrivate"))) {
                        members.put(constant.span(), PbsSemanticKind.CONST);
                        memberNames.add(constant.name());
                    }
            }
            if (declaration instanceof PbsAst.BuiltinTypeDecl builtin) {
                var counts = new HashMap<String, Integer>();
                for (var field : builtin.fields()) counts.merge(field.name(), 1, Integer::sum);
                for (var field : builtin.fields())
                    if (counts.get(field.name()) == 1
                            && field.attributes().stream()
                                    .noneMatch(a -> a.name().equals("SdkPrivate"))) {
                        members.put(field.span(), PbsSemanticKind.FIELD);
                        memberNames.add(field.name());
                    }
            }
            var signatures =
                    switch (declaration) {
                        case PbsAst.HostDecl host -> host.signatures();
                        case PbsAst.ContractDecl contract -> contract.signatures();
                        case PbsAst.BuiltinTypeDecl builtin -> builtin.signatures();
                        default -> ReadOnlyList.<PbsAst.FunctionSignature>empty();
                    };
            var counts = new HashMap<String, Integer>();
            for (var signature : signatures) counts.merge(signature.name(), 1, Integer::sum);
            for (var signature : signatures)
                if (counts.get(signature.name()) == 1
                        && signature.attributes().stream()
                                .noneMatch(a -> a.name().equals("SdkPrivate"))) {
                    members.put(signature.span(), PbsSemanticKind.METHOD);
                    memberNames.add(signature.name());
                }
        }
        check.run();
        var hover =
                new PbsEditorialSupportService()
                        .hoverResolver(
                                snapshot.document().text(),
                                current,
                                ReadOnlyList.wrap(supplemental),
                                FESurfaceContext.empty(),
                                check,
                                new PbsSourceBindings(sourceBindings));
        check.run();
        var tokens =
                PbsLexer.lex(
                        snapshot.document().text(),
                        FileId.none(),
                        DiagnosticSink.empty(),
                        Integer.MAX_VALUE,
                        check);
        for (var token : tokens) {
            check.run();
            if (token.kind() != PbsTokenKind.IDENTIFIER
                    || (!selected.containsKey(token.lexeme())
                            && !memberNames.contains(token.lexeme()))) continue;
            boolean inImport = false;
            for (var imp : current.imports())
                if (imp.span().contains(token.start())) {
                    inImport = true;
                    break;
                }
            if (inImport) continue;
            var resolved = hover.apply(token.start());
            if (resolved.isPresent()) {
                var span = resolved.get().declarationSpan();
                if (span != null && selected.getOrDefault(token.lexeme(), List.of()).contains(span))
                    result.put(token.start(), selectedKinds.get(token.lexeme()));
                else if (span != null && members.containsKey(span))
                    result.put(token.start(), members.get(span));
            }
        }
        return result;
    }

    static boolean ambiguous(
            List<String> module,
            String name,
            Map<List<String>, Map<String, List<String>>> bindings,
            Map<List<String>, Set<String>> conflicts,
            Set<List<String>> visited,
            Runnable check) {
        check.run();
        var identity = new ArrayList<>(module);
        identity.add(name);
        if (!visited.add(identity)) return false;
        if (conflicts.getOrDefault(module, Set.of()).contains(name)) return true;
        var target = bindings.getOrDefault(module, Map.of()).get(name);
        if (target == null) return false;
        return ambiguous(
                target.subList(0, target.size() - 1),
                target.getLast(),
                bindings,
                conflicts,
                visited,
                check);
    }

    static PbsSemanticKind kind(PbsAst.BarrelItem item) {
        return switch (item) {
            case PbsAst.BarrelFunctionItem ignored -> PbsSemanticKind.FUNCTION;
            case PbsAst.BarrelStructItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelRomItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelContractItem ignored -> PbsSemanticKind.CONTRACT;
            case PbsAst.BarrelHostItem ignored -> PbsSemanticKind.HOST;
            case PbsAst.BarrelErrorItem ignored -> PbsSemanticKind.ERROR;
            case PbsAst.BarrelEnumItem ignored -> PbsSemanticKind.ENUM;
            case PbsAst.BarrelServiceItem ignored -> PbsSemanticKind.SERVICE;
            case PbsAst.BarrelGlobalItem ignored -> PbsSemanticKind.GLOBAL;
            case PbsAst.BarrelConstItem ignored -> PbsSemanticKind.CONST;
            default -> null;
        };
    }
}
