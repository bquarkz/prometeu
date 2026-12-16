package p.studio.api.operation;

@FunctionalInterface
public interface OperationSubscription extends AutoCloseable {
    @Override
    void close();

    default void unsubscribe() {
        close();
    }
}
