package p.studio.api.automation;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.operation.OperationHandle;

/** Shared service guard. Paths may be project roots or contained asset paths. */
public interface ProjectAccess {
    ManualLease enterManual(Path path);

    /** Execution owns the manual lane until its runtime has stopped. */
    default ManualLease enterExecution(Path path) {
        return enterManual(path);
    }

    /** Preparation is admitted by the existing execution owner, never by arbitrary UI writers. */
    default <T> T prepareExecution(Path path, Supplier<T> preparation) {
        return preparation.get();
    }

    default <R> OperationHandle<R> submitManual(
            Path path, OperationExecutor executor, String summary, Callable<R> work) {
        ManualLease lease = enterManual(path);
        try {
            var operation = executor.submit(summary, work);
            lease.onProjectClose(operation::cancel);
            operation.termination().whenComplete((result, failure) -> lease.close());
            return operation;
        } catch (RuntimeException failure) {
            lease.close();
            throw failure;
        }
    }
}
