package p.vfs.api;

import java.nio.file.Path;
import java.util.UUID;

public record VfsEntry(
        UUID id,
        Path path,
        VfsEntryKind kind,
        long revision,
        long size,
        long modifiedMillis,
        String fileKey) {}
