package p.studio.api.automation;

/** Keeps grant admission closed until the actual manual work has finished. */
@FunctionalInterface
public interface ManualLease extends AutoCloseable {
    @Override
    void close();

    default void onProjectClose(Runnable cancellation) {}
}
