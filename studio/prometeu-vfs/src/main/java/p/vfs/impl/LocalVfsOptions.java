package p.vfs.impl;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Predicate;

public record LocalVfsOptions(
        long cacheBytes,
        long reconciliationMillis,
        long safetyScanMillis,
        Predicate<Path> excludedPath) {
    public LocalVfsOptions(long cacheBytes, long reconciliationMillis, long safetyScanMillis) {
        this(cacheBytes, reconciliationMillis, safetyScanMillis, path -> false);
    }

    public LocalVfsOptions(long cacheBytes, long reconciliationMillis) {
        this(cacheBytes, reconciliationMillis, 60000);
    }

    public LocalVfsOptions {
        if (cacheBytes < 0 || reconciliationMillis < 50 || safetyScanMillis < 50)
            throw new IllegalArgumentException("Invalid VFS options");
        Objects.requireNonNull(excludedPath);
    }

    /** Excludes each matching root-relative path and its descendants from scans and access. */
    public LocalVfsOptions excluding(Predicate<Path> excludes) {
        return new LocalVfsOptions(cacheBytes, reconciliationMillis, safetyScanMillis, excludes);
    }

    boolean excludes(Path relative) {
        for (var path = relative;
                path != null && !path.toString().isEmpty();
                path = path.getParent()) if (excludedPath.test(path)) return true;
        return false;
    }

    public static LocalVfsOptions defaults() {
        return new LocalVfsOptions(64L * 1024 * 1024, 2000);
    }
}
