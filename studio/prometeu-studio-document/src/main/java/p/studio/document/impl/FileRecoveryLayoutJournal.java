package p.studio.document.impl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;
import p.studio.document.api.RecoveryLayout;
import p.studio.document.api.RecoveryLayoutJournal;

/** Journal owned by one session, in a directory separate from draft enumeration. */
public final class FileRecoveryLayoutJournal implements RecoveryLayoutJournal {
    private static final DocumentKey KEY = new DocumentKey("layout", Path.of("state"));
    private final FileDraftStore storage;

    public FileRecoveryLayoutJournal(Path directory) {
        storage = new FileDraftStore(directory);
    }

    @Override
    public synchronized RecoveryLayout load() throws IOException {
        var saved = storage.load(KEY);
        if (saved.isEmpty()) return new RecoveryLayout(0, new byte[0], Set.of());
        try (var input = new DataInputStream(new ByteArrayInputStream(saved.get().base()))) {
            if (input.readInt() != 0x524c4a31) throw new IOException("Invalid recovery journal");
            long revision = input.readLong();
            int length = input.readInt();
            if (revision < 1 || length < 0 || length > 16 * 1024 * 1024)
                throw new IOException("Invalid recovery journal");
            byte[] layout = input.readNBytes(length);
            if (layout.length != length) throw new IOException("Truncated recovery journal");
            int count = input.readInt();
            if (count < 0 || count > 100000) throw new IOException("Invalid recovery journal");
            var discarded = new HashSet<DocumentKey>();
            for (int i = 0; i < count; i++) {
                if (!discarded.add(new DocumentKey(input.readUTF(), Path.of(input.readUTF()))))
                    throw new IOException("Duplicate discarded document");
            }
            if (input.read() != -1) throw new IOException("Invalid recovery journal");
            return new RecoveryLayout(revision, layout, discarded);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid recovery journal", invalid);
        }
    }

    @Override
    public synchronized RecoveryLayout commit(
            long expectedRevision, byte[] layout, Set<DocumentKey> discarded) throws IOException {
        var current = load();
        if (current.revision() != expectedRevision || expectedRevision == Long.MAX_VALUE)
            throw new IOException("Recovery journal revision changed");
        var next = new RecoveryLayout(expectedRevision + 1, layout, discarded);
        if (layout.length > 16 * 1024 * 1024 || discarded.size() > 100000)
            throw new IOException("Recovery journal exceeds limit");
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeInt(0x524c4a31);
            output.writeLong(next.revision());
            output.writeInt(layout.length);
            output.write(layout);
            output.writeInt(discarded.size());
            for (var key : discarded) {
                output.writeUTF(key.origin());
                output.writeUTF(key.path().toString());
            }
        }
        storage.save(KEY, new Draft("", bytes.toByteArray(), null, null));
        return next;
    }
}
