package p.studio.compiler.workspaces.stages;

import org.junit.jupiter.api.Test;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

import static org.junit.jupiter.api.Assertions.*;

class LowerToIRVMPipelineStageTest {

    @Test
    void validationMustPreserveOriginBeforeIrvmIsAssigned() {
        var span = new Span(new FileId(9), 12, 24);
        var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend = IRBackend.builder()
                .entryPointModuleId(new p.studio.compiler.source.identifiers.ModuleId(0))
                .modulePool(ReadOnlyList.from(new p.studio.compiler.source.tables.ModuleReference("fixture", ReadOnlyList.from("main"))))
                .executableFunctions(ReadOnlyList.from(new IRBackendExecutableFunction(
                        new FileId(9), new p.studio.compiler.source.identifiers.ModuleId(0), "main", new CallableId(1),
                        0, 30, 0, 0, 0, 1,
                        ReadOnlyList.from(new IRBackendExecutableFunction.Instruction(IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                                        p.studio.compiler.source.identifiers.ModuleId.none(), "", null, null, null, "1", null, null, null, span),
                                new IRBackendExecutableFunction.Instruction(IRBackendExecutableFunction.InstructionKind.RET,
                                        "", null, null, span)), new Span(new FileId(9), 0, 30))))
                .build();
        var issues = new LowerToIRVMPipelineStage().run(ctx, LogAggregator.empty());
        var issue = issues.asCollection().iterator().next();
        assertNull(ctx.irvm);
        assertEquals("MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT", issue.getCode());
        assertEquals(9, issue.getFileId());
        assertEquals(12, issue.getStart());
        assertEquals(6, issue.getPc());
        assertEquals("lowering-output", issue.getContext().verification().validationPoint());
        assertEquals("fixture:main", issue.getContext().verification().moduleName());
        assertEquals(java.util.Map.of("expectedHeight", 0, "actualHeight", 1), issue.getContext().parameters());
    }

    @Test
    void runMustFailWhenIrBackendIsMissing() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        final var stage = new LowerToIRVMPipelineStage();

        final var issues = stage.run(ctx, LogAggregator.empty());
        final var firstIssue = issues.asCollection().iterator().next();

        assertTrue(issues.hasErrors());
        assertEquals(1, issues.size());
        assertEquals("BACKEND_LOWER_TO_IRVM", firstIssue.getPhase());
        assertEquals("MARSHAL_FORMAT_STAGE_INPUT_MISSING", firstIssue.getCode());
    }

    @Test
    void runMustLowerExecutableFunctionsToIrvm() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend = IRBackend.builder()
                .entryPointModuleId(new p.studio.compiler.source.identifiers.ModuleId(0))
                .executableFunctions(ReadOnlyList.from(new IRBackendExecutableFunction(
                        new FileId(0),
                        new p.studio.compiler.source.identifiers.ModuleId(0),
                        "main",
                        new CallableId(1),
                        0,
                        10,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                Span.none())),
                        Span.none())))
                .build();
        final var stage = new LowerToIRVMPipelineStage();

        final var issues = stage.run(ctx, LogAggregator.empty());

        assertTrue(!issues.hasErrors());
        assertNotNull(ctx.irvm);
        assertEquals(1, ctx.irvm.module().functions().size());
    }

    @Test
    void runMustPropagateConfiguredVmProfileToLowering() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, ".", "experimental-v1"));
        ctx.irBackend = IRBackend.builder()
                .entryPointModuleId(new p.studio.compiler.source.identifiers.ModuleId(0))
                .executableFunctions(ReadOnlyList.from(new IRBackendExecutableFunction(
                        new FileId(0),
                        new p.studio.compiler.source.identifiers.ModuleId(0),
                        "main",
                        new CallableId(1),
                        0,
                        10,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                Span.none())),
                        Span.none())))
                .build();

        final var issues = new LowerToIRVMPipelineStage().run(ctx, LogAggregator.empty());

        assertFalse(issues.hasErrors());
        assertNotNull(ctx.irvm);
        assertEquals("experimental-v1", ctx.irvm.module().vmProfile());
    }

    @Test
    void runMustAttachSourceAttributionForLoweringFailure() {
        final var callSpan = new Span(new FileId(9), 12, 24);
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend = IRBackend.builder()
                .entryPointModuleId(new p.studio.compiler.source.identifiers.ModuleId(0))
                .executableFunctions(ReadOnlyList.from(new IRBackendExecutableFunction(
                        new FileId(9),
                        new p.studio.compiler.source.identifiers.ModuleId(0),
                        "main",
                        new CallableId(1),
                        10,
                        30,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                        p.studio.compiler.source.identifiers.ModuleId.none(),
                                        "missing",
                                        new CallableId(99),
                                        null,
                                        null,
                                        callSpan),
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        null,
                                        null,
                                        Span.none())),
                        new Span(new FileId(9), 10, 30))))
                .build();

        final var issues = new LowerToIRVMPipelineStage().run(ctx, LogAggregator.empty());
        final var firstIssue = issues.asCollection().iterator().next();

        assertTrue(issues.hasErrors());
        assertEquals("LOWER_IRVM_MISSING_CALLEE", firstIssue.getCode());
        assertEquals(9, firstIssue.getFileId());
        assertEquals(12, firstIssue.getStart());
        assertEquals(24, firstIssue.getEnd());
    }

    @Test
    void runMustRejectCallWhenStackDoesNotProvideDeclaredArgs() {
        final var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.irBackend = IRBackend.builder()
                .entryPointModuleId(new p.studio.compiler.source.identifiers.ModuleId(0))
                .registry(new IRRegistry(ReadOnlyList.from(new TypeDeclaration(TypeRef.builtin(0x10),null,new Builtin(0x10))),null))
                .executableFunctions(ReadOnlyList.from(
                        new IRBackendExecutableFunction(
                                new FileId(0),
                                new p.studio.compiler.source.identifiers.ModuleId(0),
                                "callee",
                                new CallableId(2),
                                0,
                                10,
                                1,
                                0,
                                0,
                                1,
                                ReadOnlyList.from(new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        null,
                                        null,
                                        Span.none())),
                                Span.none(), FunctionMetadata.ordinary(new Signature(ReadOnlyList.from(new NamedType(TypeRef.builtin(0x10),null)),null))),
                        new IRBackendExecutableFunction(
                                new FileId(0),
                                new p.studio.compiler.source.identifiers.ModuleId(0),
                                "main",
                                new CallableId(1),
                                0,
                                10,
                                0,
                                0,
                                0,
                                1,
                                ReadOnlyList.from(
                                        new IRBackendExecutableFunction.Instruction(
                                                IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                                p.studio.compiler.source.identifiers.ModuleId.none(),
                                                "callee",
                                                new CallableId(2),
                                                null,
                                                null,
                                                1,
                                                0,
                                                Span.none()),
                                        new IRBackendExecutableFunction.Instruction(
                                                IRBackendExecutableFunction.InstructionKind.RET,
                                                "",
                                                null,
                                                null,
                                                Span.none())),
                                Span.none())))
                .build();

        final var issues = new LowerToIRVMPipelineStage().run(ctx, LogAggregator.empty());
        final var firstIssue = issues.asCollection().iterator().next();

        assertTrue(issues.hasErrors());
        assertEquals("MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW", firstIssue.getCode());
    }
}
