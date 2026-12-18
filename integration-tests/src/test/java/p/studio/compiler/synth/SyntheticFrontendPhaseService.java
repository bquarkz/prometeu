package p.studio.compiler.synth;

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

public final class SyntheticFrontendPhaseService implements FrontendPhaseService {
    private final AtomicBoolean invoked = new AtomicBoolean();
    private final boolean invalidRet;

    public SyntheticFrontendPhaseService() {
        this(false);
    }

    public SyntheticFrontendPhaseService(boolean invalidRet) {
        this.invalidRet = invalidRet;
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

        final var moduleId = new ModuleId(0);
        final var fileId = new FileId(0);
        final var callableId = new CallableId(0);
        final var span = new Span(fileId, 0, 1);
        var instructions = new java.util.ArrayList<IRBackendExecutableFunction.Instruction>();
        if (invalidRet)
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
                            span));
        instructions.add(
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span));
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
