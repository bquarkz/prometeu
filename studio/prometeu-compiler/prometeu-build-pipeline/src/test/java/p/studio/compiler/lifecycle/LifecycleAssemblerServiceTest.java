package p.studio.compiler.lifecycle;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRGlobal;
import p.studio.compiler.models.IRGlobalOrigin;
import p.studio.compiler.models.IRGlobalVisibility;
import p.studio.compiler.models.IRHiddenGlobalKind;
import p.studio.compiler.models.IRLifecycleCallableReference;
import p.studio.compiler.models.IRLifecycleCallableRole;
import p.studio.compiler.models.IRLifecycleDeclaration;
import p.studio.compiler.models.IRLifecycleModuleDeclaration;
import p.studio.compiler.models.IRSyntheticCallableKind;
import p.studio.compiler.models.IRSyntheticFunction;
import p.studio.compiler.models.IRSyntheticOrigin;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

class LifecycleAssemblerServiceTest {
    @Test
    void neutralHostBootstrapRunsAfterInitializersBeforeGuardAndFrame() {
        final var original = declarativeBackend().getLifecycleDeclaration();
        final var request =
                new IRBackendExecutableFunction.HostCallMetadata(
                        "neutral-provider", "prepare", 7, 0, 1);
        final var backend =
                backendWithDeclaration(
                        new IRLifecycleDeclaration(
                                original.modules(),
                                original.projectInit(),
                                original.frameRoot(),
                                ReadOnlyList.from(request)));
        final var issues = BuildingIssueSink.empty();
        final var assembled = new LifecycleAssemblerService().assemble(backend, issues);
        assertFalse(issues.hasErrors(), issues.asCollection().toString());
        final var instructions =
                executable(assembled, assembled.getEntryPointCallableName()).instructions();
        int index = -1;
        for (int i = 0; i < instructions.size(); i++) {
            if (instructions.get(i).kind() == IRBackendExecutableFunction.InstructionKind.CALL_HOST)
                index = i;
        }
        assertTrue(index > 0);
        assertEquals(request, instructions.get(index).hostCall());
        assertEquals(
                IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                instructions.get(index - 1).kind());
        assertEquals(
                IRBackendExecutableFunction.InstructionKind.POP,
                instructions.get(index + 1).kind());
        assertEquals(
                IRBackendExecutableFunction.InstructionKind.SET_GLOBAL,
                instructions.get(index + 3).kind());
        assertEquals(
                IRBackendExecutableFunction.InstructionKind.LABEL,
                instructions.get(index + 4).kind());
        assertEquals("frame", instructions.get(index + 5).calleeCallableName());
    }

    @Test
    void assembleMustMaterializeNeutralLifecycleArtifactsInDeclaredOrder() {
        final var backend = declarativeBackend();
        final var issues = BuildingIssueSink.empty();

        final var assembled = new LifecycleAssemblerService().assemble(backend, issues);

        assertFalse(issues.hasErrors(), issues.asCollection().toString());
        assertSame(backend.getLifecycleDeclaration(), assembled.getLifecycleDeclaration());
        assertEquals(
                "__prometeu.lifecycle.frame_wrapper$m1", assembled.getEntryPointCallableName());
        assertEquals(1, assembled.getEntryPointModuleId().getIndex());
        assertTrue(
                assembled.getSyntheticFunctions().stream()
                        .anyMatch(fn ->
                                fn.kind() == IRSyntheticCallableKind.MODULE_INIT
                                        && "__prometeu.lifecycle.module_init$m0"
                                                .equals(fn.callableName())));
        assertTrue(
                assembled.getSyntheticFunctions().stream()
                        .anyMatch(fn ->
                                fn.kind() == IRSyntheticCallableKind.PROJECT_INIT
                                        && "__prometeu.lifecycle.project_init$m1"
                                                .equals(fn.callableName())));
        assertTrue(
                assembled.getSyntheticFunctions().stream()
                        .anyMatch(fn ->
                                fn.kind() == IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER
                                        && "__prometeu.lifecycle.frame_wrapper$m1"
                                                .equals(fn.callableName())));
        assertTrue(
                assembled.getGlobals().stream()
                        .anyMatch(global ->
                                global.hiddenKind() == IRHiddenGlobalKind.BOOT_GUARD
                                        && global.isHidden()
                                        && "__prometeu.lifecycle.boot_guard$m1"
                                                .equals(global.name())));
        assertTrue(
                assembled.getSyntheticFunctions().stream()
                        .noneMatch(fn -> fn.callableName().contains("__pbs.")));
        assertTrue(
                assembled.getGlobals().stream()
                        .noneMatch(global -> global.name().contains("__pbs.")));

        final var wrapper = executable(assembled, "__prometeu.lifecycle.frame_wrapper$m1");
        final var calledNames =
                wrapper.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList();
        assertEquals(
                List.of(
                        "__prometeu.lifecycle.module_init$m0",
                        "__prometeu.lifecycle.module_init$m1",
                        "__prometeu.lifecycle.project_init$m1",
                        "frame"),
                calledNames);
        assertEquals(
                1,
                calledNames.stream()
                        .filter("__prometeu.lifecycle.project_init$m1"::equals)
                        .count());
        assertEquals(
                IRBackendExecutableFunction.InstructionKind.RET,
                wrapper.instructions().getLast().kind());

        final var moduleInit = executable(assembled, "__prometeu.lifecycle.module_init$m0");
        assertEquals(
                List.of("file_init_dep"),
                moduleInit.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList());
        final var hostModuleInit = executable(assembled, "__prometeu.lifecycle.module_init$m1");
        assertEquals(
                List.of("file_init_host"),
                hostModuleInit.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList());
    }

    @Test
    void assembleMustInvokeProjectInitExactlyOnceAndExcludeItFromFileInit() {
        final var assembled =
                new LifecycleAssemblerService()
                        .assemble(declarativeBackend(), BuildingIssueSink.empty());
        final var wrapperCalls =
                executable(assembled, assembled.getEntryPointCallableName()).instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList();
        final var fileInitCalls =
                executable(assembled, "file_init_host").instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList();

        assertEquals(
                1,
                wrapperCalls.stream()
                        .filter("__prometeu.lifecycle.project_init$m1"::equals)
                        .count());
        assertTrue(wrapperCalls.contains("frame"));
        assertTrue(fileInitCalls.stream().noneMatch("boot"::equals));
        final var projectInitWrapper =
                executable(assembled, "__prometeu.lifecycle.project_init$m1");
        assertEquals(
                List.of("boot"),
                projectInitWrapper.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList());
    }

    @Test
    void assembleMustNoOpWhenLifecycleDeclarationIsAbsent() {
        final var backend =
                IRBackend.builder()
                        .entryPointCallableName("main")
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(ReadOnlyList.from(fn("main", 0, 0, 0, span(1))))
                        .callableSignatures(
                                ReadOnlyList.from(
                                        new CallableSignatureRef(
                                                new ModuleId(0), "main", 0, "() -> unit")))
                        .build();
        final var issues = BuildingIssueSink.empty();

        final var assembled = new LifecycleAssemblerService().assemble(backend, issues);

        assertFalse(issues.hasErrors());
        assertSame(backend, assembled);
        assertNull(assembled.getLifecycleDeclaration());
        assertTrue(assembled.getSyntheticFunctions().isEmpty());
    }

    @Test
    void assembleMustRejectMissingFrameRootWithoutRepair() {
        final var backend =
                backendWithDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.from(
                                        new IRLifecycleModuleDeclaration(
                                                new ModuleId(0), ReadOnlyList.empty())),
                                null,
                                null));
        final var issues = BuildingIssueSink.empty();

        final var assembled = new LifecycleAssemblerService().assemble(backend, issues);

        assertTrue(issues.hasErrors());
        assertSame(backend, assembled);
        assertEquals(LifecycleAssemblerService.INVALID_DECLARATION, firstCode(issues));
        assertTrue(firstMessage(issues).contains("frame root"));
    }

    @Test
    void assembleMustRejectUnresolvedCallableIds() {
        final var backend =
                backendWithDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.empty(),
                                null,
                                reference(0, 1, 99, IRLifecycleCallableRole.FRAME_ROOT, span(3))));
        final var issues = BuildingIssueSink.empty();

        new LifecycleAssemblerService().assemble(backend, issues);

        assertTrue(issues.hasErrors());
        assertTrue(firstMessage(issues).contains("unresolved lifecycle callable id"));
    }

    @Test
    void assembleMustRejectIncompatibleRoles() {
        final var backend =
                backendWithDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.empty(),
                                null,
                                reference(0, 1, 2, IRLifecycleCallableRole.PROJECT_INIT, span(3))));
        final var issues = BuildingIssueSink.empty();

        new LifecycleAssemblerService().assemble(backend, issues);

        assertTrue(issues.hasErrors());
        assertTrue(firstMessage(issues).contains("incompatible lifecycle role"));
    }

    @Test
    void assembleMustRejectMissingOrigin() {
        final var backend =
                backendWithDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.empty(),
                                null,
                                reference(
                                        0, 1, 2, IRLifecycleCallableRole.FRAME_ROOT, Span.none())));
        final var issues = BuildingIssueSink.empty();

        new LifecycleAssemblerService().assemble(backend, issues);

        assertTrue(issues.hasErrors());
        assertTrue(firstMessage(issues).contains("origin is missing"));
    }

    @Test
    void assembleMustRejectPreMaterializedDerivedArtifacts() {
        final var backend =
                declarativeBackend(
                        new IRSyntheticFunction(
                                new ModuleId(1),
                                "already_wrapped",
                                IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER,
                                new IRSyntheticOrigin(new FileId(2), "frame", span(2))));
        final var issues = BuildingIssueSink.empty();

        final var assembled = new LifecycleAssemblerService().assemble(backend, issues);

        assertTrue(issues.hasErrors());
        assertSame(backend, assembled);
        assertTrue(firstMessage(issues).contains("pre-materialized lifecycle artifact"));
    }

    @Test
    void assembleMustRejectDuplicateModuleContributions() {
        final var module =
                new IRLifecycleModuleDeclaration(
                        new ModuleId(0),
                        ReadOnlyList.from(
                                reference(
                                        0,
                                        1,
                                        0,
                                        IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                                        span(1))));
        final var backend =
                backendWithDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.from(module, module),
                                reference(1, 2, 3, IRLifecycleCallableRole.PROJECT_INIT, span(2)),
                                reference(1, 2, 2, IRLifecycleCallableRole.FRAME_ROOT, span(2))));
        final var issues = BuildingIssueSink.empty();

        new LifecycleAssemblerService().assemble(backend, issues);

        assertTrue(issues.hasErrors());
        assertTrue(firstMessage(issues).contains("duplicate lifecycle module"));
    }

    @Test
    void assembleMustRejectNullBackend() {
        final var issues = BuildingIssueSink.empty();

        final var assembled = new LifecycleAssemblerService().assemble(null, issues);

        assertNull(assembled);
        assertTrue(issues.hasErrors());
        assertEquals(
                LifecycleAssemblerService.PHASE,
                issues.asCollection().iterator().next().getPhase());
    }

    private static IRBackend declarativeBackend(final IRSyntheticFunction... extraSynthetics) {
        return declarativeBackend(null, extraSynthetics);
    }

    private static IRBackend backendWithDeclaration(final IRLifecycleDeclaration declaration) {
        return declarativeBackend(declaration);
    }

    private static IRBackend declarativeBackend(
            final IRLifecycleDeclaration declarationOverride,
            final IRSyntheticFunction... extraSynthetics) {
        final var depSpan = span(1);
        final var hostSpan = span(2);
        final var synthetics = new ArrayList<IRSyntheticFunction>();
        synthetics.add(
                new IRSyntheticFunction(
                        new ModuleId(0),
                        "file_init_dep",
                        IRSyntheticCallableKind.FILE_INIT_FRAGMENT,
                        new IRSyntheticOrigin(new FileId(1), "warmup", depSpan)));
        synthetics.add(
                new IRSyntheticFunction(
                        new ModuleId(1),
                        "file_init_host",
                        IRSyntheticCallableKind.FILE_INIT_FRAGMENT,
                        new IRSyntheticOrigin(new FileId(2), "boot", hostSpan)));
        synthetics.addAll(Arrays.asList(extraSynthetics));
        final var declaration =
                declarationOverride != null
                        ? declarationOverride
                        : new IRLifecycleDeclaration(
                                ReadOnlyList.from(
                                        new IRLifecycleModuleDeclaration(
                                                new ModuleId(0),
                                                ReadOnlyList.from(
                                                        reference(
                                                                0,
                                                                1,
                                                                0,
                                                                IRLifecycleCallableRole
                                                                        .FILE_INIT_FRAGMENT,
                                                                depSpan))),
                                        new IRLifecycleModuleDeclaration(
                                                new ModuleId(1),
                                                ReadOnlyList.from(
                                                        reference(
                                                                1,
                                                                2,
                                                                1,
                                                                IRLifecycleCallableRole
                                                                        .FILE_INIT_FRAGMENT,
                                                                hostSpan)))),
                                reference(1, 2, 3, IRLifecycleCallableRole.PROJECT_INIT, hostSpan),
                                reference(1, 2, 2, IRLifecycleCallableRole.FRAME_ROOT, hostSpan));
        return IRBackend.builder()
                .entryPointCallableName("frame")
                .entryPointModuleId(new ModuleId(1))
                .modulePool(
                        ReadOnlyList.from(
                                new ModuleReference("app", ReadOnlyList.from("zzz")),
                                new ModuleReference("app", ReadOnlyList.from("aaa"))))
                .callableSignatures(
                        ReadOnlyList.from(
                                new CallableSignatureRef(
                                        new ModuleId(0), "file_init_dep", 0, "() -> unit"),
                                new CallableSignatureRef(
                                        new ModuleId(1), "file_init_host", 0, "() -> unit"),
                                new CallableSignatureRef(new ModuleId(1), "frame", 0, "() -> unit"),
                                new CallableSignatureRef(new ModuleId(1), "boot", 0, "() -> unit")))
                .executableFunctions(
                        ReadOnlyList.from(
                                fn("file_init_dep", 1, 0, 0, depSpan),
                                fn("file_init_host", 2, 1, 1, hostSpan),
                                fn("frame", 2, 1, 2, hostSpan),
                                fn("boot", 2, 1, 3, hostSpan)))
                .syntheticFunctions(ReadOnlyList.wrap(synthetics))
                .globals(
                        ReadOnlyList.from(
                                new IRGlobal(
                                        new FileId(1),
                                        new ModuleId(0),
                                        "SCORE",
                                        "int",
                                        0,
                                        IRGlobalVisibility.MODULE,
                                        false,
                                        IRHiddenGlobalKind.NONE,
                                        new IRGlobalOrigin(
                                                new FileId(1),
                                                new ModuleId(0),
                                                "SCORE",
                                                depSpan,
                                                "SCORE"),
                                        depSpan)))
                .lifecycleDeclaration(declaration)
                .build();
    }

    private static IRLifecycleCallableReference reference(
            final int moduleId,
            final int fileId,
            final int callableId,
            final IRLifecycleCallableRole role,
            final Span origin) {
        return new IRLifecycleCallableReference(
                new ModuleId(moduleId),
                new FileId(fileId),
                new CallableId(callableId),
                role,
                origin);
    }

    private static IRBackendExecutableFunction fn(
            final String name,
            final int fileId,
            final int moduleId,
            final int callableId,
            final Span span) {
        return new IRBackendExecutableFunction(
                new FileId(fileId),
                new ModuleId(moduleId),
                name,
                new CallableId(callableId),
                (int) span.getStart(),
                (int) span.getEnd(),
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

    private static IRBackendExecutableFunction executable(
            final IRBackend backend, final String name) {
        return backend.getExecutableFunctions().stream()
                .filter(function -> name.equals(function.callableName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing executable " + name));
    }

    private static Span span(final int fileId) {
        return new Span(new FileId(fileId), 4, 16);
    }

    private static String firstCode(final BuildingIssueSink issues) {
        return issues.asCollection().iterator().next().getCode();
    }

    private static String firstMessage(final BuildingIssueSink issues) {
        return issues.asCollection().iterator().next().getMessage();
    }
}
