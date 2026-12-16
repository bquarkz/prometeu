package p.studio.api.operation;

import java.util.concurrent.Callable;

public interface OperationExecutor {
    <R> OperationHandle<R> submit(String summary, Callable<R> operation);
}
