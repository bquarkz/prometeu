package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.AppMode;
import p.studio.compiler.lifecycle.LifecycleAssemblerService;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRLifecycleCallableReference;
import p.studio.compiler.models.IRLifecycleCallableRole;
import p.studio.compiler.models.IRLifecycleDeclaration;
import p.studio.compiler.models.IRLifecycleModuleDeclaration;
import p.studio.compiler.models.IRSyntheticCallableKind;
import p.studio.compiler.models.ResolvedWorkspace;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.workspaces.stages.AssembleLifecyclePipelineStage;
import p.studio.compiler.workspaces.stages.FrontendPhasePipelineStage;
import p.studio.compiler.workspaces.stages.LoadSourcesPipelineStage;
import p.studio.compiler.workspaces.stages.ResolveDepsPipelineStage;
import p.studio.compiler.workspaces.stages.WriteBytecodeArtifactPipelineStage;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class BuilderPipelineServiceOrderTest {

    @Test
    void defaultPipelineMustOnlyAnalyze() {
        final var analyses = stageNames("analyses");
        final var compile = stageNames("compile");
        final var build = stageNames("build");

        assertEquals(
                List.of(
                        ResolveDepsPipelineStage.class.getSimpleName(),
                        LoadSourcesPipelineStage.class.getSimpleName(),
                        FrontendPhasePipelineStage.class.getSimpleName(),
                        AssembleLifecyclePipelineStage.class.getSimpleName()),
                analyses);
        assertTrue(compile.isEmpty());
        assertEquals(List.of(WriteBytecodeArtifactPipelineStage.class.getSimpleName()), build);
        assertEquals(
                FrontendPhasePipelineStage.class.getSimpleName(),
                analyses.get(analyses.size() - 2));
        assertEquals(AssembleLifecyclePipelineStage.class.getSimpleName(), analyses.getLast());
    }

    @Test
    void compileAndBuildRequireExplicitBackend() {
        var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        assertThrows(
                IllegalStateException.class,
                () -> BuilderPipelineService.INSTANCE.compile(ctx, LogAggregator.empty()));
        assertThrows(
                IllegalStateException.class,
                () -> BuilderPipelineService.INSTANCE.build(ctx, LogAggregator.empty()));
    }

    @Test
    void analyzeMustTerminateAfterLifecycleAssemblyWithoutBackendArtifacts() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend = validDeclaration();
        ctx.resolvedWorkspace =
                new ResolvedWorkspace(new ProjectId(0), null, 1, AppMode.Game, null, null);
        final var pipeline =
                new BuilderPipelineService(
                        List.of(new AssembleLifecyclePipelineStage()),
                        List.of((context, logs) -> {
                            throw new AssertionError("analysis must not run backend");
                        }),
                        List.of());

        final var snapshot = pipeline.analyze(ctx, LogAggregator.empty());

        assertNotNull(snapshot.irBackend());
        assertTrue(
                snapshot.irBackend().getSyntheticFunctions().stream()
                        .anyMatch(fn ->
                                fn.kind() == IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER));
        assertEquals(
                "__prometeu.lifecycle.frame_wrapper$m0",
                snapshot.irBackend().getEntryPointCallableName());
        assertSame(
                ctx.irBackend.getLifecycleDeclaration(),
                snapshot.irBackend().getLifecycleDeclaration());
        assertNull(ctx.bytecodeBytes);
        assertNull(ctx.bytecodeArtifactPath);
        assertTrue(
                snapshot.diagnostics().stream()
                        .noneMatch(issue ->
                                LifecycleAssemblerService.INVALID_DECLARATION.equals(
                                        issue.getCode())));
    }

    @SuppressWarnings("unchecked")
    private static List<String> stageNames(final String fieldName) {
        try {
            final Field field = BuilderPipelineService.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            final var stages = (List<PipelineStage>) field.get(BuilderPipelineService.INSTANCE);
            return stages.stream().map(stage -> stage.getClass().getSimpleName()).toList();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("failed to inspect pipeline field " + fieldName, e);
        }
    }

    private static IRBackend validDeclaration() {
        final var span = new Span(new FileId(1), 1, 8);
        return IRBackend.builder()
                .entryPointCallableName("frame")
                .entryPointModuleId(new ModuleId(0))
                .modulePool(
                        ReadOnlyList.from(new ModuleReference("app", ReadOnlyList.from("main"))))
                .callableSignatures(
                        ReadOnlyList.from(
                                new CallableSignatureRef(
                                        new ModuleId(0), "frame", 0, "() -> unit")))
                .executableFunctions(
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction(
                                        new FileId(1),
                                        new ModuleId(0),
                                        "frame",
                                        new CallableId(0),
                                        1,
                                        8,
                                        0,
                                        0,
                                        0,
                                        1,
                                        ReadOnlyList.from(
                                                new IRBackendExecutableFunction.Instruction(
                                                        IRBackendExecutableFunction.InstructionKind
                                                                .RET,
                                                        "",
                                                        null,
                                                        null,
                                                        span)),
                                        span)))
                .lifecycleDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.from(
                                        new IRLifecycleModuleDeclaration(
                                                new ModuleId(0), ReadOnlyList.empty())),
                                null,
                                new IRLifecycleCallableReference(
                                        new ModuleId(0),
                                        new FileId(1),
                                        new CallableId(0),
                                        IRLifecycleCallableRole.FRAME_ROOT,
                                        span)))
                .build();
    }
}
