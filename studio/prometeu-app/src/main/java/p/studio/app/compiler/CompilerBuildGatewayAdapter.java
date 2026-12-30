package p.studio.app.compiler;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import p.studio.api.diagnostic.StudioDiagnostic;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectReference;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.diagnostics.CompilerDiagnosticProjection;
import p.studio.compiler.source.diagnostics.ConsumedSources;
import p.studio.compiler.source.diagnostics.SourceReference;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.core.shipper.CompilerBuildFailure;
import p.studio.core.shipper.CompilerBuildGateway;
import p.studio.utilities.json.ImmutableJson;
import p.studio.utilities.logs.LogAggregator;

public final class CompilerBuildGatewayAdapter implements CompilerBuildGateway {
    private static CodeDocumentRef executionSourceRef(
            CompilerProjectBundledSources catalogue,
            ConsumedSources.Source source,
            String kind,
            String logical) {
        return switch (kind) {
            case "sdk" ->
                    debugReference(
                            CodeDocumentRef.Kind.INSTALLED,
                            catalogue.debugSourceId(Path.of(source.logicalPath())).orElse(null));
            case "generated" -> debugReference(CodeDocumentRef.Kind.GENERATED, logical);
            default -> debugReference(CodeDocumentRef.Kind.SOLUTION, source.path());
        };
    }

    private static CodeDocumentRef debugReference(CodeDocumentRef.Kind kind, String identity) {
        return identity == null || identity.isBlank() || identity.length() > 4096
                ? null
                : new CodeDocumentRef(kind, identity);
    }

    private final BuilderPipelineService injectedPipeline;
    private final String injectedBackendIdentity;
    private final p.animation.GlyphBankLayoutSource layouts;
    private final p.studio.api.preferences.RuntimeSettingsStore runtimeSettings;

    public CompilerBuildGatewayAdapter() {
        this(null);
    }

    public CompilerBuildGatewayAdapter(p.animation.GlyphBankLayoutSource layouts) {
        this(layouts, null);
    }

    public CompilerBuildGatewayAdapter(
            p.animation.GlyphBankLayoutSource layouts,
            p.studio.api.preferences.RuntimeSettingsStore runtimeSettings) {
        this(layouts, runtimeSettings, null, null);
    }

    CompilerBuildGatewayAdapter(
            p.animation.GlyphBankLayoutSource layouts,
            p.studio.api.preferences.RuntimeSettingsStore runtimeSettings,
            BuilderPipelineService pipeline,
            String backendIdentity) {
        this.layouts = layouts;
        this.runtimeSettings = runtimeSettings;
        this.injectedPipeline = pipeline;
        this.injectedBackendIdentity = backendIdentity;
    }

    @Override
    public CompilerBuildOutput compile(ProjectReference project, Consumer<String> logSink) {
        return compile(
                project,
                p.studio.api.automation.BuildSelection.productionBuild(),
                project.rootPath().resolve("build"),
                logSink);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            java.nio.file.Path outputDirectory,
            Consumer<String> logSink) {
        return compile(project, selection, outputDirectory, logSink, false);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            java.nio.file.Path outputDirectory,
            Consumer<String> logSink,
            boolean nativeScene) {
        return compile(project, selection, outputDirectory, logSink, nativeScene, null);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            java.nio.file.Path outputDirectory,
            Consumer<String> logSink,
            boolean nativeScene,
            p.studio.api.project.ProjectLocalStudioSetup setup) {
        return compile(project, selection, outputDirectory, logSink, nativeScene, setup, null);
    }

    @Override
    public CompilerBuildOutput compile(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Path outputDirectory,
            Consumer<String> logSink,
            boolean nativeScene,
            p.studio.api.project.ProjectLocalStudioSetup setup,
            Map<Path, String> capturedScenes) {
        BuilderPipelineService pipeline = injectedPipeline;
        if (pipeline == null) {
            Path executable;
            try {
                String installation = setup == null ? null : setup.prometeuRuntimePath();
                if (runtimeSettings != null) installation = runtimeSettings.resolve(installation);
                if (installation == null)
                    throw new IllegalStateException(
                            "Select a runtime installation to compile with Rust");
                String name =
                        System.getProperty("os.name").startsWith("Windows")
                                ? "prometeu.exe"
                                : "prometeu";
                executable = Path.of(installation).resolve(name).toAbsolutePath().normalize();
                if (!java.nio.file.Files.isRegularFile(executable)
                        || !java.nio.file.Files.isExecutable(executable))
                    throw new IllegalStateException("Runtime CLI not found: " + executable);
            } catch (RuntimeException failure) {
                String message =
                        java.util.Objects.requireNonNullElse(
                                failure.getMessage(), "Runtime installation is unavailable");
                var issue =
                        new java.util.LinkedHashMap<>(
                                p.studio.api.diagnostic.DiagnosticValues.issue(
                                        "STUDIO_COMPILER_RUNTIME_UNAVAILABLE", "ERROR", message));
                issue.put("failureKind", "infrastructure-failure");
                issue.put("stageId", "compiler-build");
                throw new CompilerBuildFailure(
                        message,
                        java.util.List.of(StudioDiagnostic.fromMap(issue)),
                        java.util.Map.of("compilerBackend", "rust"),
                        true);
            }
            pipeline =
                    BuilderPipelineService.INSTANCE.withBackend(
                            new p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage(
                                    executable));
        }
        final var config =
                new BuilderPipelineConfig(
                        false,
                        project.rootPath().toString(),
                        "core-v1",
                        p.studio.compiler.utilities.SourceProviderFactory.filesystem(),
                        selection.targetId(),
                        outputDirectory);
        var context = BuilderPipelineContext.fromConfig(config);
        context.glyphBankLayoutSource = layouts;
        context.scenePlay = selection.scenePlay();
        context.capturedScenes = capturedScenes == null ? null : Map.copyOf(capturedScenes);
        context.experimentalNativeScene = nativeScene;
        var analysisId = UUID.randomUUID().toString();
        try {
            final var result = pipeline.build(context, LogAggregator.with(logSink));
            final var capabilities =
                    new LinkedHashSet<>(
                            result.compileResult()
                                    .analysisSnapshot()
                                    .irBackend()
                                    .getReservedMetadata()
                                    .requiredCapabilities()
                                    .asList());
            var sources =
                    SourceReference.snapshot(result.compileResult().analysisSnapshot().fileTable());
            var root =
                    context.rootProjectPathCanon == null
                            ? project.rootPath()
                            : context.rootProjectPathCanon;
            var issues =
                    CompilerDiagnosticProjection.issues(
                                    result.diagnostics(),
                                    sources,
                                    CompilerDiagnosticProjection.capturedText(context.fileTable),
                                    root,
                                    analysisId)
                            .stream()
                            .map(StudioDiagnostic::fromMap)
                            .toList();
            var captured =
                    new java.util.LinkedHashMap<
                            Integer, p.studio.api.execution.ExecutionSources.Source>();
            var catalogue = new CompilerProjectBundledSources(project);
            for (var source :
                    ConsumedSources.capture(
                            context.fileTable,
                            p.studio.api.execution.ExecutionSources.MAX_FILE_BYTES,
                            p.studio.api.execution.ExecutionSources.MAX_FILES,
                            p.studio.api.execution.ExecutionSources.MAX_CAPTURE_BYTES)) {
                var projectId =
                        new p.studio.compiler.source.identifiers.ProjectId(source.projectId());
                boolean dependency = !projectId.equals(context.resolvedWorkspace.mainProjectId());
                String logical =
                        dependency
                                ? "@"
                                        + context.resolvedWorkspace
                                                .graph()
                                                .projectDescriptor(projectId)
                                                .getName()
                                        + ":"
                                        + source.logicalPath()
                                : source.logicalPath();
                String kind =
                        dependency && source.kind().equals("source") ? "dependency" : source.kind();
                captured.put(
                        source.fileId(),
                        new p.studio.api.execution.ExecutionSources.Source(
                                source.fileId(),
                                source.projectId(),
                                source.path(),
                                logical,
                                kind,
                                source.sha256(),
                                source.text(),
                                executionSourceRef(catalogue, source, kind, logical),
                                context.resolvedWorkspace.frontendSpec().getLanguageId()));
            }
            var symbols =
                    new java.util.ArrayList<
                            p.studio.api.execution.ExecutionSources.FunctionVariables>();
            var backend = result.compileResult().analysisSnapshot().irBackend();
            for (var function : backend.getExecutableFunctions()) {
                var raw = function.semanticFacts().get("debugLocals");
                if (!(raw instanceof java.util.List<?> entries)
                        || !captured.containsKey(function.fileId().getId())) continue;
                var locals =
                        new java.util.ArrayList<p.studio.api.execution.ExecutionSources.Variable>();
                for (var entry : entries) {
                    if (!(entry instanceof java.util.Map<?, ?> m)
                            || !(m.get("name") instanceof String name)
                            || !(m.get("slot") instanceof Number slot)
                            || !(m.get("width") instanceof Number width)
                            || !(m.get("start") instanceof Number start)
                            || !(m.get("end") instanceof Number end)) continue;
                    if (name.isBlank()
                            || slot.longValue() < 0
                            || slot.longValue() > Integer.MAX_VALUE
                            || width.longValue() < 1
                            || width.longValue() > Integer.MAX_VALUE
                            || start.longValue() < function.sourceStart()
                            || end.longValue() > function.sourceEnd()
                            || end.longValue() < start.longValue()) continue;
                    String type = m.get("type") instanceof String t ? t : "";
                    locals.add(
                            new p.studio.api.execution.ExecutionSources.Variable(
                                    name,
                                    slot.intValue(),
                                    width.intValue(),
                                    start.longValue(),
                                    end.longValue(),
                                    type));
                }
                if (!locals.isEmpty())
                    symbols.add(
                            new p.studio.api.execution.ExecutionSources.FunctionVariables(
                                    function.fileId().getId(),
                                    function.sourceStart(),
                                    function.sourceEnd(),
                                    locals));
            }
            var globalNames = new java.util.HashMap<Integer, String>();
            var globalTypes = new java.util.HashMap<Integer, String>();
            for (var global : backend.getGlobals())
                if (!global.isHidden()) {
                    globalNames.put(global.slot(), global.name());
                    globalTypes.put(global.slot(), global.declaredTypeSurface());
                }
            String programDigest =
                    p.studio.api.execution.ExecutionSources.digest(
                            java.nio.file.Files.readAllBytes(result.bytecodeArtifactPath()));
            p.studio.api.execution.ExecutionSources executionSources;
            try {
                executionSources =
                        new p.studio.api.execution.ExecutionSources(
                                analysisId,
                                programDigest,
                                captured,
                                symbols,
                                globalNames,
                                globalTypes);
            } catch (IllegalArgumentException oversizedSymbols) {
                // Debug labels are optional; preserve a valid build if metadata cannot be admitted.
                executionSources =
                        new p.studio.api.execution.ExecutionSources(
                                analysisId, programDigest, captured);
            }
            return new CompilerBuildOutput(
                    result.bytecodeArtifactPath(),
                    capabilities.stream().toList(),
                    issues,
                    inputContext(context, root, analysisId, sources),
                    executionSources);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Cannot identify prepared program", failure);
        } catch (BuildException failure) {
            var root =
                    context.rootProjectPathCanon == null
                            ? project.rootPath()
                            : context.rootProjectPathCanon;
            var issues =
                    CompilerDiagnosticProjection.issues(
                                    failure.getDiagnostics(),
                                    failure.getSourceReferences(),
                                    CompilerDiagnosticProjection.capturedText(context.fileTable),
                                    root,
                                    analysisId)
                            .stream()
                            .map(StudioDiagnostic::fromMap)
                            .toList();
            var inputs =
                    new java.util.LinkedHashMap<>(
                            inputContext(context, root, analysisId, failure.getSourceReferences()));
            if (failure.getCause() != null) inputs.put("validationStatus", "failed");
            throw new CompilerBuildFailure(
                    failure.getMessage(), issues, inputs, failure.hasDiagnosticPayload());
        }
    }

    private Map<String, Object> inputContext(
            BuilderPipelineContext context,
            java.nio.file.Path root,
            String analysisId,
            Map<Integer, SourceReference> sources) {
        var workspace = context.resolvedWorkspace;
        var frontendSpec = workspace == null ? null : workspace.frontendSpec();
        var sourceHashes = new java.util.TreeMap<String, String>();
        var diskHashes = new java.util.TreeMap<String, String>();
        var configurationHashes = new java.util.TreeMap<String, String>();
        if (workspace != null)
            for (var descriptor : workspace.graph().projectTable().values())
                if (descriptor.getManifestSha256() != null)
                    configurationHashes.put(
                            descriptor.getRootPath().resolve("prometeu.json").toString(),
                            descriptor.getManifestSha256());
        for (var source : sources.values()) {
            if (source.sha256() == null || source.mixedRevisions()) continue;
            sourceHashes.put(source.canonicalPath(), source.sha256());
            if (source.provenance() == p.studio.compiler.models.SourceHandle.Provenance.SOURCE)
                diskHashes.put(source.canonicalPath(), source.sha256());
        }
        var limitations = new java.util.ArrayList<Map<String, Object>>();
        limitations.add(
                ImmutableJson.fields(
                        "code",
                        "PACK_INPUT_REVISIONS_NOT_CAPTURED",
                        "message",
                        "Compiler source revisions do not identify all pack/assets inputs"));
        if (configurationHashes.isEmpty())
            limitations.add(
                    ImmutableJson.fields(
                            "code",
                            "CONFIGURATION_REVISION_NOT_RECORDED",
                            "message",
                            "Configuration values are recorded without a manifest-byte revision"));
        return ImmutableJson.fields(
                "projectRoot",
                root.toString(),
                "analysisId",
                analysisId,
                "targetId",
                context.config.buildTargetId(),
                "sourceSha256",
                sourceHashes,
                "diskSourceSha256",
                diskHashes,
                "configurationSha256",
                configurationHashes,
                "entrypoint",
                workspace == null || workspace.mainProject().getEntrypoint() == null
                        ? null
                        : workspace.mainProject().getEntrypoint().toString(),
                "taskId",
                null,
                "operationId",
                null,
                "clientRequestId",
                null,
                "buildId",
                null,
                "queryId",
                null,
                "document",
                null,
                "inputs",
                CompilerDiagnosticProjection.inputs(sources, root),
                "inputCoverage",
                "compiler-inputs",
                "configuration",
                ImmutableJson.fields(
                        "languageId",
                        frontendSpec == null ? null : frontendSpec.getLanguageId(),
                        "sdkVersion",
                        workspace == null ? null : workspace.stdlib(),
                        "target",
                        workspace == null ? null : workspace.target().name(),
                        "vmProfile",
                        context.config.vmProfile(),
                        "compilerBackend",
                        injectedPipeline == null ? "rust" : injectedBackendIdentity,
                        "revisionAvailability",
                        configurationHashes.isEmpty() ? "not-recorded" : "recorded"),
                "coverage",
                "partial",
                "limitations",
                limitations);
    }
}
