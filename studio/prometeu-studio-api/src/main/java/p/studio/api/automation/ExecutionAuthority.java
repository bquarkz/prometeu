package p.studio.api.automation;

import java.util.concurrent.Callable;
import java.util.function.Supplier;

/** Internal project admission port; not an agent capability or generic tool endpoint. */
public interface ExecutionAuthority {
    ManualLease enterExecution();

    boolean preparingExecution();

    <T> T prepareExecution(Supplier<T> work);

    <T> T callExecutionPreparation(Callable<T> work) throws Exception;
}
