package p.vfs.impl;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Catalogue I/O and validation, performed outside the VFS state monitor. */
final class CatalogVfsLoading {
    private static final int MAX_BYTES = 16 * 1024 * 1024;

    static CatalogVfsLoaded load(CatalogVfsLoader loader, Set<Path> watched) throws IOException {
        var loaded = Map.copyOf(loader.load());
        var ids = new HashSet<String>();
        for (var item : loaded.entrySet()) {
            var path = item.getKey();
            var id = Objects.requireNonNull(item.getValue().id());
            if (path.isAbsolute()
                    || path.toString().isEmpty()
                    || !path.normalize().equals(path)
                    || path.startsWith("..")
                    || !ids.add(id)) throw new IOException("Invalid or duplicate catalogue member");
        }
        var contents = new HashMap<Path, byte[]>();
        var lengths = new HashMap<Path, Integer>();
        for (var path : watched) {
            var source = loaded.get(path);
            if (source != null) {
                var bytes = readSource(source);
                contents.put(path, fingerprint(bytes));
                lengths.put(path, bytes.length);
            }
        }
        return new CatalogVfsLoaded(loaded, contents, lengths);
    }

    static byte[] fingerprint(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static byte[] readSource(CatalogVfsSource source) throws IOException {
        try (var stream = source.open()) {
            var bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Catalogue member too large");
            return bytes;
        }
    }

    private CatalogVfsLoading() {}
}
