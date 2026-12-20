package p.vfs.impl;

public record LocalVfsOptions(long cacheBytes, long reconciliationMillis, long safetyScanMillis) {
    public LocalVfsOptions(long cacheBytes, long reconciliationMillis) {
        this(cacheBytes, reconciliationMillis, 60000);
    }

    public LocalVfsOptions {
        if (cacheBytes < 0 || reconciliationMillis < 50 || safetyScanMillis < 50)
            throw new IllegalArgumentException("Invalid VFS options");
    }

    public static LocalVfsOptions defaults() {
        return new LocalVfsOptions(64L * 1024 * 1024, 2000);
    }
}
