package p.studio.compiler.services;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsReservedMetadataExtractor;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticsValidator;
import p.studio.compiler.pbs.stdlib.InterfaceModuleLoader;
import p.studio.compiler.pbs.stdlib.ResourceStdlibEnvironmentResolver;
import p.studio.compiler.pbs.stdlib.StdlibEnvironmentResolver;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

@Slf4j
public class PbsFrontendPhaseService implements FrontendPhaseService {
    private final PbsFrontendCompiler frontendCompiler;
    private final PbsModuleAssemblyService moduleAssemblyService;
    private final PbsImportedSemanticContextService importedSemanticContextService;
    private final PbsProjectLifecycleSemanticsValidator projectLifecycleSemanticsValidator =
            new PbsProjectLifecycleSemanticsValidator();

    public PbsFrontendPhaseService() {
        this(new ResourceStdlibEnvironmentResolver(), new InterfaceModuleLoader());
    }

    PbsFrontendPhaseService(
            final StdlibEnvironmentResolver stdlibEnvironmentResolver,
            final InterfaceModuleLoader interfaceModuleLoader) {
        final var reservedMetadataExtractor = new PbsReservedMetadataExtractor();
        final var moduleVisibilityValidator =
                new p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator();
        this.frontendCompiler = new PbsFrontendCompiler();
        this.importedSemanticContextService =
                new PbsImportedSemanticContextService(reservedMetadataExtractor, frontendCompiler);
        this.moduleAssemblyService =
                new PbsModuleAssemblyService(
                        stdlibEnvironmentResolver,
                        interfaceModuleLoader,
                        moduleVisibilityValidator,
                        importedSemanticContextService);
    }

    ReadOnlyList<PbsParsedSourceFile> composeMixins(
            ReadOnlyList<PbsParsedSourceFile> files,
            Map<FileId, PbsImportedSemanticContext> contexts,
            p.studio.compiler.source.tables.ModuleTable modules,
            DiagnosticSink diagnostics,
            boolean editorial) {
        if (files.stream().noneMatch(f -> PbsMixins.needed(f.ast()))) return files;
        var mixins = mixins(files, contexts, modules, diagnostics);
        var composed = editorial ? mixins.editorialFiles() : mixins.prepare();
        return ReadOnlyList.wrap(
                files.stream()
                        .map(f ->
                                new PbsParsedSourceFile(
                                        f.fileId(),
                                        composed.get(f.fileId()),
                                        f.moduleId(),
                                        f.sourceKind()))
                        .toList());
    }

    static PbsMixins mixins(
            ReadOnlyList<PbsParsedSourceFile> files,
            Map<FileId, PbsImportedSemanticContext> contexts,
            p.studio.compiler.source.tables.ModuleTable modules,
            DiagnosticSink diagnostics) {
        var sources =
                files.stream()
                        .map(f -> {
                            var module = modules.get(f.moduleId());
                            boolean core =
                                    f.sourceKind() == SourceKind.SDK_INTERFACE
                                            && "core".equals(module.project());
                            boolean behaviour =
                                    core
                                            && module.pathSegments()
                                                    .asList()
                                                    .equals(List.of("scene", "arena"));
                            boolean behaviourUI =
                                    core
                                            && module.pathSegments()
                                                    .asList()
                                                    .equals(List.of("scene", "ui"));
                            return new PbsMixins.Source(
                                    f.ast(),
                                    contexts.getOrDefault(
                                                    f.fileId(), PbsImportedSemanticContext.empty())
                                            .supplementalTopDecls(),
                                    module,
                                    core,
                                    behaviour,
                                    behaviourUI,
                                    contexts.getOrDefault(
                                                    f.fileId(), PbsImportedSemanticContext.empty())
                                            .bindings());
                        })
                        .toList();
        return new PbsMixins(sources, diagnostics);
    }

    @Override
    public IRBackend compile(
            final FrontendPhaseContext ctx,
            final DiagnosticSink diagnostics,
            final LogAggregator logs,
            final BuildingIssueSink issues) {
        final var nameTable = ctx.nameTable();
        final var feSurfaceContext = ctx.feSurfaceContext();
        final var assembly = moduleAssemblyService.assemble(ctx, nameTable, diagnostics, issues);
        final var publicExports =
                PbsPublicExports.capture(
                        assembly.modules(), assembly.moduleTable(), nameTable, () -> {});
        final var sourceContexts =
                importedSemanticContextService.build(
                        assembly.parsedSourceFiles(),
                        assembly.moduleTable(),
                        assembly.siblingDeclarationsByModule(),
                        publicExports,
                        () -> {});
        final var failedModuleIds = assembly.mutableFailedModuleIds();
        for (var source : assembly.parsedSourceFiles()) {
            var sourceContext = sourceContexts.get(source.fileId());
            var before = diagnostics.errorCount();
            if (sourceContext != null)
                p.studio.compiler.pbs.semantics.PbsSourceNominalVisibility.validate(
                        source.ast(), sourceContext.supplementalTopDecls(), diagnostics, () -> {});
            if (diagnostics.errorCount() > before) failedModuleIds.add(source.moduleId());
        }
        final var composed =
                composeMixins(
                        assembly.parsedSourceFiles(),
                        sourceContexts,
                        assembly.moduleTable(),
                        diagnostics,
                        false);
        var composedContexts =
                composed == assembly.parsedSourceFiles()
                        ? sourceContexts
                        : importedSemanticContextService.build(
                                composed,
                                assembly.moduleTable(),
                                assembly.siblingDeclarationsByModule(),
                                publicExports,
                                () -> {});
        final var parsedSourceFiles =
                new PbsGenericProgramService()
                        .prepare(
                                composed,
                                composedContexts,
                                assembly.moduleTable(),
                                diagnostics,
                                feSurfaceContext);
        final var importedSemanticContexts =
                importedSemanticContextService.build(
                        parsedSourceFiles,
                        assembly.moduleTable(),
                        assembly.siblingDeclarationsByModule(),
                        publicExports,
                        () -> {});
        projectLifecycleSemanticsValidator.validate(parsedSourceFiles.asList(), diagnostics, ctx);
        final var moduleDependencyGraph = assembly.moduleDependencyGraph();
        final var canonicalModulePool = assembly.canonicalModulePool();

        final var compiledSourceFiles = new ArrayList<CompiledSourceFile>(parsedSourceFiles.size());
        final var importedGlobalsByFile =
                new HashMap<FileId, ReadOnlyList<PbsFrontendCompiler.ImportedGlobalSurface>>();
        for (final var parsedSource : parsedSourceFiles) {
            final var blockedModuleIds =
                    blockedModulesByDependency(failedModuleIds, moduleDependencyGraph);
            if (blockedModuleIds.contains(parsedSource.moduleId())) {
                continue;
            }
            final var importedSemanticContext =
                    importedSemanticContexts.getOrDefault(
                            parsedSource.fileId(), PbsImportedSemanticContext.empty());
            final var compileErrorBaseline = diagnostics.errorCount();
            final var irBackendFile =
                    frontendCompiler.compileParsedFile(
                            parsedSource.fileId(),
                            parsedSource.ast(),
                            diagnostics,
                            parsedSource.sourceKind(),
                            parsedSource.moduleId(),
                            canonicalModulePool,
                            ctx.hostAdmissionContext(),
                            feSurfaceContext,
                            nameTable,
                            importedSemanticContext.supplementalTopDecls(),
                            importedSemanticContext.importedCallables(),
                            importedSemanticContext.importedGlobals(),
                            importedSemanticContext.importedReservedMetadata(),
                            assembly.globalVisibilityByModule()
                                    .getOrDefault(parsedSource.moduleId(), Map.of()),
                            sourceContexts
                                    .getOrDefault(parsedSource.fileId(), importedSemanticContext)
                                    .bindings());
            if (diagnostics.errorCount() > compileErrorBaseline) {
                failedModuleIds.add(parsedSource.moduleId());
            }
            compiledSourceFiles.add(new CompiledSourceFile(parsedSource.moduleId(), irBackendFile));
            importedGlobalsByFile.put(
                    parsedSource.fileId(), importedSemanticContext.importedGlobals());
        }

        final var irBackend =
                mergeCompiledSources(
                        compiledSourceFiles,
                        failedModuleIds,
                        moduleDependencyGraph,
                        importedGlobalsByFile);
        logs.using(log).debug("PBS frontend lowered to IR BE:\n%s".formatted(irBackend));
        return irBackend;
    }

    public static Map<FileId, ReadOnlyList<p.studio.compiler.pbs.ast.PbsAst.TopDecl>>
            importedSupplementalTopDeclsByFile(
                    final FrontendPhaseContext ctx,
                    final DiagnosticSink diagnostics,
                    final BuildingIssueSink issues) {
        return semanticReadSurface(ctx, diagnostics, issues).supplementalTopDeclsByFile();
    }

    public static Map<FileId, ReadOnlyList<PbsInlineHintSurface>> inlineHintsByFile(
            final FrontendPhaseContext ctx,
            final DiagnosticSink diagnostics,
            final BuildingIssueSink issues) {
        return semanticReadSurface(ctx, diagnostics, issues).inlineHintsByFile();
    }

    public static PbsSemanticReadSurface semanticReadSurface(
            final FrontendPhaseContext ctx,
            final DiagnosticSink diagnostics,
            final BuildingIssueSink issues) {
        return semanticReadSurface(ctx, diagnostics, issues, Optional.empty());
    }

    public static PbsSemanticReadSurface semanticReadSurface(
            final FrontendPhaseContext ctx,
            final DiagnosticSink diagnostics,
            final BuildingIssueSink issues,
            final Optional<PbsModuleVisibilityValidator.ModuleCoordinates> requestedModule) {
        final var service = new PbsFrontendPhaseService();
        final var assembly =
                service.moduleAssemblyService.assemble(
                        ctx, ctx.nameTable(), diagnostics, issues, requestedModule);
        final var publicExports =
                PbsPublicExports.capture(
                        assembly.modules(), assembly.moduleTable(), ctx.nameTable(), () -> {});
        final var importedSemanticContexts =
                service.importedSemanticContextService.build(
                        assembly.parsedSourceFiles(),
                        assembly.moduleTable(),
                        assembly.siblingDeclarationsByModule(),
                        publicExports,
                        () -> {});
        for (var source : assembly.parsedSourceFiles()) {
            var sourceContext = importedSemanticContexts.get(source.fileId());
            if (sourceContext != null)
                p.studio.compiler.pbs.semantics.PbsSourceNominalVisibility.validate(
                        source.ast(), sourceContext.supplementalTopDecls(), diagnostics, () -> {});
        }
        final var composed =
                service.composeMixins(
                        assembly.parsedSourceFiles(),
                        importedSemanticContexts,
                        assembly.moduleTable(),
                        diagnostics,
                        false);
        var composedContexts =
                composed == assembly.parsedSourceFiles()
                        ? importedSemanticContexts
                        : service.importedSemanticContextService.build(
                                composed,
                                assembly.moduleTable(),
                                assembly.siblingDeclarationsByModule(),
                                publicExports,
                                () -> {});
        final var semanticFiles =
                new PbsGenericProgramService()
                        .prepare(
                                composed,
                                composedContexts,
                                assembly.moduleTable(),
                                diagnostics,
                                ctx.feSurfaceContext());
        final var semanticContexts =
                service.importedSemanticContextService.build(
                        semanticFiles,
                        assembly.moduleTable(),
                        assembly.siblingDeclarationsByModule(),
                        publicExports,
                        () -> {});
        final var semanticAstByFile = new HashMap<FileId, p.studio.compiler.pbs.ast.PbsAst.File>();
        semanticFiles.forEach(f -> semanticAstByFile.put(f.fileId(), f.ast()));
        final var flowSemanticsValidator = new PbsFlowSemanticsValidator();
        final Map<FileId, p.studio.compiler.pbs.ast.PbsAst.File> astByFile = new LinkedHashMap<>();
        final Map<FileId, ReadOnlyList<p.studio.compiler.pbs.ast.PbsAst.TopDecl>>
                supplementalTopDeclsByFile = new LinkedHashMap<>();
        final Map<FileId, ReadOnlyList<PbsInlineHintSurface>> inlineHintsByFile =
                new LinkedHashMap<>();
        final Map<FileId, SourceKind> sourceKindByFile = new LinkedHashMap<>();
        final Map<FileId, Path> ownerRootByFile = new LinkedHashMap<>();
        var editorialFiles =
                service.composeMixins(
                        assembly.parsedSourceFiles(),
                        importedSemanticContexts,
                        assembly.moduleTable(),
                        DiagnosticSink.empty(),
                        true);
        var editorialContexts =
                editorialFiles == assembly.parsedSourceFiles()
                        ? importedSemanticContexts
                        : service.importedSemanticContextService.build(
                                editorialFiles,
                                assembly.moduleTable(),
                                assembly.siblingDeclarationsByModule(),
                                publicExports,
                                () -> {});
        for (final var entry : editorialContexts.entrySet()) {
            supplementalTopDeclsByFile.put(entry.getKey(), entry.getValue().supplementalTopDecls());
        }
        for (final var parsedSourceFile : editorialFiles) {
            astByFile.put(parsedSourceFile.fileId(), parsedSourceFile.ast());
            final var sourceHandle = ctx.fileTable.get(parsedSourceFile.fileId());
            if (sourceHandle != null && parsedSourceFile.sourceKind() != SourceKind.SDK_INTERFACE) {
                ownerRootByFile.put(
                        parsedSourceFile.fileId(),
                        ctx.projectTable.get(sourceHandle.getProjectId()).getRootPath());
            }
            sourceKindByFile.put(
                    parsedSourceFile.fileId(),
                    parsedSourceFile.sourceKind() == null
                            ? SourceKind.PROJECT
                            : parsedSourceFile.sourceKind());
            final var importedSemanticContext =
                    importedSemanticContexts.getOrDefault(
                            parsedSourceFile.fileId(), PbsImportedSemanticContext.empty());
            final var inlineHints =
                    flowSemanticsValidator.collectInlineHints(
                            semanticAstByFile.get(parsedSourceFile.fileId()),
                            semanticContexts
                                    .getOrDefault(
                                            parsedSourceFile.fileId(),
                                            PbsImportedSemanticContext.empty())
                                    .supplementalTopDecls(),
                            ctx.feSurfaceContext(),
                            diagnostics);
            if (!inlineHints.isEmpty()) {
                inlineHintsByFile.put(parsedSourceFile.fileId(), inlineHints);
            }
        }
        final var barrels = barrelDocuments(ctx, assembly);
        for (final var file : barrels.keySet()) {
            final var handle = ctx.fileTable.get(file);
            if (handle.getRelativePath().startsWith(Path.of("@stdlib"))) {
                sourceKindByFile.put(file, SourceKind.SDK_INTERFACE);
                continue;
            }
            final var owner = ctx.projectTable.get(handle.getProjectId());
            if (owner != null) {
                ownerRootByFile.put(file, owner.getRootPath());
                sourceKindByFile.put(file, owner.getSourceKind());
            }
        }
        final Map<ModuleReference, Path> physicalModuleFiles = physicalModuleFiles(ctx, assembly);
        return new PbsSemanticReadSurface(
                Map.copyOf(astByFile),
                barrels,
                Map.copyOf(supplementalTopDeclsByFile),
                Map.copyOf(inlineHintsByFile),
                Map.copyOf(sourceKindByFile),
                Map.copyOf(ownerRootByFile),
                physicalModuleFiles,
                moduleCompletionLabels(ctx, physicalModuleFiles));
    }

    private static Map<FileId, BarrelDocument> barrelDocuments(
            FrontendPhaseContext ctx, PbsModuleAssembly assembly) {
        final var documents = new HashMap<FileId, BarrelDocument>();
        final var bindings =
                new PbsModuleVisibilityValidator()
                        .boundBarrelDeclarations(assembly.modules(), ctx.nameTable());
        for (final var module : assembly.modules()) {
            if (module.barrelFiles().isEmpty()) continue;
            final var label =
                    moduleLabel(
                            module.coordinates().project(), module.coordinates().pathSegments());
            for (final var barrel : module.barrelFiles()) {
                final var symbols = new HashMap<PbsAst.BarrelItem, Span>();
                for (final var item : barrel.ast().items()) {
                    final var span = bindings.get(item);
                    if (span != null) symbols.put(item, span);
                }
                documents.put(
                        barrel.fileId(),
                        new BarrelDocument(barrel.ast(), label, Map.copyOf(symbols)));
            }
        }
        return Map.copyOf(documents);
    }

    private static Map<ModuleReference, Path> physicalModuleFiles(
            final FrontendPhaseContext ctx, final PbsModuleAssembly assembly) {
        final Map<ModuleReference, Path> files = new LinkedHashMap<>();
        if (ctx == null
                || ctx.fileTable == null
                || assembly == null
                || assembly.parsedSourceFiles() == null) {
            return Map.of();
        }
        for (final PbsParsedSourceFile parsed : assembly.parsedSourceFiles()) {
            if (parsed.fileId() == null
                    || parsed.fileId().isNone()
                    || parsed.moduleId() == null
                    || parsed.moduleId().isNone()) {
                continue;
            }
            final var handle = ctx.fileTable.get(parsed.fileId());
            if (handle == null || handle.getCanonPath() == null) {
                continue;
            }
            final Path path = handle.getCanonPath().toAbsolutePath().normalize();
            if (!Files.isRegularFile(path)) {
                continue;
            }
            final ModuleReference reference = assembly.moduleTable().get(parsed.moduleId());
            if (reference == null) {
                continue;
            }
            files.merge(
                    reference,
                    path,
                    (left, right) ->
                            left.toString().compareTo(right.toString()) <= 0 ? left : right);
        }
        return Map.copyOf(files);
    }

    private static List<String> moduleCompletionLabels(
            final FrontendPhaseContext ctx, final Map<ModuleReference, Path> physicalModuleFiles) {
        final var labels = new java.util.TreeSet<String>();
        for (final ModuleReference reference : physicalModuleFiles.keySet()) {
            labels.add(moduleLabel(reference.project(), reference.pathSegments()));
        }
        if (ctx != null) {
            final var environment =
                    new ResourceStdlibEnvironmentResolver()
                            .resolve(ctx.stdlibVersion(), ctx.target());
            for (final var module : environment.modules()) {
                labels.add(moduleLabel(module.project(), module.pathSegments()));
            }
        }
        return List.copyOf(labels);
    }

    private static String moduleLabel(
            final String project, final ReadOnlyList<String> pathSegments) {
        if (project == null || project.isBlank()) {
            return "";
        }
        if (pathSegments == null || pathSegments.isEmpty()) {
            return "@" + p.studio.compiler.pbs.PbsSourceNames.project(project);
        }
        return "@"
                + p.studio.compiler.pbs.PbsSourceNames.project(project)
                + ":"
                + String.join("/", pathSegments.asList());
    }

    public record PbsSemanticReadSurface(
            Map<FileId, p.studio.compiler.pbs.ast.PbsAst.File> astByFile,
            Map<FileId, BarrelDocument> barrelsByFile,
            Map<FileId, ReadOnlyList<p.studio.compiler.pbs.ast.PbsAst.TopDecl>>
                    supplementalTopDeclsByFile,
            Map<FileId, ReadOnlyList<PbsInlineHintSurface>> inlineHintsByFile,
            Map<FileId, SourceKind> sourceKindByFile,
            Map<FileId, Path> ownerRootByFile,
            Map<ModuleReference, Path> physicalModuleFileByReference,
            List<String> moduleCompletionLabels) {}

    public record BarrelDocument(
            PbsAst.BarrelFile ast, String module, Map<PbsAst.BarrelItem, Span> declarations) {
        public Set<PbsAst.BarrelItem> boundSymbols() {
            return declarations.keySet();
        }
    }

    private IRBackend mergeCompiledSources(
            final ArrayList<CompiledSourceFile> compiledSourceFiles,
            final Set<ModuleId> failedModuleIds,
            final Map<ModuleId, ReadOnlyList<ModuleId>> moduleDependencyGraph,
            final Map<FileId, ReadOnlyList<PbsFrontendCompiler.ImportedGlobalSurface>>
                    importedGlobalsByFile) {
        final var irBackendAggregator = IRBackend.aggregator();
        final var blockedModuleIds =
                blockedModulesByDependency(failedModuleIds, moduleDependencyGraph);

        for (final var compiledSource : compiledSourceFiles) {
            if (blockedModuleIds.contains(compiledSource.moduleId())) {
                continue;
            }
            irBackendAggregator.merge(compiledSource.irBackendFile());
        }
        irBackendAggregator.lifecycleModuleOrder(
                lifecycleModuleOrder(compiledSourceFiles, blockedModuleIds, moduleDependencyGraph));
        return PbsGlobalReferenceLinker.resolve(irBackendAggregator.emit(), importedGlobalsByFile);
    }

    private ReadOnlyList<ModuleId> lifecycleModuleOrder(
            final ArrayList<CompiledSourceFile> compiledSourceFiles,
            final Set<ModuleId> blockedModuleIds,
            final Map<ModuleId, ReadOnlyList<ModuleId>> dependenciesByModule) {
        final var availableModules = new LinkedHashSet<ModuleId>();
        for (final var compiledSource : compiledSourceFiles) {
            if (!blockedModuleIds.contains(compiledSource.moduleId())) {
                availableModules.add(compiledSource.moduleId());
            }
        }

        final var ordered = new ArrayList<ModuleId>(availableModules.size());
        final var visiting = new HashSet<ModuleId>();
        final var visited = new HashSet<ModuleId>();
        for (final var moduleId : availableModules) {
            appendDependenciesFirst(
                    moduleId, availableModules, dependenciesByModule, visiting, visited, ordered);
        }
        return ReadOnlyList.wrap(ordered);
    }

    private void appendDependenciesFirst(
            final ModuleId moduleId,
            final Set<ModuleId> availableModules,
            final Map<ModuleId, ReadOnlyList<ModuleId>> dependenciesByModule,
            final Set<ModuleId> visiting,
            final Set<ModuleId> visited,
            final ArrayList<ModuleId> ordered) {
        if (visited.contains(moduleId) || !availableModules.contains(moduleId)) {
            return;
        }
        if (!visiting.add(moduleId)) {
            return;
        }
        for (final var dependency :
                dependenciesByModule.getOrDefault(moduleId, ReadOnlyList.empty())) {
            appendDependenciesFirst(
                    dependency, availableModules, dependenciesByModule, visiting, visited, ordered);
        }
        visiting.remove(moduleId);
        if (visited.add(moduleId)) {
            ordered.add(moduleId);
        }
    }

    private Set<ModuleId> blockedModulesByDependency(
            final Set<ModuleId> failedModuleIds,
            final Map<ModuleId, ReadOnlyList<ModuleId>> dependenciesByModule) {
        final Map<ModuleId, Set<ModuleId>> dependentsByModule = new HashMap<>();
        for (final var entry : dependenciesByModule.entrySet()) {
            final var importer = entry.getKey();
            for (final var dependency : entry.getValue()) {
                dependentsByModule
                        .computeIfAbsent(dependency, ignored -> new HashSet<>())
                        .add(importer);
            }
        }

        final var blocked = new HashSet<ModuleId>(failedModuleIds);
        final var pending = new ArrayDeque<ModuleId>(failedModuleIds);
        while (!pending.isEmpty()) {
            final var failedOrBlocked = pending.removeFirst();
            final var dependents = dependentsByModule.getOrDefault(failedOrBlocked, Set.of());
            for (final var dependent : dependents) {
                if (!blocked.add(dependent)) {
                    continue;
                }
                pending.addLast(dependent);
            }
        }
        return blocked;
    }

    private record CompiledSourceFile(
            ModuleId moduleId, p.studio.compiler.models.IRBackendFile irBackendFile) {}
}
