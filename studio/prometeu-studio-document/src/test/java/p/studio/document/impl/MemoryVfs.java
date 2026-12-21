package p.studio.document.impl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import p.studio.document.api.*;
import p.vfs.api.*;

final class MemoryVfs implements Vfs {
    final UUID id = UUID.randomUUID();
    byte[] bytes;
    long revision = 1;
    final Map<Path, byte[]> copies = new HashMap<>();
    Path path = Path.of("main.pbs");
    boolean failRefresh;
    Runnable refreshAction = () -> {};
    boolean present = true;
    boolean degraded;

    MemoryVfs(byte[] bytes) {
        this.bytes = bytes;
    }

    void update(String value) {
        bytes = value.getBytes(StandardCharsets.UTF_8);
        revision++;
    }

    public VfsSnapshot snapshot() {
        var entries = new HashMap<Path, VfsEntry>();
        if (present)
            entries.put(
                    path,
                    new VfsEntry(id, path, VfsEntryKind.FILE, revision, bytes.length, 0, "key"));
        copies.forEach((path, data) ->
                entries.put(
                        path,
                        new VfsEntry(
                                UUID.nameUUIDFromBytes(
                                        path.toString().getBytes(StandardCharsets.UTF_8)),
                                path,
                                VfsEntryKind.FILE,
                                revision,
                                data.length,
                                0,
                                "copy")));
        return new VfsSnapshot(revision, entries, degraded);
    }

    public VfsObservation observe(java.util.function.Consumer<VfsEvent> listener) {
        return new VfsObservation(snapshot(), () -> {});
    }

    public byte[] read(Path path) {
        return (path.equals(this.path) ? bytes : copies.get(path)).clone();
    }

    public void invalidate(Path path) {}

    public VfsSnapshot refresh() throws IOException {
        refreshAction.run();
        if (failRefresh) throw new IOException("scan failed");
        return snapshot();
    }

    public VfsResult write(Path path, long revision, byte[] bytes) {
        throw new UnsupportedOperationException();
    }

    public VfsResult create(Path path, byte[] bytes) {
        throw new UnsupportedOperationException();
    }

    public VfsResult createDirectory(Path path) {
        throw new UnsupportedOperationException();
    }

    public VfsResult move(Path source, Path destination, long revision) {
        throw new UnsupportedOperationException();
    }

    public VfsResult delete(Path path, long revision) {
        throw new UnsupportedOperationException();
    }

    public void close() {}
}
