package p.studio.compiler.services;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.Collections;
import java.util.function.Function;
import p.studio.AppMode;
import p.studio.compiler.PbsDefinitions;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.IRGlobalVisibility;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.models.ProjectOrganization.Association;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.models.ProjectOrganization.Participation;
import p.studio.compiler.models.ProjectOrganization.SourceRole;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.linking.PbsLinkErrors;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.stdlib.InterfaceModuleLoader;
import p.studio.compiler.pbs.stdlib.StdlibEnvironmentResolver;
import p.studio.compiler.pbs.stdlib.StdlibModuleSource;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticPhase;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.ModuleTable;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsModuleAssemblyService {
    private final StdlibEnvironmentResolver stdlibEnvironmentResolver;
    private final InterfaceModuleLoader interfaceModuleLoader;
    private final PbsModuleVisibilityValidator moduleVisibilityValidator;

    private final PbsImportedSemanticContextService semanticContexts;

    PbsModuleAssemblyService(
            final StdlibEnvironmentResolver stdlibEnvironmentResolver,
            final InterfaceModuleLoader interfaceModuleLoader,
            final PbsModuleVisibilityValidator moduleVisibilityValidator,
            PbsImportedSemanticContextService semanticContexts) {
        this.semanticContexts = semanticContexts;
        this.stdlibEnvironmentResolver = stdlibEnvironmentResolver;
        this.interfaceModuleLoader = interfaceModuleLoader;
        this.moduleVisibilityValidator = moduleVisibilityValidator;
    }

    PbsModuleAssembly assemble(
            final FrontendPhaseContext ctx,
            final NameTable nameTable,
            final DiagnosticSink diagnostics,
            final BuildingIssueSink issues) {
        return assemble(ctx, nameTable, diagnostics, issues, Optional.empty());
    }

    PbsModuleAssembly assemble(
            final FrontendPhaseContext ctx,
            final NameTable nameTable,
            final DiagnosticSink diagnostics,
            final BuildingIssueSink issues,
            final Optional<PbsModuleVisibilityValidator.ModuleCoordinates> requestedModule) {
        if (!(ctx.fileTable instanceof FileTable writableFileTable)) {
            throw new IllegalStateException(
                    "PBS frontend requires writable FileTable for synthetic stdlib sources");
        }

        final var parsedSourceFiles = new ArrayList<PbsParsedSourceFile>();
        final Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit>
                modulesByCoordinates = new LinkedHashMap<>();
        final var moduleTable = new ModuleTable();
        final var moduleIdByFile = new HashMap<FileId, ModuleId>();
        final var failedModuleIds = new HashSet<ModuleId>();
        final var projectIdByName = new HashMap<String, ProjectId>();
        final var defaultSyntheticOwnerProjectId =
                ctx.stack.reverseTopologicalOrder.isEmpty()
                        ? null
                        : ctx.stack.reverseTopologicalOrder.getFirst();

        for (final var projectId : ctx.stack.reverseTopologicalOrder) {
            final var projectDescriptor = ctx.projectTable.get(projectId);
            final var projectSourceKind = ctx.sourceKind(projectId);
            final var sources = new LinkedHashMap<FileId, SourceHandle>();
            for (final var fileId : ctx.fileTable.getFiles(projectId)) {
                final var source = ctx.fileTable.get(fileId);
                if (source.getProvenance() == SourceHandle.Provenance.SOURCE) {
                    sources.put(fileId, source);
                }
            }
            projectIdByName.putIfAbsent(projectDescriptor.getName(), projectId);
            consumeProjectSources(
                    projectDescriptor,
                    projectSourceKind,
                    sources,
                    SourceHandle::readUtf8,
                    diagnostics,
                    issues,
                    modulesByCoordinates,
                    moduleTable,
                    moduleIdByFile,
                    failedModuleIds,
                    parsedSourceFiles);
        }

        if (ctx.feSurfaceContext().scenePlay() != null) {
            boolean customFrame =
                    parsedSourceFiles.stream()
                            .flatMap(file -> file.ast().topDecls().stream())
                            .anyMatch(decl ->
                                    decl instanceof PbsAst.FunctionDecl fn
                                            && fn.lifecycleMarker()
                                                    == PbsAst.LifecycleMarker.FRAME);
            var owner = ctx.stack.reverseTopologicalOrder.getFirst();
            var descriptor = ctx.projectTable.get(owner);
            String source =
                    customFrame
                            ? "import { ScenePlayDef } from @core:scene;\n"
                            : PbsScenePlayBootstrap.generate(
                                    ctx.feSurfaceContext().experimentalNativeScene());
            var relative = Path.of("@generated/play/bootstrap.pbs");
            byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
            var handle =
                    new SourceHandle(
                            owner,
                            relative,
                            descriptor.getRootPath().resolve(relative),
                            bytes.length,
                            0,
                            ignored -> () -> bytes,
                            SourceHandle.Provenance.GENERATED);
            var fileId = writableFileTable.register(handle);
            handle.readBytes().orElseThrow();
            var barrelPath = relative.resolveSibling("mod.barrel");
            var barrel =
                    new SourceHandle(
                            owner,
                            barrelPath,
                            descriptor.getRootPath().resolve(barrelPath),
                            0,
                            0,
                            ignored -> () -> new byte[0],
                            SourceHandle.Provenance.GENERATED);
            var barrelId = writableFileTable.register(barrel);
            barrel.readBytes().orElseThrow();
            final var generated = new LinkedHashMap<FileId, SourceHandle>();
            generated.put(barrelId, barrel);
            generated.put(fileId, handle);
            consumeProjectSources(
                    descriptor,
                    SourceKind.PROJECT,
                    generated,
                    SourceHandle::observedText,
                    diagnostics,
                    issues,
                    modulesByCoordinates,
                    moduleTable,
                    moduleIdByFile,
                    failedModuleIds,
                    parsedSourceFiles);
        }

        loadAnimationModules(
                ctx,
                writableFileTable,
                projectIdByName,
                modulesByCoordinates,
                parsedSourceFiles,
                moduleIdByFile,
                moduleTable,
                failedModuleIds,
                diagnostics);

        loadReservedStdlibModules(
                modulesByCoordinates,
                parsedSourceFiles,
                moduleIdByFile,
                moduleTable,
                writableFileTable,
                projectIdByName,
                defaultSyntheticOwnerProjectId,
                diagnostics,
                ctx.stdlibVersion(),
                ctx.target(),
                ctx.feSurfaceContext(),
                Optional.empty(),
                requestedModule);

        boolean live =
                parsedSourceFiles.stream()
                        .flatMap(f -> f.ast().imports().stream())
                        .anyMatch(i -> PbsSceneBindings.isModule(i.moduleRef()));
        if (live) {
            var siblings = new LinkedHashMap<ModuleId, Set<Span>>();
            modulesByCoordinates.forEach((key, unit) ->
                    siblings.put(
                            moduleId(moduleTable, key),
                            moduleVisibilityValidator.siblingDeclarations(
                                    new PbsModuleVisibilityValidator.ModuleUnit(
                                            key,
                                            ReadOnlyList.wrap(unit.sources),
                                            ReadOnlyList.wrap(unit.barrels)),
                                    nameTable)));
            var files = ReadOnlyList.wrap(parsedSourceFiles);
            var liveModules = new ArrayList<PbsModuleVisibilityValidator.ModuleUnit>();
            modulesByCoordinates.forEach((key, unit) ->
                    liveModules.add(
                            new PbsModuleVisibilityValidator.ModuleUnit(
                                    key,
                                    ReadOnlyList.wrap(unit.sources),
                                    ReadOnlyList.wrap(unit.barrels))));
            var exports =
                    PbsPublicExports.capture(
                            ReadOnlyList.wrap(liveModules), moduleTable, nameTable, () -> {});
            var scopes = semanticContexts.build(files, moduleTable, siblings, exports, () -> {});
            var mixins = PbsFrontendPhaseService.mixins(files, scopes, moduleTable, diagnostics);
            var bindings =
                    PbsSceneBindings.generate(
                            files, moduleTable, mixins, ctx.feSurfaceContext(), diagnostics);
            loadReservedStdlibModules(
                    modulesByCoordinates,
                    parsedSourceFiles,
                    moduleIdByFile,
                    moduleTable,
                    writableFileTable,
                    projectIdByName,
                    defaultSyntheticOwnerProjectId,
                    diagnostics,
                    ctx.stdlibVersion(),
                    ctx.target(),
                    ctx.feSurfaceContext(),
                    Optional.of(bindings),
                    Optional.empty());
        }

        final var modules =
                new ArrayList<PbsModuleVisibilityValidator.ModuleUnit>(modulesByCoordinates.size());
        for (final var entry : modulesByCoordinates.entrySet()) {
            modules.add(
                    new PbsModuleVisibilityValidator.ModuleUnit(
                            entry.getKey(),
                            ReadOnlyList.wrap(entry.getValue().sources),
                            ReadOnlyList.wrap(entry.getValue().barrels)));
        }

        moduleVisibilityValidator.validate(ReadOnlyList.wrap(modules), nameTable, diagnostics);
        markModulesWithLinkingErrors(diagnostics, moduleIdByFile, failedModuleIds);

        var siblingDeclarations = new LinkedHashMap<ModuleId, Set<Span>>();
        for (var module : modules)
            siblingDeclarations.put(
                    moduleId(moduleTable, module.coordinates()),
                    moduleVisibilityValidator.siblingDeclarations(module, nameTable));
        return new PbsModuleAssembly(
                ReadOnlyList.wrap(parsedSourceFiles),
                buildModuleDependencyGraph(parsedSourceFiles, moduleTable),
                emitModulePool(moduleTable),
                failedModuleIds,
                moduleTable,
                collectGlobalVisibilityByModule(modulesByCoordinates, moduleTable),
                siblingDeclarations,
                ReadOnlyList.wrap(modules));
    }

    private Map<ModuleId, Map<String, IRGlobalVisibility>> collectGlobalVisibilityByModule(
            final Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit>
                    modulesByCoordinates,
            final ModuleTable moduleTable) {
        final var visibilityByModule =
                new LinkedHashMap<ModuleId, Map<String, IRGlobalVisibility>>();
        for (final var entry : modulesByCoordinates.entrySet()) {
            final var moduleId = moduleId(moduleTable, entry.getKey());
            final var visibilityByGlobal = new LinkedHashMap<String, IRGlobalVisibility>();
            for (final var barrelFile : entry.getValue().barrels) {
                for (final var item : barrelFile.ast().items()) {
                    if (!(item instanceof PbsAst.BarrelGlobalItem globalItem)) {
                        continue;
                    }
                    visibilityByGlobal.put(
                            globalItem.name(),
                            globalItem.visibility() == PbsAst.Visibility.PUB
                                    ? IRGlobalVisibility.PUBLIC
                                    : IRGlobalVisibility.MODULE);
                }
            }
            if (!visibilityByGlobal.isEmpty()) {
                visibilityByModule.put(moduleId, Map.copyOf(visibilityByGlobal));
            }
        }
        return Map.copyOf(visibilityByModule);
    }

    private void consumeProjectSources(
            final ProjectDescriptor project,
            final SourceKind sourceKind,
            final Map<FileId, SourceHandle> sources,
            final Function<SourceHandle, Optional<String>> readContent,
            final DiagnosticSink diagnostics,
            final BuildingIssueSink issues,
            final Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit>
                    modulesByCoordinates,
            final ModuleTable moduleTable,
            final Map<FileId, ModuleId> moduleIdByFile,
            final Set<ModuleId> failedModuleIds,
            final ArrayList<PbsParsedSourceFile> parsedSourceFiles) {
        final var inventory =
                ProjectOrganization.fromAdmittedSources(project, List.copyOf(sources.values()));
        final var organization =
                PbsDefinitions.PBS.getProjectPolicy().orElseThrow().describe(inventory, () -> {});
        final var units = new HashSet<ProjectOrganization.GroupKey>();
        for (final var group : organization.groups()) {
            if (group.kind() == ProjectOrganization.GroupKind.UNIT
                    && group.key().owner().equals(inventory.owner())) {
                units.add(group.key());
            }
        }
        final var placements = new HashMap<Participation, Association>();
        final var ambiguous = new HashSet<Participation>();
        for (final var placement : organization.associations()) {
            if (placements.putIfAbsent(placement.participation(), placement) != null) {
                ambiguous.add(placement.participation());
            }
        }
        for (final var entry : sources.entrySet()) {
            final var fileId = entry.getKey();
            final var source = entry.getValue();
            final var participation =
                    new Participation(
                            DocumentRef.forPath(source.getCanonPath()), project.getBuildTargetId());
            final var placement = placements.get(participation);
            if (placement == null
                    || ambiguous.contains(participation)
                    || !units.contains(placement.group())) {
                issues.report(builder ->
                        builder.error(true)
                                .code("PBS_PROJECT_ORGANIZATION_INVALID")
                                .message(
                                        "Expected one PBS module association for "
                                                + source.getCanonPath()));
                continue;
            }

            readContent
                    .apply(source)
                    .ifPresentOrElse(
                            utf8Content ->
                                    consumeSourceFile(
                                            placement,
                                            sourceKind,
                                            source,
                                            fileId,
                                            utf8Content,
                                            diagnostics,
                                            modulesByCoordinates,
                                            moduleTable,
                                            moduleIdByFile,
                                            failedModuleIds,
                                            parsedSourceFiles),
                            () ->
                                    issues.report(builder ->
                                            builder.error(true)
                                                    .message(
                                                            "Failed to read file content: %s"
                                                                    .formatted(
                                                                            source.toString()))));
        }
    }

    private void consumeSourceFile(
            final Association association,
            final SourceKind projectSourceKind,
            final SourceHandle sourceHandle,
            final FileId fileId,
            final String utf8Content,
            final DiagnosticSink diagnostics,
            final Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit>
                    modulesByCoordinates,
            final ModuleTable moduleTable,
            final Map<FileId, ModuleId> moduleIdByFile,
            final Set<ModuleId> failedModuleIds,
            final ArrayList<PbsParsedSourceFile> parsedSourceFiles) {
        final var group = association.group();
        final var coordinates =
                new PbsModuleVisibilityValidator.ModuleCoordinates(
                        group.owner().name(), ReadOnlyList.wrap(group.segments()));
        final var moduleId = moduleId(moduleTable, coordinates);
        final var moduleUnit =
                modulesByCoordinates.computeIfAbsent(
                        coordinates, ignored -> new MutableModuleUnit());

        switch (sourceHandle.getExtension()) {
            case "pbs" -> {
                moduleIdByFile.put(fileId, moduleId);
                final var parseErrorBaseline = diagnostics.errorCount();
                final var ast =
                        parseSourceFile(fileId, utf8Content, diagnostics, projectSourceKind);
                moduleUnit.sources.add(new PbsModuleVisibilityValidator.SourceFile(fileId, ast));
                parsedSourceFiles.add(
                        new PbsParsedSourceFile(fileId, ast, moduleId, projectSourceKind));
                if (diagnostics.errorCount() > parseErrorBaseline) {
                    failedModuleIds.add(moduleId);
                }
            }
            case "barrel" -> {
                moduleIdByFile.put(fileId, moduleId);
                if (association.role() == SourceRole.MODULE_SURFACE) {
                    final var parseErrorBaseline = diagnostics.errorCount();
                    final var barrelAst = parseBarrelFile(fileId, utf8Content, diagnostics);
                    moduleUnit.barrels.add(
                            new PbsModuleVisibilityValidator.BarrelFile(fileId, barrelAst));
                    if (diagnostics.errorCount() > parseErrorBaseline) {
                        failedModuleIds.add(moduleId);
                    }
                } else {
                    Diagnostics.error(
                            diagnostics,
                            PbsLinkErrors.E_LINK_INVALID_BARREL_FILENAME.name(),
                            "Only 'mod.barrel' is allowed as barrel filename",
                            new Span(
                                    fileId,
                                    0,
                                    utf8Content.getBytes(StandardCharsets.UTF_8).length));
                    failedModuleIds.add(moduleId);
                }
            }
            default -> {}
        }
    }

    private void loadAnimationModules(
            FrontendPhaseContext ctx,
            FileTable files,
            Map<String, ProjectId> owners,
            Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit> modules,
            ArrayList<PbsParsedSourceFile> parsed,
            Map<FileId, ModuleId> moduleByFile,
            ModuleTable table,
            Set<ModuleId> failed,
            DiagnosticSink diagnostics) {
        for (var entry : modules.entrySet()) {
            var path = entry.getKey().pathSegments();
            if (path.size() >= 2
                    && path.get(0).equals("generated")
                    && path.get(1).equals("animations")) {
                var span =
                        entry.getValue().sources.isEmpty()
                                ? Span.none()
                                : entry.getValue().sources.getFirst().ast().span();
                Diagnostics.error(
                        diagnostics,
                        "E_LINK_GENERATED_COLLISION",
                        "generated/animations is reserved for read-only animation projection",
                        span);
                failed.add(moduleId(table, entry.getKey()));
            }
        }
        for (var source : ctx.feSurfaceContext().animations()) {
            var owner = owners.get(source.projectName());
            if (owner == null) continue;
            var generated = PbsAnimationProjection.generate(source);
            var coordinates =
                    new PbsModuleVisibilityValidator.ModuleCoordinates(
                            source.projectName(),
                            ReadOnlyList.from("generated", "animations", generated.moduleName()));
            if (modules.containsKey(coordinates)) continue;
            var unit = new MutableModuleUnit();
            var module = moduleId(table, coordinates);
            byte[] utf8 = generated.source().getBytes(StandardCharsets.UTF_8);
            var file =
                    files.register(
                            new SourceHandle(
                                    owner,
                                    Path.of("@generated/animations")
                                            .resolve(generated.moduleName())
                                            .resolve("main.pbs"),
                                    generated.path(),
                                    utf8.length,
                                    0,
                                    ignored -> () -> utf8,
                                    SourceHandle.Provenance.GENERATED));
            files.get(file).readBytes().orElseThrow();
            var ast = parseSourceFile(file, generated.source(), diagnostics, SourceKind.PROJECT);
            unit.sources.add(new PbsModuleVisibilityValidator.SourceFile(file, ast));
            moduleByFile.put(file, module);
            parsed.add(new PbsParsedSourceFile(file, ast, module, SourceKind.PROJECT));
            byte[] barrel = generated.barrel().getBytes(StandardCharsets.UTF_8);
            var barrelId =
                    files.register(
                            new SourceHandle(
                                    owner,
                                    Path.of("@generated/animations")
                                            .resolve(generated.moduleName())
                                            .resolve("mod.barrel"),
                                    generated.path().resolveSibling("mod.barrel"),
                                    barrel.length,
                                    0,
                                    ignored -> () -> barrel,
                                    SourceHandle.Provenance.GENERATED));
            files.get(barrelId).readBytes().orElseThrow();
            unit.barrels.add(
                    new PbsModuleVisibilityValidator.BarrelFile(
                            barrelId, parseBarrelFile(barrelId, generated.barrel(), diagnostics)));
            moduleByFile.put(barrelId, module);
            modules.put(coordinates, unit);
        }
    }

    private void loadReservedStdlibModules(
            final Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit>
                    modulesByCoordinates,
            final ArrayList<PbsParsedSourceFile> parsedSourceFiles,
            final Map<FileId, ModuleId> moduleIdByFile,
            final ModuleTable moduleTable,
            final FileTable fileTable,
            final Map<String, ProjectId> projectIdByName,
            final ProjectId defaultSyntheticOwnerProjectId,
            final DiagnosticSink diagnostics,
            final int stdlibVersion,
            final AppMode target,
            final FESurfaceContext surface,
            Optional<StdlibModuleSource> bindings,
            final Optional<PbsModuleVisibilityValidator.ModuleCoordinates> requestedModule) {
        final var stdlibEnvironment = stdlibEnvironmentResolver.resolve(stdlibVersion, target);
        final var pending = new ArrayDeque<PbsModuleVisibilityValidator.ModuleCoordinates>();
        final var resolved = new HashSet<ModuleId>();

        enqueueReservedImportsFromKnownModules(modulesByCoordinates, pending);
        requestedModule.ifPresent(pending::addLast);
        while (!pending.isEmpty()) {
            final var moduleCoordinates = pending.removeFirst();
            final var moduleId = moduleId(moduleTable, moduleCoordinates);
            if (!resolved.add(moduleId)) {
                continue;
            }
            if (modulesByCoordinates.containsKey(moduleCoordinates)) {
                continue;
            }

            Optional<StdlibModuleSource> moduleSource;
            if (moduleCoordinates.project().equals("core")
                    && moduleCoordinates.pathSegments().equals(PbsSceneBankLoader.PATH)) {
                moduleSource = Optional.of(PbsSceneBankLoader.generate(surface));
            } else if (moduleCoordinates.project().equals("core")
                    && moduleCoordinates.pathSegments().equals(PbsSceneBindings.PATH)) {
                moduleSource = bindings;
            } else {
                moduleSource =
                        stdlibEnvironment.resolveModule(
                                moduleCoordinates.project(), moduleCoordinates.pathSegments());
            }
            if (moduleSource.isEmpty()) {
                continue;
            }

            final var syntheticOwnerProjectId =
                    projectIdByName.getOrDefault(
                            moduleCoordinates.project(), defaultSyntheticOwnerProjectId);
            if (syntheticOwnerProjectId == null) {
                continue;
            }
            final var loadedModule =
                    interfaceModuleLoader.load(
                            moduleSource.get(), syntheticOwnerProjectId, fileTable, diagnostics);
            final var moduleData = new MutableModuleUnit();
            moduleData.sources.addAll(loadedModule.sourceFiles().asList());
            moduleData.barrels.addAll(loadedModule.barrelFiles().asList());
            modulesByCoordinates.put(loadedModule.coordinates(), moduleData);
            for (final var sourceFile : loadedModule.sourceFiles()) {
                moduleIdByFile.put(sourceFile.fileId(), moduleId);
                parsedSourceFiles.add(
                        new PbsParsedSourceFile(
                                sourceFile.fileId(),
                                sourceFile.ast(),
                                moduleId,
                                SourceKind.SDK_INTERFACE));
            }
            for (final var barrelFile : loadedModule.barrelFiles()) {
                moduleIdByFile.put(barrelFile.fileId(), moduleId);
            }
            enqueueReservedImportsFromSourceFiles(loadedModule.sourceFiles().asList(), pending);
        }
    }

    private void enqueueReservedImportsFromKnownModules(
            final Map<PbsModuleVisibilityValidator.ModuleCoordinates, MutableModuleUnit>
                    modulesByCoordinates,
            final ArrayDeque<PbsModuleVisibilityValidator.ModuleCoordinates> pending) {
        for (final var moduleUnit : modulesByCoordinates.values()) {
            enqueueReservedImportsFromSourceFiles(moduleUnit.sources, pending);
        }
    }

    private void enqueueReservedImportsFromSourceFiles(
            final Iterable<PbsModuleVisibilityValidator.SourceFile> sourceFiles,
            final ArrayDeque<PbsModuleVisibilityValidator.ModuleCoordinates> pending) {
        for (final var source : sourceFiles) {
            for (final var importDecl : source.ast().imports()) {
                final var moduleRef = importDecl.moduleRef();
                if (!isReservedProjectSpace(moduleRef.project())) {
                    continue;
                }
                pending.addLast(
                        new PbsModuleVisibilityValidator.ModuleCoordinates(
                                moduleRef.project(), moduleRef.pathSegments()));
            }
        }
    }

    private boolean isReservedProjectSpace(final String projectName) {
        return "core".equals(projectName) || "sdk".equals(projectName);
    }

    private PbsAst.File parseSourceFile(
            final FileId fileId,
            final String source,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind) {
        final var tokens = PbsLexer.lex(source, fileId, diagnostics);
        final var parseMode =
                sourceKind == SourceKind.SDK_INTERFACE
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        return PbsParser.parse(tokens, fileId, diagnostics, parseMode);
    }

    private PbsAst.BarrelFile parseBarrelFile(
            final FileId fileId, final String source, final DiagnosticSink diagnostics) {
        final var tokens = PbsLexer.lex(source, fileId, diagnostics);
        return PbsBarrelParser.parse(tokens, fileId, diagnostics);
    }

    private void markModulesWithLinkingErrors(
            final DiagnosticSink diagnostics,
            final Map<FileId, ModuleId> moduleIdByFile,
            final Set<ModuleId> failedModuleIds) {
        for (final var diagnostic : diagnostics) {
            if (!diagnostic.getSeverity().isError()) {
                continue;
            }
            if (diagnostic.getPhase() != DiagnosticPhase.LINKING) {
                continue;
            }
            final var moduleId = moduleIdByFile.get(diagnostic.getSpan().getFileId());
            if (moduleId != null) {
                failedModuleIds.add(moduleId);
            }
        }
    }

    private Map<ModuleId, ReadOnlyList<ModuleId>> buildModuleDependencyGraph(
            final ArrayList<PbsParsedSourceFile> parsedSourceFiles, final ModuleTable moduleTable) {
        final Map<ModuleId, LinkedHashSet<ModuleId>> dependenciesByModule = new LinkedHashMap<>();
        for (final var parsedSource : parsedSourceFiles) {
            final var moduleDependencies =
                    dependenciesByModule.computeIfAbsent(
                            parsedSource.moduleId(), ignored -> new LinkedHashSet<>());
            for (final var importDecl : parsedSource.ast().imports()) {
                final var moduleRef = importDecl.moduleRef();
                moduleDependencies.add(
                        moduleId(moduleTable, moduleRef.project(), moduleRef.pathSegments()));
            }
        }
        final Map<ModuleId, ReadOnlyList<ModuleId>> ordered = new LinkedHashMap<>();
        for (final var entry : dependenciesByModule.entrySet()) {
            ordered.put(entry.getKey(), ReadOnlyList.wrap(new ArrayList<>(entry.getValue())));
        }
        return Collections.unmodifiableMap(ordered);
    }

    private ModuleId moduleId(
            final ModuleTable moduleTable,
            final PbsModuleVisibilityValidator.ModuleCoordinates coordinates) {
        return moduleId(moduleTable, coordinates.project(), coordinates.pathSegments());
    }

    private ModuleId moduleId(
            final ModuleTable moduleTable,
            final String project,
            final ReadOnlyList<String> pathSegments) {
        return moduleTable.register(new ModuleReference(project, pathSegments));
    }

    private ReadOnlyList<ModuleReference> emitModulePool(final ModuleTable moduleTable) {
        final var pool = new ArrayList<ModuleReference>(moduleTable.size());
        for (final var moduleId : moduleTable.identifiers()) {
            pool.add(moduleTable.get(moduleId));
        }
        return ReadOnlyList.wrap(pool);
    }

    private static final class MutableModuleUnit {
        private final ArrayList<PbsModuleVisibilityValidator.SourceFile> sources =
                new ArrayList<>();
        private final ArrayList<PbsModuleVisibilityValidator.BarrelFile> barrels =
                new ArrayList<>();
    }
}
