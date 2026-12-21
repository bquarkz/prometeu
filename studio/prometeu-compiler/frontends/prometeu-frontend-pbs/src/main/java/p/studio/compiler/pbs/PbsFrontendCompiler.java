package p.studio.compiler.pbs;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRBackendFile;
import p.studio.compiler.models.IRFunction;
import p.studio.compiler.models.IRGlobal;
import p.studio.compiler.models.IRGlobalOrigin;
import p.studio.compiler.models.IRGlobalVisibility;
import p.studio.compiler.models.IRHiddenGlobalKind;
import p.studio.compiler.models.IRLifecycleCallableReference;
import p.studio.compiler.models.IRLifecycleCallableRole;
import p.studio.compiler.models.IRLifecycleFileDeclaration;
import p.studio.compiler.models.IRReservedMetadata;
import p.studio.compiler.models.IRSyntheticCallableKind;
import p.studio.compiler.models.IRSyntheticFunction;
import p.studio.compiler.models.IRSyntheticOrigin;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lowering.PbsExecutableLoweringService;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsDeclarationSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsLifecycleSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsRejectedTypeOccurrence;
import p.studio.compiler.pbs.semantics.PbsSourceBindings;
import p.studio.compiler.pbs.semantics.PbsSourceNominalVisibility;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsFrontendCompiler {
    private final PbsFlowSemanticsValidator flowSemanticsValidator =
            new PbsFlowSemanticsValidator();
    private final PbsLifecycleSemanticsValidator lifecycleSemanticsValidator =
            new PbsLifecycleSemanticsValidator();
    private final PbsReservedMetadataExtractor reservedMetadataExtractor =
            new PbsReservedMetadataExtractor();
    private final PbsHostAdmissionValidator hostAdmissionValidator =
            new PbsHostAdmissionValidator();
    private final PbsExecutableLoweringService executableLoweringService =
            new PbsExecutableLoweringService();

    public IRBackendFile compileFile(
            final FileId fileId, final String source, final DiagnosticSink diagnostics) {
        return compileFile(fileId, source, diagnostics, SourceKind.PROJECT);
    }

    public IRBackendFile compileFile(
            final FileId fileId,
            final String source,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind) {
        return compileFile(
                fileId, source, diagnostics, sourceKind, HostAdmissionContext.permissiveDefault());
    }

    public IRBackendFile compileFile(
            final FileId fileId,
            final String source,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind,
            final HostAdmissionContext hostAdmissionContext) {
        return compileFile(
                fileId,
                source,
                diagnostics,
                sourceKind,
                hostAdmissionContext,
                FESurfaceContext.empty());
    }

    public IRBackendFile compileFile(
            final FileId fileId,
            final String source,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext) {
        final var nameTable = new NameTable();
        final var admissionBaseline = diagnostics.errorCount();
        final var tokens = PbsLexer.lex(source, fileId, diagnostics);
        final var parseMode =
                sourceKind == SourceKind.SDK_INTERFACE
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var ast = PbsParser.parse(tokens, fileId, diagnostics, parseMode);
        var nominalDiagnostics = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(
                ast, ReadOnlyList.empty(), nominalDiagnostics, () -> {});
        for (var diagnostic : nominalDiagnostics) diagnostics.report(diagnostic);
        if (PbsMixins.needed(ast)) {
            var sourceUnit =
                    new PbsMixins.Source(ast, ReadOnlyList.empty(), fileId, false, false, false);
            ast = new PbsMixins(List.of(sourceUnit), diagnostics).prepare().get(fileId);
            if (diagnostics.errorCount() > admissionBaseline) return IRBackendFile.empty(fileId);
        }
        final var irBackendFile =
                compileParsedFile(
                        fileId,
                        ast,
                        diagnostics,
                        sourceKind,
                        ModuleId.none(),
                        ReadOnlyList.empty(),
                        hostAdmissionContext,
                        feSurfaceContext,
                        nameTable,
                        ReadOnlyList.empty(),
                        ReadOnlyList.empty(),
                        ReadOnlyList.empty(),
                        IRReservedMetadata.empty(),
                        Map.of(),
                        null,
                        PbsRejectedTypeOccurrence.from(nominalDiagnostics));
        if (diagnostics.errorCount() > admissionBaseline) {
            return IRBackendFile.empty(fileId);
        }
        return irBackendFile;
    }

    public IRBackendFile compileParsedFile(
            final FileId fileId,
            final PbsAst.File ast,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind,
            final ModuleId moduleId,
            final ReadOnlyList<ModuleReference> modulePool,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext,
            final NameTable nameTable) {
        return compileParsedFile(
                fileId,
                ast,
                diagnostics,
                sourceKind,
                moduleId,
                modulePool,
                hostAdmissionContext,
                feSurfaceContext,
                nameTable,
                ReadOnlyList.empty(),
                ReadOnlyList.empty(),
                ReadOnlyList.empty(),
                IRReservedMetadata.empty(),
                Map.of());
    }

    public IRBackendFile compileParsedFile(
            final FileId fileId,
            final PbsAst.File sourceAst,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind,
            final ModuleId moduleId,
            final ReadOnlyList<ModuleReference> modulePool,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext,
            final NameTable nameTable,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final ReadOnlyList<ImportedCallableSurface> importedCallables,
            final ReadOnlyList<ImportedGlobalSurface> importedGlobals,
            final IRReservedMetadata importedReservedMetadata,
            final Map<String, IRGlobalVisibility> declaredGlobalVisibilityByName) {
        return compileParsedFile(
                fileId,
                sourceAst,
                diagnostics,
                sourceKind,
                moduleId,
                modulePool,
                hostAdmissionContext,
                feSurfaceContext,
                nameTable,
                supplementalTopDecls,
                importedCallables,
                importedGlobals,
                importedReservedMetadata,
                declaredGlobalVisibilityByName,
                null);
    }

    public IRBackendFile compileParsedFile(
            final FileId fileId,
            final PbsAst.File sourceAst,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind,
            final ModuleId moduleId,
            final ReadOnlyList<ModuleReference> modulePool,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext,
            final NameTable nameTable,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final ReadOnlyList<ImportedCallableSurface> importedCallables,
            final ReadOnlyList<ImportedGlobalSurface> importedGlobals,
            final IRReservedMetadata importedReservedMetadata,
            final Map<String, IRGlobalVisibility> declaredGlobalVisibilityByName,
            final PbsSourceBindings bindings) {
        return compileParsedFile(
                fileId,
                sourceAst,
                diagnostics,
                sourceKind,
                moduleId,
                modulePool,
                hostAdmissionContext,
                feSurfaceContext,
                nameTable,
                supplementalTopDecls,
                importedCallables,
                importedGlobals,
                importedReservedMetadata,
                declaredGlobalVisibilityByName,
                bindings,
                Set.of());
    }

    public IRBackendFile compileParsedFile(
            final FileId fileId,
            final PbsAst.File sourceAst,
            final DiagnosticSink diagnostics,
            final SourceKind sourceKind,
            final ModuleId moduleId,
            final ReadOnlyList<ModuleReference> modulePool,
            final HostAdmissionContext hostAdmissionContext,
            final FESurfaceContext feSurfaceContext,
            final NameTable nameTable,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final ReadOnlyList<ImportedCallableSurface> importedCallables,
            final ReadOnlyList<ImportedGlobalSurface> importedGlobals,
            final IRReservedMetadata importedReservedMetadata,
            final Map<String, IRGlobalVisibility> declaredGlobalVisibilityByName,
            final PbsSourceBindings bindings,
            final Set<PbsRejectedTypeOccurrence> rejectedTypes) {
        final PbsAst.File ast;
        if (PbsGenericInstantiation.needed(sourceAst)) {
            var before = diagnostics.errorCount();
            var prepared =
                    new PbsGenericInstantiation(
                                    List.of(
                                            new PbsGenericInstantiation.Source(
                                                    sourceAst,
                                                    supplementalTopDecls == null
                                                            ? ReadOnlyList.empty()
                                                            : supplementalTopDecls)),
                                    diagnostics,
                                    feSurfaceContext)
                            .prepare();
            if (diagnostics.errorCount() > before) return IRBackendFile.empty(fileId);
            ast = prepared.files().get(fileId);
        } else ast = sourceAst;
        final var effectiveModuleId = moduleId == null ? ModuleId.none() : moduleId;
        final var effectiveModulePool =
                modulePool == null ? ReadOnlyList.<ModuleReference>empty() : modulePool;
        final var effectiveNameTable = nameTable == null ? new NameTable() : nameTable;
        final var effectiveSupplementalTopDecls =
                supplementalTopDecls == null
                        ? ReadOnlyList.<PbsAst.TopDecl>empty()
                        : supplementalTopDecls;
        final var effectiveImportedCallables =
                importedCallables == null
                        ? ReadOnlyList.<ImportedCallableSurface>empty()
                        : importedCallables;
        final var effectiveImportedGlobals =
                importedGlobals == null
                        ? ReadOnlyList.<ImportedGlobalSurface>empty()
                        : importedGlobals;
        final var effectiveFESurfaceContext =
                feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext;
        final var effectiveImportedReservedMetadata =
                importedReservedMetadata == null
                        ? IRReservedMetadata.empty()
                        : importedReservedMetadata;
        final var effectiveDeclaredGlobalVisibilityByName =
                declaredGlobalVisibilityByName == null
                        ? Map.<String, IRGlobalVisibility>of()
                        : Map.copyOf(declaredGlobalVisibilityByName);
        final var diagnosticView =
                PbsGenericDiagnostics.forFile(ast, effectiveSupplementalTopDecls, diagnostics);
        final var semanticsErrorBaseline = diagnostics.errorCount();
        var romAssets =
                PbsRomWriter.encode(
                        ast,
                        effectiveSupplementalTopDecls,
                        effectiveFESurfaceContext,
                        diagnosticView);
        if (diagnostics.errorCount() > semanticsErrorBaseline) return IRBackendFile.empty(fileId);
        new PbsDeclarationSemanticsValidator(effectiveNameTable)
                .validate(
                        ast,
                        sourceKind,
                        effectiveModuleId,
                        effectiveImportedGlobals,
                        diagnosticView);
        flowSemanticsValidator.validate(
                ast,
                effectiveSupplementalTopDecls,
                effectiveFESurfaceContext,
                diagnosticView,
                () -> {},
                bindings,
                rejectedTypes);
        lifecycleSemanticsValidator.validate(ast, effectiveSupplementalTopDecls, diagnosticView);
        if (diagnostics.errorCount() > semanticsErrorBaseline) {
            return IRBackendFile.empty(fileId);
        }

        final var reservedMetadata =
                validateAndBuildReservedMetadata(
                        ast, sourceKind, hostAdmissionContext, diagnosticView);
        if (reservedMetadata == null) {
            return IRBackendFile.empty(fileId);
        }

        final ReadOnlyList<IRFunction> functions =
                sourceKind == SourceKind.SDK_INTERFACE
                        ? ReadOnlyList.empty()
                        : lowerFunctions(fileId, ast);
        // Bundled executable modules use the same storage and initializer slots as project code.
        boolean ownsStorage =
                sourceKind != SourceKind.SDK_INTERFACE
                        || (!effectiveModuleId.isNone()
                                && effectiveModuleId.getId() < effectiveModulePool.size()
                                && Set.of("core", "sdk")
                                        .contains(
                                                effectiveModulePool
                                                        .get(effectiveModuleId.getId())
                                                        .project()));
        final ReadOnlyList<IRSyntheticFunction> syntheticFunctions =
                !ownsStorage
                        ? ReadOnlyList.empty()
                        : lowerSyntheticFunctions(fileId, effectiveModuleId, ast);
        final ReadOnlyList<IRGlobal> globals =
                lowerGlobals(
                        fileId,
                        effectiveModuleId,
                        ast,
                        effectiveDeclaredGlobalVisibilityByName,
                        ownsStorage);
        final var loweringErrorBaseline = diagnostics.errorCount();
        final var executableLowering =
                executableLoweringService.lower(
                        fileId,
                        ast,
                        effectiveSupplementalTopDecls,
                        effectiveModuleId,
                        mergeReservedMetadata(reservedMetadata, effectiveImportedReservedMetadata),
                        effectiveNameTable,
                        effectiveFESurfaceContext,
                        diagnosticView,
                        effectiveImportedCallables,
                        effectiveImportedGlobals);
        if (diagnostics.errorCount() > loweringErrorBaseline) {
            return IRBackendFile.empty(fileId);
        }
        final var lifecycleArtifacts = scanLifecycleArtifacts(ast);
        final var executableFunctions =
                new ArrayList<>(executableLowering.executableFunctions().asList());
        final var callableSignatures =
                new ArrayList<>(executableLowering.callableSignatures().asList());
        final var fileInitExecutable =
                lowerFileInitExecutable(
                        fileId,
                        effectiveModuleId,
                        lifecycleArtifacts,
                        executableFunctions,
                        callableSignatures);
        if (fileInitExecutable != null) {
            executableFunctions.add(fileInitExecutable);
        }
        final var lifecycleDeclaration =
                lowerLifecycleDeclaration(
                        fileId,
                        effectiveModuleId,
                        lifecycleArtifacts,
                        fileInitExecutable,
                        executableFunctions);
        return new IRBackendFile(
                fileId,
                functions,
                syntheticFunctions,
                globals,
                ReadOnlyList.wrap(executableFunctions),
                reservedMetadata,
                effectiveModulePool,
                ReadOnlyList.wrap(callableSignatures),
                executableLowering.intrinsicPool(),
                lifecycleDeclaration,
                executableLowering.registry(),
                romAssets);
    }

    public String callableShapeSurfaceOf(final PbsAst.FunctionDecl functionDecl) {
        return executableLoweringService.callableShapeSurfaceOf(functionDecl);
    }

    private IRReservedMetadata validateAndBuildReservedMetadata(
            final PbsAst.File ast,
            final SourceKind sourceKind,
            final HostAdmissionContext hostAdmissionContext,
            final DiagnosticSink diagnostics) {
        final var extractedReservedMetadata = reservedMetadataExtractor.extract(ast, sourceKind);
        final var hostAdmissionErrorBaseline = diagnostics.errorCount();
        final var requiredCapabilities =
                hostAdmissionValidator.validate(
                        extractedReservedMetadata, hostAdmissionContext, diagnostics);
        if (diagnostics.errorCount() > hostAdmissionErrorBaseline) {
            return null;
        }
        return new IRReservedMetadata(
                extractedReservedMetadata.hostMethodBindings(),
                extractedReservedMetadata.builtinTypeSurfaces(),
                extractedReservedMetadata.builtinConstSurfaces(),
                requiredCapabilities);
    }

    private ReadOnlyList<IRFunction> lowerFunctions(final FileId fileId, final PbsAst.File ast) {
        final var functions = new ArrayList<IRFunction>(ast.functions().size());
        for (final var fn : ast.functions()) {
            functions.add(
                    new IRFunction(
                            fileId,
                            fn.name(),
                            fn.parameters().size(),
                            fn.returnKind() != PbsAst.ReturnKind.INFERRED_UNIT,
                            fn.span()));
        }
        return ReadOnlyList.wrap(functions);
    }

    private ReadOnlyList<IRGlobal> lowerGlobals(
            final FileId fileId,
            final ModuleId moduleId,
            final PbsAst.File ast,
            final Map<String, IRGlobalVisibility> declaredGlobalVisibilityByName,
            final boolean includeUserGlobals) {
        final var globals = new ArrayList<IRGlobal>();
        var nextSlot = 0;
        for (final var topDecl : ast.topDecls()) {
            if (!(topDecl instanceof PbsAst.GlobalDecl globalDecl)) {
                continue;
            }
            if (!includeUserGlobals) {
                nextSlot++;
                continue;
            }
            globals.add(
                    new IRGlobal(
                            fileId,
                            moduleId,
                            globalDecl.name(),
                            PbsReservedMetadataExtractor.typeSurfaceKey(globalDecl.explicitType()),
                            nextSlot++,
                            declaredGlobalVisibilityByName.getOrDefault(
                                    globalDecl.name(), IRGlobalVisibility.MODULE),
                            false,
                            IRHiddenGlobalKind.NONE,
                            new IRGlobalOrigin(
                                    fileId,
                                    moduleId,
                                    globalDecl.name(),
                                    globalDecl.span(),
                                    globalDecl.name()),
                            globalDecl.span()));
        }
        for (var decl : ast.topDecls())
            if (decl instanceof PbsAst.ServiceDecl service) {
                var name = "$service." + service.name();
                globals.add(
                        new IRGlobal(
                                fileId,
                                moduleId,
                                name,
                                service.name(),
                                nextSlot++,
                                IRGlobalVisibility.MODULE,
                                false,
                                IRHiddenGlobalKind.NONE,
                                new IRGlobalOrigin(fileId, moduleId, name, service.span(), name),
                                service.span()));
            }
        return ReadOnlyList.wrap(globals);
    }

    private ReadOnlyList<IRSyntheticFunction> lowerSyntheticFunctions(
            final FileId fileId, final ModuleId moduleId, final PbsAst.File ast) {
        final var syntheticFunctions = new ArrayList<IRSyntheticFunction>();
        final var lifecycleArtifacts = scanLifecycleArtifacts(ast);
        final var initDecl = lifecycleArtifacts.initDecl();
        final var frameDecl = lifecycleArtifacts.frameDecl();
        final var firstGlobalDecl = lifecycleArtifacts.firstGlobalDecl();

        final var ordinaryFileInit = frameDecl == null ? initDecl : null;
        final var fileInitAnchorSpan =
                ordinaryFileInit != null
                        ? ordinaryFileInit.span()
                        : firstGlobalDecl == null ? null : firstGlobalDecl.span();
        final var fileInitAnchorName =
                ordinaryFileInit != null
                        ? ordinaryFileInit.name()
                        : firstGlobalDecl == null ? "" : firstGlobalDecl.name();
        if (fileInitAnchorSpan != null) {
            syntheticFunctions.add(
                    new IRSyntheticFunction(
                            moduleId,
                            fileInitCallableName(fileId),
                            IRSyntheticCallableKind.FILE_INIT_FRAGMENT,
                            new IRSyntheticOrigin(fileId, fileInitAnchorName, fileInitAnchorSpan)));
        }
        return ReadOnlyList.wrap(syntheticFunctions);
    }

    private IRBackendExecutableFunction lowerFileInitExecutable(
            final FileId fileId,
            final ModuleId moduleId,
            final PbsLifecycleArtifacts lifecycleArtifacts,
            final ArrayList<IRBackendExecutableFunction> executableFunctions,
            final ArrayList<CallableSignatureRef> callableSignatures) {
        final var ordinaryFileInit =
                lifecycleArtifacts.frameDecl() == null ? lifecycleArtifacts.initDecl() : null;
        if (lifecycleArtifacts.firstGlobalDecl() == null && ordinaryFileInit == null) {
            return null;
        }
        final var syntheticCallableName = fileInitCallableName(fileId);
        final var syntheticCallableId = new CallableId(callableSignatures.size());
        callableSignatures.add(
                new CallableSignatureRef(moduleId, syntheticCallableName, 0, "() -> unit"));

        final var instructions = new ArrayList<IRBackendExecutableFunction.Instruction>();
        var globalInit =
                resolveLifecycleExecutable(
                        executableFunctions, moduleId, "$globals." + fileId.getId());
        if (globalInit != null)
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                            moduleId,
                            globalInit.callableName(),
                            globalInit.callableId(),
                            null,
                            null,
                            0,
                            0,
                            globalInit.span()));
        final var moduleInitSource = ordinaryFileInit;
        if (moduleInitSource != null) {
            final var initExecutable =
                    resolveLifecycleExecutable(
                            executableFunctions, moduleId, moduleInitSource.name());
            if (initExecutable != null) {
                instructions.add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                moduleId,
                                initExecutable.callableName(),
                                initExecutable.callableId(),
                                null,
                                null,
                                0,
                                0,
                                moduleInitSource.span()));
            }
        }
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET,
                        "",
                        null,
                        null,
                        lifecycleArtifacts.anchorSpan()));
        final var span = lifecycleArtifacts.anchorSpan();
        return new IRBackendExecutableFunction(
                fileId,
                moduleId,
                syntheticCallableName,
                syntheticCallableId,
                safeToInt(span.getStart()),
                safeToInt(span.getEnd()),
                0,
                0,
                0,
                1,
                ReadOnlyList.wrap(instructions),
                span);
    }

    private IRLifecycleFileDeclaration lowerLifecycleDeclaration(
            final FileId fileId,
            final ModuleId moduleId,
            final PbsLifecycleArtifacts lifecycleArtifacts,
            final IRBackendExecutableFunction fileInitExecutable,
            final ArrayList<IRBackendExecutableFunction> executableFunctions) {
        final var fileInitReference =
                fileInitExecutable == null
                        ? null
                        : new IRLifecycleCallableReference(
                                moduleId,
                                fileId,
                                fileInitExecutable.callableId(),
                                IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                                fileInitExecutable.span());

        final var projectInitSource =
                lifecycleArtifacts.frameDecl() == null ? null : lifecycleArtifacts.initDecl();
        final var projectInitExecutable =
                projectInitSource == null
                        ? null
                        : resolveLifecycleExecutable(
                                executableFunctions, moduleId, projectInitSource.name());
        final var projectInitReference =
                projectInitExecutable == null
                        ? null
                        : new IRLifecycleCallableReference(
                                moduleId,
                                fileId,
                                projectInitExecutable.callableId(),
                                IRLifecycleCallableRole.PROJECT_INIT,
                                projectInitSource.span());

        final var frameSource = lifecycleArtifacts.frameDecl();
        final var frameExecutable =
                frameSource == null
                        ? null
                        : resolveLifecycleExecutable(
                                executableFunctions, moduleId, frameSource.name());
        final var frameReference =
                frameExecutable == null
                        ? null
                        : new IRLifecycleCallableReference(
                                moduleId,
                                fileId,
                                frameExecutable.callableId(),
                                IRLifecycleCallableRole.FRAME_ROOT,
                                frameSource.span());

        final var declaration =
                new IRLifecycleFileDeclaration(
                        moduleId,
                        fileId,
                        fileInitReference,
                        projectInitReference,
                        frameReference,
                        executableFunctions.stream()
                                        .anyMatch(f ->
                                                f.metadata() != null
                                                        && f.metadata().role()
                                                                == IRRegistry.Role.MEMCARD_BOOT)
                                ? ReadOnlyList.from(
                                        new IRBackendExecutableFunction.HostCallMetadata(
                                                "mem", "bootstrap", 1, 0, 1))
                                : ReadOnlyList.empty());
        return declaration.isEmpty() ? null : declaration;
    }

    private IRBackendExecutableFunction resolveLifecycleExecutable(
            final ArrayList<IRBackendExecutableFunction> executableFunctions,
            final ModuleId moduleId,
            final String callableName) {
        for (final var executable : executableFunctions) {
            if (!callableName.equals(executable.callableName())) {
                continue;
            }
            if (!moduleIdsMatch(moduleId, executable.moduleId())) {
                continue;
            }
            return executable;
        }
        return null;
    }

    private boolean moduleIdsMatch(final ModuleId left, final ModuleId right) {
        final var normalizedLeft = left == null ? ModuleId.none() : left;
        final var normalizedRight = right == null ? ModuleId.none() : right;
        if (normalizedLeft.isNone() && normalizedRight.isNone()) {
            return true;
        }
        return !normalizedLeft.isNone()
                && !normalizedRight.isNone()
                && normalizedLeft.getIndex() == normalizedRight.getIndex();
    }

    private PbsLifecycleArtifacts scanLifecycleArtifacts(final PbsAst.File ast) {
        PbsAst.FunctionDecl initDecl = null;
        PbsAst.FunctionDecl frameDecl = null;
        PbsAst.GlobalDecl firstGlobalDecl = null;
        for (final var topDecl : ast.topDecls()) {
            if (topDecl instanceof PbsAst.FunctionDecl functionDecl) {
                if (functionDecl.lifecycleMarker() == PbsAst.LifecycleMarker.INIT
                        && initDecl == null) {
                    initDecl = functionDecl;
                }
                if (functionDecl.lifecycleMarker() == PbsAst.LifecycleMarker.FRAME
                        && frameDecl == null) {
                    frameDecl = functionDecl;
                }
            }
            if (topDecl instanceof PbsAst.GlobalDecl globalDecl && firstGlobalDecl == null) {
                firstGlobalDecl = globalDecl;
            }
        }
        return new PbsLifecycleArtifacts(initDecl, frameDecl, firstGlobalDecl);
    }

    private static String fileInitCallableName(final FileId fileId) {
        return "__pbs.file_init$f" + fileId.getId();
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

    private record PbsLifecycleArtifacts(
            PbsAst.FunctionDecl initDecl,
            PbsAst.FunctionDecl frameDecl,
            PbsAst.GlobalDecl firstGlobalDecl) {
        private Span anchorSpan() {
            if (initDecl != null) {
                return initDecl.span();
            }
            if (frameDecl != null) {
                return frameDecl.span();
            }
            if (firstGlobalDecl != null) {
                return firstGlobalDecl.span();
            }
            return Span.none();
        }
    }

    private IRReservedMetadata mergeReservedMetadata(
            final IRReservedMetadata primary, final IRReservedMetadata imported) {
        final var hostBindings = new ArrayList<IRReservedMetadata.HostMethodBinding>();
        hostBindings.addAll(primary.hostMethodBindings().asList());
        hostBindings.addAll(imported.hostMethodBindings().asList());

        final var builtinTypeSurfaces = new ArrayList<IRReservedMetadata.BuiltinTypeSurface>();
        builtinTypeSurfaces.addAll(primary.builtinTypeSurfaces().asList());
        builtinTypeSurfaces.addAll(imported.builtinTypeSurfaces().asList());

        final var builtinConstSurfaces = new ArrayList<IRReservedMetadata.BuiltinConstSurface>();
        builtinConstSurfaces.addAll(primary.builtinConstSurfaces().asList());
        builtinConstSurfaces.addAll(imported.builtinConstSurfaces().asList());

        final var requiredCapabilities = new HashSet<String>();
        requiredCapabilities.addAll(primary.requiredCapabilities().asList());
        requiredCapabilities.addAll(imported.requiredCapabilities().asList());

        return new IRReservedMetadata(
                ReadOnlyList.wrap(hostBindings),
                ReadOnlyList.wrap(builtinTypeSurfaces),
                ReadOnlyList.wrap(builtinConstSurfaces),
                ReadOnlyList.wrap(requiredCapabilities.stream().toList()));
    }

    public record ImportedCallableSurface(
            ModuleId moduleId,
            String callableName,
            int arity,
            int returnSlots,
            PbsAst.ReturnKind returnKind,
            PbsAst.TypeRef returnType,
            String shapeSurface,
            String targetName,
            Span ownerDeclaration) {
        public ImportedCallableSurface(
                ModuleId moduleId,
                String callableName,
                int arity,
                int returnSlots,
                PbsAst.ReturnKind returnKind,
                PbsAst.TypeRef returnType,
                String shapeSurface,
                String targetName) {
            this(
                    moduleId,
                    callableName,
                    arity,
                    returnSlots,
                    returnKind,
                    returnType,
                    shapeSurface,
                    targetName,
                    Span.none());
        }

        public ImportedCallableSurface(
                ModuleId moduleId,
                String callableName,
                int arity,
                int returnSlots,
                PbsAst.ReturnKind returnKind,
                PbsAst.TypeRef returnType,
                String shapeSurface) {
            this(
                    moduleId,
                    callableName,
                    arity,
                    returnSlots,
                    returnKind,
                    returnType,
                    shapeSurface,
                    callableName);
        }

        public ImportedCallableSurface {
            ownerDeclaration = ownerDeclaration == null ? Span.none() : ownerDeclaration;
            moduleId = moduleId == null ? ModuleId.none() : moduleId;
        }
    }

    public record ImportedGlobalDependency(
            String localName, ModuleId ownerModuleId, String globalName) {
        public ImportedGlobalDependency {
            ownerModuleId = ownerModuleId == null ? ModuleId.none() : ownerModuleId;
        }
    }

    public record ImportedGlobalSurface(
            ModuleId ownerModuleId,
            String globalName,
            String localName,
            PbsAst.TypeRef explicitType,
            PbsAst.Expression initializer,
            ReadOnlyList<ImportedGlobalDependency> importedDependencies,
            Span span,
            boolean directlyVisible) {
        public ImportedGlobalSurface {
            ownerModuleId = ownerModuleId == null ? ModuleId.none() : ownerModuleId;
            importedDependencies =
                    importedDependencies == null ? ReadOnlyList.empty() : importedDependencies;
        }
    }
}
