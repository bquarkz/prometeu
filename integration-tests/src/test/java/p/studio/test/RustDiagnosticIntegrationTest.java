package p.studio.test;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.Builtin;
import p.studio.compiler.models.registry.IRRegistry.NamedType;
import p.studio.compiler.models.registry.IRRegistry.Signature;
import p.studio.compiler.models.registry.IRRegistry.TypeDeclaration;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class RustDiagnosticIntegrationTest {
    @TempDir Path temp;

    @Test
    void directCallUnderflowRetainsCodeFactsAndSource() {
        var executable = Path.of(System.getProperty("prometeu.test.rustBackendExecutable"));
        var span = new Span(new FileId(0), 2, 4);
        var integer = IRRegistry.TypeRef.builtin(0x10);
        var signature = new Signature(ReadOnlyList.from(new NamedType(integer, null)), null);
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(new TypeDeclaration(integer, null, new Builtin(0x10))),
                        null);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var callee =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "callee",
                        new CallableId(2),
                        0,
                        4,
                        1,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span,
                        IRRegistry.FunctionMetadata.ordinary(signature));
        var call =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                        ModuleId.none(),
                        "callee",
                        new CallableId(2),
                        null,
                        null,
                        1,
                        0,
                        span);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(1),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(call, ret),
                        span);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .registry(registry)
                        .executableFunctions(ReadOnlyList.from(callee, main))
                        .build();
        var issue =
                new RustBackendPipelineStage(executable)
                        .run(ctx, LogAggregator.with(s -> {}))
                        .asCollection()
                        .iterator()
                        .next();
        assertEquals("MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW", issue.getCode());
        assertEquals(1, issue.getContext().parameters().get("requiredHeight"));
        assertEquals(0, issue.getContext().parameters().get("actualHeight"));
        assertEquals(0, issue.getPc());
        assertEquals(2, issue.getStart());
        assertEquals("source", issue.getContext().attribution().originKind());
    }

    @Test
    void admissionDiagnosticsReachPipelineWithSourceAndGeneratedContext() {
        var executable = System.getProperty("prometeu.test.rustBackendExecutable");
        assertNotNull(executable, "Set -PrustBackendExecutable to the Rust compiler executable");
        for (boolean generated : List.of(false, true))
            for (boolean loweringFailure : List.of(false, true)) {
                var source = new Span(new FileId(0), 2, 4);
                var anchor = new Span(new FileId(0), 10, 14);
                var get =
                        loweringFailure
                                ? new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.POP,
                                        "",
                                        null,
                                        null,
                                        source)
                                : new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.GET_GLOBAL,
                                        "",
                                        null,
                                        null,
                                        null,
                                        999,
                                        null,
                                        source);
                var ret =
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.RET,
                                "",
                                null,
                                null,
                                source);
                var facts = new LinkedHashMap<String, Object>();
                facts.put("explanation", "retained");
                facts.put("missing", null);
                var main =
                        new IRBackendExecutableFunction(
                                new FileId(0),
                                new ModuleId(0),
                                "main",
                                new CallableId(19),
                                0,
                                4,
                                0,
                                0,
                                0,
                                1,
                                ReadOnlyList.from(get, ret),
                                source,
                                IRRegistry.FunctionMetadata.empty(),
                                facts);
                var graph =
                        IRBackend.builder()
                                .entryPointModuleId(new ModuleId(0))
                                .executableFunctions(ReadOnlyList.from(main));
                if (generated)
                    graph.syntheticFunctions(
                            ReadOnlyList.from(
                                    new IRSyntheticFunction(
                                            new ModuleId(0),
                                            "main",
                                            IRSyntheticCallableKind.MODULE_INIT,
                                            new IRSyntheticOrigin(new FileId(0), "main", anchor))));
                var ctx =
                        BuilderPipelineContext.fromConfig(
                                new BuilderPipelineConfig(false, temp.toString()));
                ctx.irBackend = graph.build();
                var issues =
                        new RustBackendPipelineStage(Path.of(executable))
                                .run(ctx, LogAggregator.with(s -> {}));
                assertTrue(issues.hasErrors());
                var issue = issues.asCollection().iterator().next();
                assertEquals(
                        loweringFailure
                                ? "MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW"
                                : "LOWER_IRVM_INVALID_EXECUTABLE_GRAPH",
                        issue.getCode());
                assertEquals(loweringFailure ? 0 : null, issue.getPc());
                assertEquals(generated ? 10 : 2, issue.getStart());
                var attribution = issue.getContext().attribution();
                assertEquals(generated ? "generated" : "source", attribution.originKind());
                assertEquals(generated ? "context" : "detection", attribution.role());
                var raw = (Map<?, ?>) issue.getContext().enrichment().get("rustDiagnostic");
                assertEquals("main", raw.get("function_name"));
                assertTrue(raw.containsKey("pc"));
                assertEquals(loweringFailure ? 0 : null, raw.get("pc"));
                var entries = (List<?>) raw.get("semantic_facts");
                assertTrue(
                        entries.stream()
                                .map(e -> (Map<?, ?>) e)
                                .anyMatch(e ->
                                        e.get("key").equals("explanation")
                                                && ((Map<?, ?>) e.get("value"))
                                                        .get("value")
                                                        .equals("retained")));
                assertTrue(
                        entries.stream()
                                .map(e -> (Map<?, ?>) e)
                                .anyMatch(e ->
                                        e.get("key").equals("missing")
                                                && ((Map<?, ?>) e.get("value"))
                                                        .get("kind")
                                                        .equals("null")));
            }
    }

    @Test
    void lifecycleOriginRemainsContextAcrossRealCli() {
        var executable = System.getProperty("prometeu.test.rustBackendExecutable");
        assertNotNull(executable);
        var span = new Span(new FileId(0), 2, 4);
        var origin = new Span(new FileId(0), 12, 18);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span);
        var synthetic =
                new IRSyntheticFunction(
                        new ModuleId(0),
                        "main",
                        IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER,
                        new IRSyntheticOrigin(new FileId(0), "main", span));
        var guard =
                new IRGlobal(
                        new FileId(0),
                        new ModuleId(0),
                        "boot",
                        "bool",
                        0,
                        IRGlobalVisibility.MODULE,
                        true,
                        IRHiddenGlobalKind.BOOT_GUARD,
                        new IRGlobalOrigin(new FileId(0), new ModuleId(0), "main", span, "boot"),
                        span);
        var missing =
                new IRLifecycleCallableReference(
                        new ModuleId(0),
                        new FileId(0),
                        new CallableId(999),
                        IRLifecycleCallableRole.FRAME_ROOT,
                        origin);
        var lifecycle = new IRLifecycleDeclaration(ReadOnlyList.empty(), null, missing);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .syntheticFunctions(ReadOnlyList.from(synthetic))
                        .globals(ReadOnlyList.from(guard))
                        .lifecycleDeclaration(lifecycle)
                        .build();
        var issues =
                new RustBackendPipelineStage(Path.of(executable))
                        .run(ctx, LogAggregator.with(s -> {}));
        var issue = issues.asCollection().iterator().next();
        assertEquals("reference", issue.getCode());
        assertEquals(12, issue.getStart());
        assertEquals(18, issue.getEnd());
        assertNull(issue.getPc());
        assertEquals("source", issue.getContext().attribution().originKind());
        assertEquals("context", issue.getContext().attribution().role());
        assertEquals("function", issue.getContext().attribution().locationKind());
    }

    @Test
    void returnShapeFailureRetainsTypedHeightsAndPcAcrossCli() {
        var executable = System.getProperty("prometeu.test.rustBackendExecutable");
        assertNotNull(executable);
        var span = new Span(new FileId(0), 2, 4);
        var push =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                        ModuleId.none(),
                        "",
                        null,
                        null,
                        null,
                        "1",
                        null,
                        null,
                        null,
                        span);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(push, ret),
                        span);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .modulePool(
                                ReadOnlyList.from(
                                        new ModuleReference("fixture", ReadOnlyList.from("main"))))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        var issue =
                new RustBackendPipelineStage(Path.of(executable))
                        .run(ctx, LogAggregator.with(s -> {}))
                        .asCollection()
                        .iterator()
                        .next();
        assertEquals("MARSHAL_VERIFY_PRECHECK_BAD_RET_STACK_HEIGHT", issue.getCode());
        assertEquals(
                "compiler.verify.ret-stack-height", issue.getContext().enrichment().get("checkId"));
        assertEquals(6, issue.getPc());
        assertEquals(0, issue.getFunctionIndex());
        assertEquals("lowering-output", issue.getContext().verification().validationPoint());
        assertEquals("fixture:main", issue.getContext().verification().moduleName());
        assertEquals("irvm-function", issue.getContext().verification().pcSpace());
        assertEquals(0, issue.getContext().parameters().get("expectedHeight"));
        assertEquals(1, issue.getContext().parameters().get("actualHeight"));
        assertEquals("source", issue.getContext().attribution().originKind());
    }

    @Test
    void configuredExperimentalProfileCompilesAndMissingCalleeHasSource() {
        var executable = Path.of(System.getProperty("prometeu.test.rustBackendExecutable"));
        var span = new Span(new FileId(0), 2, 4);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString(), "experimental-v1"));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        var stage = new RustBackendPipelineStage(executable);
        assertFalse(stage.run(ctx, LogAggregator.with(s -> {})).hasErrors());
        assertTrue(ctx.bytecodeBytes.length > 0);
        var call =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                        ModuleId.none(),
                        "missing",
                        new CallableId(99),
                        null,
                        null,
                        span);
        main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(call, ret),
                        span);
        ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        var issue = stage.run(ctx, LogAggregator.with(s -> {})).asCollection().iterator().next();
        assertEquals("LOWER_IRVM_MISSING_CALLEE", issue.getCode());
        assertTrue(issue.getMessage().contains("missing callee"));
        assertEquals(2, issue.getStart());
        assertEquals("source", issue.getContext().attribution().originKind());
        assertNull(issue.getPc());
        var needsArgument =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_HOST,
                        "",
                        new IRBackendExecutableFunction.HostCallMetadata(
                                "host", "consume", 1, 1, 0),
                        null,
                        span);
        main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(needsArgument, ret),
                        span);
        ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        issue = stage.run(ctx, LogAggregator.with(s -> {})).asCollection().iterator().next();
        assertEquals("MARSHAL_VERIFY_PRECHECK_STACK_UNDERFLOW", issue.getCode());
        assertEquals(1, issue.getContext().parameters().get("requiredHeight"));
        assertEquals(0, issue.getContext().parameters().get("actualHeight"));
        assertTrue(issue.getMessage().contains("stack underflow"));
        assertEquals(0, issue.getPc());
    }

    @Test
    void realEmitterResourceRefusalKeepsTypedLimit() {
        var executable = Path.of(System.getProperty("prometeu.test.rustBackendExecutable"));
        var span = new Span(new FileId(0), 2, 4);
        var host =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_HOST,
                        "",
                        new IRBackendExecutableFunction.HostCallMetadata(
                                "x".repeat(65536), "call", 1, 0, 0),
                        null,
                        span);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(host, ret),
                        span);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        var issue =
                new RustBackendPipelineStage(executable)
                        .run(ctx, LogAggregator.with(s -> {}))
                        .asCollection()
                        .iterator()
                        .next();
        assertEquals("resource_limit", issue.getCode());
        assertEquals(FailureKind.UNKNOWN, issue.getContext().failureKind());
        assertEquals("RUST_BACKEND", issue.getContext().stageId());
        var parameters = issue.getContext().parameters();
        assertTrue(parameters.get("resource") instanceof String);
        assertTrue(
                ((Number) parameters.get("actual")).longValue()
                        > ((Number) parameters.get("limit")).longValue());
    }

    @Test
    void joinFailureUsesTargetAndKeepsHeightsThroughRealCli() {
        var executable = Path.of(System.getProperty("prometeu.test.rustBackendExecutable"));
        var source = new Span(new FileId(0), 2, 4);
        var target = new Span(new FileId(0), 12, 14);
        var push =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                        ModuleId.none(),
                        "",
                        null,
                        null,
                        null,
                        "1",
                        null,
                        null,
                        null,
                        source);
        var conditional =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE,
                        ModuleId.none(),
                        "",
                        null,
                        null,
                        null,
                        "",
                        "join",
                        null,
                        null,
                        source);
        var label =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.LABEL,
                        ModuleId.none(),
                        "",
                        null,
                        null,
                        null,
                        "join",
                        "",
                        null,
                        null,
                        target);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, target);
        var facts = new LinkedHashMap<String, Object>();
        facts.put("missing", null);
        facts.put("explanation", "retained");
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        20,
                        0,
                        0,
                        0,
                        2,
                        ReadOnlyList.from(push, conditional, push, label, ret),
                        source,
                        IRRegistry.FunctionMetadata.empty(),
                        facts);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        var issue =
                new RustBackendPipelineStage(executable)
                        .run(ctx, LogAggregator.with(s -> {}))
                        .asCollection()
                        .iterator()
                        .next();
        assertEquals("MARSHAL_VERIFY_PRECHECK_STACK_MISMATCH_JOIN", issue.getCode());
        assertEquals(18, issue.getPc());
        assertEquals(12, issue.getStart());
        assertEquals(0, issue.getContext().parameters().get("existingHeight"));
        assertEquals(1, issue.getContext().parameters().get("incomingHeight"));
        assertEquals(
                "compiler.verify.join-stack-height",
                issue.getContext().enrichment().get("checkId"));
        var semantics = (Map<?, ?>) issue.getContext().enrichment().get("semanticContext");
        var observed = (Map<?, ?>) semantics.get("facts");
        assertTrue(observed.containsKey("missing"));
        assertTrue(observed.containsKey("explanation"));
        assertNotNull(issue.getContext().enrichment().get("explanation"));
    }

    @Test
    void missingInstructionSpanRetainsOnlyRelatedFunctionContext() {
        var executable = Path.of(System.getProperty("prometeu.test.rustBackendExecutable"));
        var functionSpan = new Span(new FileId(0), 2, 4);
        var pop =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.POP,
                        "",
                        null,
                        null,
                        Span.none());
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET,
                        "",
                        null,
                        null,
                        Span.none());
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(pop, ret),
                        functionSpan);
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, temp.toString()));
        ctx.irBackend =
                IRBackend.builder()
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(main))
                        .build();
        var issue =
                new RustBackendPipelineStage(executable)
                        .run(ctx, LogAggregator.with(s -> {}))
                        .asCollection()
                        .iterator()
                        .next();
        assertEquals("unknown", issue.getContext().attribution().originKind());
        assertNull(issue.getSourceSpan());
        assertNull(issue.getStart());
        assertEquals(1, issue.getRelated().size());
        assertEquals("function", issue.getRelated().get(0).getRelation());
        assertEquals("context", issue.getRelated().get(0).getRole());
        assertEquals(2, issue.getRelated().get(0).getSpan().getStart());
    }
}
