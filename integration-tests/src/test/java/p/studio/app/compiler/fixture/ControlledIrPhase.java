package p.studio.app.compiler.fixture;

import java.util.concurrent.atomic.AtomicBoolean;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRLifecycleCallableReference;
import p.studio.compiler.models.IRLifecycleCallableRole;
import p.studio.compiler.models.IRLifecycleDeclaration;
import p.studio.compiler.models.IRLifecycleModuleDeclaration;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

final class ControlledIrPhase implements FrontendPhaseService {
    private final AtomicBoolean invoked = new AtomicBoolean();
    private final boolean invalidRet;
    private final boolean noInstructionOrigin;

    public ControlledIrPhase() {
        this(false);
    }

    public ControlledIrPhase(boolean invalidRet) {
        this(invalidRet, false);
    }

    public ControlledIrPhase(boolean invalidRet, boolean noInstructionOrigin) {
        this.invalidRet = invalidRet;
        this.noInstructionOrigin = noInstructionOrigin;
    }

    public boolean invoked() {
        return invoked.get();
    }

    @Override
    public IRBackend compile(
            final FrontendPhaseContext request,
            final DiagnosticSink diagnostics,
            final LogAggregator logs,
            final BuildingIssueSink issues) {
        invoked.set(true);
        for (var id : request.fileTable.identifiers()) request.fileTable.get(id).readBytes();

        final var moduleId = new ModuleId(0);
        final var fileId = new FileId(0);
        final var callableId = new CallableId(0);
        final var span = new Span(fileId, 0, 1);
        final var operationSpan = noInstructionOrigin ? Span.none() : span;
        var instructions = new java.util.ArrayList<IRBackendExecutableFunction.Instruction>();
        if (!invalidRet) {
            instructions.add(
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
                            operationSpan));
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            IRBackendExecutableFunction.InstructionKind.JMP_IF_TRUE,
                            ModuleId.none(),
                            "",
                            null,
                            null,
                            null,
                            null,
                            "join",
                            null,
                            null,
                            operationSpan));
        }
        instructions.add(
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
                        operationSpan));
        if (!invalidRet)
            instructions.add(
                    new IRBackendExecutableFunction.Instruction(
                            IRBackendExecutableFunction.InstructionKind.LABEL,
                            ModuleId.none(),
                            "",
                            null,
                            null,
                            null,
                            "join",
                            null,
                            null,
                            null,
                            operationSpan));
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET,
                        "",
                        null,
                        null,
                        operationSpan));
        final var frame =
                new IRBackendExecutableFunction(
                        fileId,
                        moduleId,
                        "frame",
                        callableId,
                        0,
                        1,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.wrap(instructions),
                        span);
        final var frameRoot =
                new IRLifecycleCallableReference(
                        moduleId, fileId, callableId, IRLifecycleCallableRole.FRAME_ROOT, span);

        return IRBackend.builder()
                .entryPointCallableName("frame")
                .entryPointModuleId(moduleId)
                .modulePool(
                        ReadOnlyList.from(new ModuleReference("synth", ReadOnlyList.from("main"))))
                .callableSignatures(
                        ReadOnlyList.from(
                                new CallableSignatureRef(moduleId, "frame", 0, "() -> unit")))
                .executableFunctions(ReadOnlyList.from(frame))
                .lifecycleDeclaration(
                        new IRLifecycleDeclaration(
                                ReadOnlyList.from(
                                        new IRLifecycleModuleDeclaration(
                                                moduleId, ReadOnlyList.empty())),
                                null,
                                frameRoot))
                .build();
    }
}
