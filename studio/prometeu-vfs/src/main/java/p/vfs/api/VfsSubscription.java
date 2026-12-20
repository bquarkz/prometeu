package p.vfs.api;

public interface VfsSubscription extends AutoCloseable {
    @Override
    void close();
}
