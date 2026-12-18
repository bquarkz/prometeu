package p.studio.compiler.lifecycle;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.utilities.structures.ReadOnlyList;

public final class LifecycleAssemblerService {
    public static final String PHASE = "lifecycle-assembly";
    public static final String INVALID_DECLARATION = "COMMON_LIFECYCLE_INVALID_DECLARATION";

    public IRBackend assemble(final IRBackend backend, final BuildingIssueSink issues) {
        if (backend == null) {
            report(issues, null, "IRBackend is required for lifecycle assembly");
            return null;
        }
        final var declaration = backend.getLifecycleDeclaration();
        if (declaration == null) {
            return backend;
        }
        if (!validate(backend, declaration, issues)) {
            return backend;
        }

        final var callableSignatures = new ArrayList<>(backend.getCallableSignatures().asList());
        final var executableFunctions = new ArrayList<>(backend.getExecutableFunctions().asList());
        final var syntheticFunctions = new ArrayList<>(backend.getSyntheticFunctions().asList());
        final var globals = new ArrayList<>(backend.getGlobals().asList());
        final var moduleInitCallableIds = new LinkedHashMap<ModuleId, CallableId>();

        for (final var module : declaration.modules()) {
            if (module.fileInitFragments().isEmpty()) {
                continue;
            }
            final var moduleId = module.moduleId();
            final var moduleInitName = moduleInitCallableName(moduleId);
            final var moduleInitCallableId = new CallableId(callableSignatures.size());
            callableSignatures.add(
                    new CallableSignatureRef(moduleId, moduleInitName, 0, "() -> unit"));
            moduleInitCallableIds.put(moduleId, moduleInitCallableId);

            final var instructions = new ArrayList<IRBackendExecutableFunction.Instruction>();
            IRBackendExecutableFunction anchor = null;
            for (final var fragment : module.fileInitFragments()) {
                final var executable = resolveExecutable(backend, fragment);
                instructions.add(callInstruction(executable, fragment.origin()));
                anchor = executable;
            }
            instructions.add(retInstruction(anchor.span()));
            executableFunctions.add(
                    new IRBackendExecutableFunction(
                            anchor.fileId(),
                            moduleId,
                            moduleInitName,
                            moduleInitCallableId,
                            anchor.sourceStart(),
                            anchor.sourceEnd(),
                            0,
                            0,
                            0,
                            1,
                            ReadOnlyList.wrap(instructions),
                            anchor.span()));
            syntheticFunctions.add(
                    new IRSyntheticFunction(
                            moduleId,
                            moduleInitName,
                            IRSyntheticCallableKind.MODULE_INIT,
                            new IRSyntheticOrigin(
                                    anchor.fileId(), anchor.callableName(), anchor.span())));
        }

        final var frameExecutable = resolveExecutable(backend, declaration.frameRoot());
        final var entryPointModuleId = frameExecutable.moduleId();

        CallableId projectInitCallableId = null;
        if (declaration.projectInit() != null) {
            final var projectInitTarget = resolveExecutable(backend, declaration.projectInit());
            final var projectInitName = projectInitCallableName(entryPointModuleId);
            projectInitCallableId = new CallableId(callableSignatures.size());
            callableSignatures.add(
                    new CallableSignatureRef(entryPointModuleId, projectInitName, 0, "() -> unit"));
            executableFunctions.add(
                    new IRBackendExecutableFunction(
                            projectInitTarget.fileId(),
                            entryPointModuleId,
                            projectInitName,
                            projectInitCallableId,
                            projectInitTarget.sourceStart(),
                            projectInitTarget.sourceEnd(),
                            0,
                            0,
                            0,
                            1,
                            ReadOnlyList.from(
                                    callInstruction(projectInitTarget, projectInitTarget.span()),
                                    retInstruction(projectInitTarget.span())),
                            projectInitTarget.span()));
            syntheticFunctions.add(
                    new IRSyntheticFunction(
                            entryPointModuleId,
                            projectInitName,
                            IRSyntheticCallableKind.PROJECT_INIT,
                            new IRSyntheticOrigin(
                                    projectInitTarget.fileId(),
                                    projectInitTarget.callableName(),
                                    projectInitTarget.span())));
        }

        final var entryPointCallableName = frameWrapperCallableName(entryPointModuleId);
        final var bootGuardSlot = nextGlobalSlot(globals);
        final var wrapperCallableId = new CallableId(callableSignatures.size());
        callableSignatures.add(
                new CallableSignatureRef(
                        entryPointModuleId, entryPointCallableName, 0, "() -> unit"));

        final var wrapperInstructions = new ArrayList<IRBackendExecutableFunction.Instruction>();
        wrapperInstructions.add(getGlobalInstruction(bootGuardSlot, frameExecutable.span()));
        wrapperInstructions.add(pushBoolInstruction(true, frameExecutable.span()));
        wrapperInstructions.add(eqInstruction(frameExecutable.span()));
        wrapperInstructions.add(jumpIfTrueInstruction("bootstrap_done", frameExecutable.span()));
        for (final var module : declaration.modules()) {
            final var moduleInitCallableId = moduleInitCallableIds.get(module.moduleId());
            if (moduleInitCallableId == null) {
                continue;
            }
            wrapperInstructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                            module.moduleId(),
                            moduleInitCallableName(module.moduleId()),
                            moduleInitCallableId,
                            null,
                            null,
                            0,
                            0,
                            frameExecutable.span()));
        }
        if (projectInitCallableId != null) {
            wrapperInstructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                            entryPointModuleId,
                            projectInitCallableName(entryPointModuleId),
                            projectInitCallableId,
                            null,
                            null,
                            0,
                            0,
                            frameExecutable.span()));
        }
        for (final var bootstrap : declaration.bootstrapCalls()) {
            wrapperInstructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            IRBackendExecutableFunction.InstructionKind.CALL_HOST,
                            "",
                            null,
                            bootstrap,
                            null,
                            bootstrap.argSlots(),
                            bootstrap.retSlots(),
                            frameExecutable.span()));
            for (int i = 0; i < bootstrap.retSlots(); i++) {
                wrapperInstructions.add(
                        new IRBackendExecutableFunction.Instruction(
                                IRBackendExecutableFunction.InstructionKind.POP,
                                "",
                                null,
                                null,
                                frameExecutable.span()));
            }
        }
        wrapperInstructions.add(pushBoolInstruction(true, frameExecutable.span()));
        wrapperInstructions.add(setGlobalInstruction(bootGuardSlot, frameExecutable.span()));
        wrapperInstructions.add(labelInstruction("bootstrap_done", frameExecutable.span()));
        wrapperInstructions.add(callInstruction(frameExecutable, frameExecutable.span()));
        wrapperInstructions.add(retInstruction(frameExecutable.span()));
        executableFunctions.add(
                new IRBackendExecutableFunction(
                        frameExecutable.fileId(),
                        entryPointModuleId,
                        entryPointCallableName,
                        wrapperCallableId,
                        frameExecutable.sourceStart(),
                        frameExecutable.sourceEnd(),
                        0,
                        0,
                        0,
                        Math.max(
                                2,
                                declaration.bootstrapCalls().stream()
                                        .mapToInt(
                                                IRBackendExecutableFunction.HostCallMetadata
                                                        ::retSlots)
                                        .max()
                                        .orElse(0)),
                        ReadOnlyList.wrap(wrapperInstructions),
                        frameExecutable.span()));
        syntheticFunctions.add(
                new IRSyntheticFunction(
                        entryPointModuleId,
                        entryPointCallableName,
                        IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER,
                        new IRSyntheticOrigin(
                                frameExecutable.fileId(),
                                frameExecutable.callableName(),
                                frameExecutable.span())));

        globals.add(
                new IRGlobal(
                        frameExecutable.fileId(),
                        entryPointModuleId,
                        bootGuardGlobalName(entryPointModuleId),
                        "bool",
                        bootGuardSlot,
                        IRGlobalVisibility.MODULE,
                        true,
                        IRHiddenGlobalKind.BOOT_GUARD,
                        new IRGlobalOrigin(
                                frameExecutable.fileId(),
                                entryPointModuleId,
                                frameExecutable.callableName(),
                                frameExecutable.span(),
                                "BOOT_GUARD"),
                        frameExecutable.span()));

        return IRBackend.builder()
                .registry(backend.getRegistry())
                .romAssets(backend.getRomAssets())
                .entryPointCallableName(entryPointCallableName)
                .entryPointModuleId(entryPointModuleId)
                .functions(backend.getFunctions())
                .syntheticFunctions(ReadOnlyList.wrap(syntheticFunctions))
                .globals(ReadOnlyList.wrap(globals))
                .executableFunctions(ReadOnlyList.wrap(executableFunctions))
                .modulePool(backend.getModulePool())
                .callableSignatures(ReadOnlyList.wrap(callableSignatures))
                .intrinsicPool(backend.getIntrinsicPool())
                .reservedMetadata(backend.getReservedMetadata())
                .lifecycleDeclaration(declaration)
                .build();
    }

    private boolean validate(
            final IRBackend backend,
            final IRLifecycleDeclaration declaration,
            final BuildingIssueSink issues) {
        var valid = true;
        for (final var bootstrap : declaration.bootstrapCalls()) {
            if (bootstrap.argSlots() != 0) {
                report(
                        issues,
                        null,
                        "bootstrap boundary must not require operands from initialization");
                valid = false;
            }
        }
        for (final var synthetic : backend.getSyntheticFunctions()) {
            if (synthetic.kind() != IRSyntheticCallableKind.FILE_INIT_FRAGMENT) {
                report(
                        issues,
                        synthetic.origin().span(),
                        "frontend handoff contains pre-materialized lifecycle artifact: "
                                + synthetic.kind());
                valid = false;
            }
        }
        for (final var global : backend.getGlobals()) {
            if (global.hiddenKind() == IRHiddenGlobalKind.BOOT_GUARD) {
                report(
                        issues,
                        global.span(),
                        "frontend handoff contains pre-materialized boot guard");
                valid = false;
            }
        }

        final Set<Integer> moduleIds = new HashSet<>();
        final Set<Integer> lifecycleCallableIds = new HashSet<>();
        for (final var module : declaration.modules()) {
            final var moduleIndex = module.moduleId().isNone() ? -1 : module.moduleId().getIndex();
            if (!moduleIds.add(moduleIndex)) {
                report(issues, null, "duplicate lifecycle module: " + moduleIndex);
                valid = false;
            }
            for (final var fragment : module.fileInitFragments()) {
                valid &=
                        validateReference(
                                backend,
                                fragment,
                                IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                                module.moduleId(),
                                lifecycleCallableIds,
                                issues);
            }
        }
        if (declaration.projectInit() != null) {
            valid &=
                    validateReference(
                            backend,
                            declaration.projectInit(),
                            IRLifecycleCallableRole.PROJECT_INIT,
                            declaration.projectInit().moduleId(),
                            lifecycleCallableIds,
                            issues);
        }
        if (declaration.frameRoot() == null) {
            report(issues, null, "executable lifecycle declaration is missing frame root");
            valid = false;
        } else {
            valid &=
                    validateReference(
                            backend,
                            declaration.frameRoot(),
                            IRLifecycleCallableRole.FRAME_ROOT,
                            declaration.frameRoot().moduleId(),
                            lifecycleCallableIds,
                            issues);
        }
        return valid;
    }

    private boolean validateReference(
            final IRBackend backend,
            final IRLifecycleCallableReference reference,
            final IRLifecycleCallableRole expectedRole,
            final ModuleId expectedModuleId,
            final Set<Integer> lifecycleCallableIds,
            final BuildingIssueSink issues) {
        if (reference == null) {
            report(issues, null, "missing lifecycle reference for role " + expectedRole);
            return false;
        }
        var valid = true;
        if (reference.role() != expectedRole) {
            report(
                    issues,
                    reference.origin(),
                    "incompatible lifecycle role: expected "
                            + expectedRole
                            + " but found "
                            + reference.role());
            valid = false;
        }
        if (!sameModuleId(reference.moduleId(), expectedModuleId)) {
            report(
                    issues,
                    reference.origin(),
                    "lifecycle reference module does not match declaration module");
            valid = false;
        }
        if (reference.origin() == null || reference.origin().isNone()) {
            report(
                    issues,
                    reference.origin(),
                    "lifecycle reference origin is missing for role " + expectedRole);
            valid = false;
        }
        final var callableIndex = reference.callableId().getIndex();
        if (!lifecycleCallableIds.add(callableIndex)) {
            report(
                    issues,
                    reference.origin(),
                    "callable is assigned to multiple lifecycle roles: " + callableIndex);
            valid = false;
        }
        if (callableIndex < 0 || callableIndex >= backend.getCallableSignatures().size()) {
            report(
                    issues,
                    reference.origin(),
                    "unresolved lifecycle callable id: " + callableIndex);
            return false;
        }
        final var signature = backend.getCallableSignatures().get(callableIndex);
        if (!sameModuleId(signature.moduleId(), reference.moduleId())) {
            report(
                    issues,
                    reference.origin(),
                    "lifecycle callable signature module mismatch: " + callableIndex);
            valid = false;
        }
        if (resolveExecutable(backend, reference) == null) {
            report(
                    issues,
                    reference.origin(),
                    "lifecycle callable has no executable body: " + callableIndex);
            valid = false;
        }
        return valid;
    }

    private IRBackendExecutableFunction resolveExecutable(
            final IRBackend backend, final IRLifecycleCallableReference reference) {
        if (reference == null) {
            return null;
        }
        for (final var executable : backend.getExecutableFunctions()) {
            if (executable.callableId().getIndex() == reference.callableId().getIndex()
                    && sameModuleId(executable.moduleId(), reference.moduleId())) {
                return executable;
            }
        }
        return null;
    }

    private void report(final BuildingIssueSink issues, final Span span, final String message) {
        final var effectiveSpan = span == null ? Span.none() : span;
        issues.report(builder ->
                builder.error(true)
                        .phase(PHASE)
                        .code(INVALID_DECLARATION)
                        .fileId(
                                effectiveSpan.getFileId().isNone()
                                        ? null
                                        : effectiveSpan.getFileId().getId())
                        .start(safeToInt(effectiveSpan.getStart()))
                        .end(safeToInt(effectiveSpan.getEnd()))
                        .message(message));
    }

    private int nextGlobalSlot(final ArrayList<IRGlobal> globals) {
        var nextSlot = 0;
        for (final var global : globals) {
            nextSlot = Math.max(nextSlot, Math.addExact(global.slot(), 1));
        }
        return nextSlot;
    }

    private IRBackendExecutableFunction.Instruction callInstruction(
            final IRBackendExecutableFunction callee, final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                callee.moduleId(),
                callee.callableName(),
                callee.callableId(),
                null,
                null,
                callee.paramSlots(),
                callee.returnSlots(),
                span);
    }

    private IRBackendExecutableFunction.Instruction retInstruction(final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
    }

    private IRBackendExecutableFunction.Instruction getGlobalInstruction(
            final int slot, final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.GET_GLOBAL,
                "",
                null,
                null,
                null,
                slot,
                null,
                span);
    }

    private IRBackendExecutableFunction.Instruction setGlobalInstruction(
            final int slot, final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.SET_GLOBAL,
                "",
                null,
                null,
                null,
                slot,
                null,
                span);
    }

    private IRBackendExecutableFunction.Instruction pushBoolInstruction(
            final boolean value, final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.PUSH_BOOL,
                "",
                null,
                null,
                null,
                value ? "true" : "false",
                null,
                null,
                null,
                span);
    }

    private IRBackendExecutableFunction.Instruction eqInstruction(final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.EQ, "", null, null, null, span);
    }

    private IRBackendExecutableFunction.Instruction labelInstruction(
            final String label, final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.LABEL,
                "",
                null,
                null,
                null,
                label,
                null,
                null,
                null,
                span);
    }

    private IRBackendExecutableFunction.Instruction jumpIfTrueInstruction(
            final String label, final Span span) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE,
                "",
                null,
                null,
                null,
                null,
                label,
                null,
                null,
                span);
    }

    private ModuleId normalizeModuleId(final ModuleId moduleId) {
        return moduleId == null ? ModuleId.none() : moduleId;
    }

    private boolean sameModuleId(final ModuleId left, final ModuleId right) {
        final var normalizedLeft = normalizeModuleId(left);
        final var normalizedRight = normalizeModuleId(right);
        if (normalizedLeft.isNone() || normalizedRight.isNone()) {
            return normalizedLeft.isNone() && normalizedRight.isNone();
        }
        return normalizedLeft.getIndex() == normalizedRight.getIndex();
    }

    private String moduleInitCallableName(final ModuleId moduleId) {
        return "__prometeu.lifecycle.module_init$m" + normalizedModuleIndex(moduleId);
    }

    private String projectInitCallableName(final ModuleId moduleId) {
        return "__prometeu.lifecycle.project_init$m" + normalizedModuleIndex(moduleId);
    }

    private String frameWrapperCallableName(final ModuleId moduleId) {
        return "__prometeu.lifecycle.frame_wrapper$m" + normalizedModuleIndex(moduleId);
    }

    private String bootGuardGlobalName(final ModuleId moduleId) {
        return "__prometeu.lifecycle.boot_guard$m" + normalizedModuleIndex(moduleId);
    }

    private int normalizedModuleIndex(final ModuleId moduleId) {
        final var normalized = normalizeModuleId(moduleId);
        return normalized.isNone() ? -1 : normalized.getIndex();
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
}
