package p.vfs.impl;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

final class LocalVfsStaging implements AutoCloseable {
    private final Path path;
    private final Set<Path> staging;
    private final Consumer<String> degrade;

    LocalVfsStaging(Path target, Set<Path> staging, Consumer<String> degrade) throws IOException {
        path = Files.createTempFile(target.getParent(), ".vfs-", ".tmp");
        this.staging = staging;
        this.degrade = degrade;
        staging.add(path);
    }

    boolean prepare(Path target, byte[] bytes) throws IOException {
        Object initial = fileKey();
        try (var stream =
                Files.newOutputStream(
                        path,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        LinkOption.NOFOLLOW_LINKS)) {
            stream.write(bytes);
        }
        if (initial != null && !initial.equals(fileKey()))
            throw new IOException("Staging file was replaced");
        return LocalVfsAccessAttributes.copyAccessAttributes(target, path);
    }

    Path path() {
        return path;
    }

    String key() throws IOException {
        return Objects.toString(fileKey(), null);
    }

    private Object fileKey() throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                .fileKey();
    }

    @Override
    public void close() {
        try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            degrade.accept("Temporary file cleanup failed: " + error.getMessage());
        } finally {
            staging.remove(path);
        }
    }
}
