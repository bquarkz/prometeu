package p.studio.core.execution;

import java.util.Objects;
import p.studio.api.execution.ExecutionController;
import p.studio.api.execution.ExecutionControllerFactory;
import p.studio.api.execution.ExecutionSession;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.Shipper;
import p.studio.core.runtime.RuntimeGateway;

public final class DefaultExecutionControllerFactory implements ExecutionControllerFactory {
    private final Shipper shipper;
    private final RuntimeGateway runtime;
    private final OperationExecutor operations;
    private final p.studio.api.automation.ProjectAccess access;

    public DefaultExecutionControllerFactory(
            Shipper shipper,
            RuntimeGateway runtime,
            OperationExecutor operations,
            p.studio.api.automation.ProjectAccess access) {
        this.shipper = Objects.requireNonNull(shipper, "shipper");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.access = Objects.requireNonNull(access);
    }

    @Override
    public ExecutionController create(
            ProjectReference project, ProjectLocalStudioSetup setup, ExecutionSession session) {
        return create(project, setup, session, p.studio.api.execution.PlayOptions.PERSISTENT);
    }

    @Override
    public ExecutionController create(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            ExecutionSession session,
            p.studio.api.execution.PlayOptions options) {
        if (runtime.interactive())
            return new InteractiveExecutionController(
                    project, setup, session, shipper, runtime, operations, access, options);
        if (options.debug())
            throw new UnsupportedOperationException("Debug Play requires an interactive host");
        if (options.disposableSave())
            throw new UnsupportedOperationException("Disposable Play requires interactive host");
        return new PlayStopExecutionController(
                project, setup, session, shipper, runtime, operations, access);
    }
}
