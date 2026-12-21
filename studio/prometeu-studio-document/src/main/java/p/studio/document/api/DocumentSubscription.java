package p.studio.document.api;

@FunctionalInterface
public interface DocumentSubscription extends AutoCloseable {
    @Override
    void close();
}
