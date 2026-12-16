package p.studio.api.automation;
import java.nio.file.Path;
/** Shared service guard. Paths may be project roots or contained asset paths. */
public interface ProjectAccess {
    ManualLease enterManual(Path path);
    /** Execution owns the manual lane until its runtime has stopped. */
    default ManualLease enterExecution(Path path) { return enterManual(path); }

    /** Preparation is admitted by the existing execution owner, never by arbitrary UI writers. */
    default <T> T prepareExecution(Path path, java.util.function.Supplier<T> preparation) {return preparation.get();}

    default <R> p.studio.api.operation.OperationHandle<R> submitManual(Path path,
            p.studio.api.operation.OperationExecutor executor, String summary, java.util.concurrent.Callable<R> work) {
        ManualLease lease = enterManual(path);
        try {
            var operation = executor.submit(summary, work);
            lease.onProjectClose(operation::cancel);
            operation.termination().whenComplete((result, failure) -> lease.close());
            return operation;
        } catch (RuntimeException failure) { lease.close(); throw failure; }
    }
}
