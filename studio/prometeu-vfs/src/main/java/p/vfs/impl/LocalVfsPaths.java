package p.vfs.impl;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

final class LocalVfsPaths {
    private final Path root;
    private final Object rootKey;
    private final LocalVfsOptions options;

    LocalVfsPaths(Path root, LocalVfsOptions options) throws IOException {
        this.root = root;
        this.options = options;
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Root must be a non-symlink directory");
        rootKey =
                Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                        .fileKey();
    }

    Path relative(Path path) {
        Objects.requireNonNull(path);
        if (path.getFileSystem() != root.getFileSystem()
                || path.getRoot() != null
                || path.isAbsolute()
                || path.toString().isEmpty()
                || !path.equals(path.normalize())
                || path.startsWith(".."))
            throw new IllegalArgumentException("Expected normalized relative path");
        if (options.excludes(path)) throw new IllegalArgumentException("Path excluded from VFS");
        return path;
    }

    Path checked(Path relative, boolean allowLeafLink) throws IOException {
        validateRoot();
        Path cursor = root;
        int index = 0;
        for (Path component : relative) {
            cursor = cursor.resolve(component);
            index++;
            if (Files.isSymbolicLink(cursor)
                    && !(allowLeafLink && index == relative.getNameCount()))
                throw new IOException("Symbolic link traversal is not supported: " + relative);
        }
        return cursor;
    }

    void validateRoot() throws IOException {
        BasicFileAttributes attrs =
                Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isDirectory()
                || attrs.isSymbolicLink()
                || (rootKey != null && !Objects.equals(rootKey, attrs.fileKey())))
            throw new IOException("VFS root was replaced or is not a directory");
    }
}
