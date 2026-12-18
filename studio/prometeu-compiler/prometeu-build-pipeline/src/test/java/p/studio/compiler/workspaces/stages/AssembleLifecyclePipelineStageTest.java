package p.studio.compiler.workspaces.stages;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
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
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class AssembleLifecyclePipelineStageTest {

    @Test
    void runMustAssignAssembledBackendOnSuccess() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend = validDeclaration();
        final var original = ctx.irBackend;

        final var issues = new AssembleLifecyclePipelineStage().run(ctx, LogAggregator.empty());

        assertFalse(issues.hasErrors(), issues.asCollection().toString());
        assertNotSame(original, ctx.irBackend);
        assertTrue(
                ctx.irBackend.getSyntheticFunctions().stream()
                        .anyMatch(fn ->
                                fn.kind() == IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER));
        assertEquals(original.getLifecycleDeclaration(), ctx.irBackend.getLifecycleDeclaration());
        assertNull(ctx.bytecodeBytes);
    }

    @Test
    void runMustKeepOriginalBackendAndReportStructuralErrors() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointCallableName("frame")
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(fn("frame", 0, 0)))
                        .callableSignatures(
                                ReadOnlyList.from(
                                        new CallableSignatureRef(
                                                new ModuleId(0), "frame", 0, "() -> unit")))
                        .lifecycleDeclaration(
                                new IRLifecycleDeclaration(ReadOnlyList.empty(), null, null))
                        .build();
        final var original = ctx.irBackend;

        final var issues = new AssembleLifecyclePipelineStage().run(ctx, LogAggregator.empty());

        assertTrue(issues.hasErrors());
        assertSame(original, ctx.irBackend);
        assertEquals(
                LifecycleAssemblerService.INVALID_DECLARATION,
                issues.asCollection().iterator().next().getCode());
        assertEquals(
                LifecycleAssemblerService.PHASE,
                issues.asCollection().iterator().next().getPhase());
    }

    @Test
    void runMustNoOpForDeliberatelyNonExecutableHandoff() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointCallableName("main")
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(fn("main", 0, 0)))
                        .build();
        final var original = ctx.irBackend;

        final var issues = new AssembleLifecyclePipelineStage().run(ctx, LogAggregator.empty());

        assertFalse(issues.hasErrors());
        assertSame(original, ctx.irBackend);
        assertTrue(ctx.irBackend.getSyntheticFunctions().isEmpty());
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
                .executableFunctions(ReadOnlyList.from(fn("frame", 0, 0)))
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

    private static IRBackendExecutableFunction fn(
            final String name, final int moduleId, final int callableId) {
        final var span = new Span(new FileId(1), 1, 8);
        return new IRBackendExecutableFunction(
                new FileId(1),
                new ModuleId(moduleId),
                name,
                new CallableId(callableId),
                1,
                8,
                0,
                0,
                0,
                1,
                ReadOnlyList.from(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                span)),
                span);
    }
}
