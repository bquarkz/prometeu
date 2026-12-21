package p.studio.document.impl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Opens a draft by traversing from the filesystem root without following links. */
final class SecureDraftFiles {
    private SecureDraftFiles() {}

    static boolean exists(Path file) throws IOException {
        var absolute = file.toAbsolutePath().normalize();
        var opened = new ArrayList<DirectoryStream<Path>>();
        try {
            var first = Files.newDirectoryStream(absolute.getRoot());
            opened.add(first);
            if (!(first instanceof SecureDirectoryStream<Path> current))
                throw new IOException("Secure draft lookup unavailable");
            for (int i = 0; i < absolute.getNameCount() - 1; i++) {
                var child =
                        current.newDirectoryStream(absolute.getName(i), LinkOption.NOFOLLOW_LINKS);
                opened.add(child);
                current = child;
            }
            var view =
                    current.getFileAttributeView(
                            absolute.getFileName(),
                            BasicFileAttributeView.class,
                            LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("Draft attributes unavailable");
            var attrs = view.readAttributes();
            if (attrs.isSymbolicLink()) throw new IOException("Symbolic link in draft storage");
            return true;
        } catch (NoSuchFileException missing) {
            return false;
        } finally {
            IOException failure = null;
            for (int i = opened.size() - 1; i >= 0; i--) {
                try {
                    opened.get(i).close();
                } catch (IOException closeFailure) {
                    if (failure == null) failure = closeFailure;
                    else failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) throw failure;
        }
    }

    static void delete(Path file) throws IOException {
        var absolute = file.toAbsolutePath().normalize();
        var opened = new ArrayList<DirectoryStream<Path>>();
        try {
            var first = Files.newDirectoryStream(absolute.getRoot());
            opened.add(first);
            if (!(first instanceof SecureDirectoryStream<Path> current))
                throw new IOException("Secure draft removal unavailable");
            for (int i = 0; i < absolute.getNameCount() - 1; i++) {
                var child =
                        current.newDirectoryStream(absolute.getName(i), LinkOption.NOFOLLOW_LINKS);
                opened.add(child);
                current = child;
            }
            current.deleteFile(absolute.getFileName());
            try (var channel =
                    current.newByteChannel(
                            Path.of("."),
                            Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                if (!(channel instanceof FileChannel directory))
                    throw new IOException("Directory synchronization unavailable");
                directory.force(true);
            }
        } finally {
            IOException failure = null;
            for (int i = opened.size() - 1; i >= 0; i--) {
                try {
                    opened.get(i).close();
                } catch (IOException closeFailure) {
                    if (failure == null) failure = closeFailure;
                    else failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) throw failure;
        }
    }

    static void replace(Path file, byte[] bytes) throws IOException {
        var absolute = file.toAbsolutePath().normalize();
        var opened = new ArrayList<DirectoryStream<Path>>();
        try {
            var first = Files.newDirectoryStream(absolute.getRoot());
            opened.add(first);
            if (!(first instanceof SecureDirectoryStream<Path> current))
                throw new IOException("Secure draft writes unavailable");
            for (int i = 0; i < absolute.getNameCount() - 1; i++) {
                var child =
                        current.newDirectoryStream(absolute.getName(i), LinkOption.NOFOLLOW_LINKS);
                opened.add(child);
                current = child;
            }
            var temporary = Path.of(".draft-" + UUID.randomUUID() + ".tmp");
            boolean moved = false;
            boolean created = false;
            try {
                try (var channel =
                        current.newByteChannel(
                                temporary,
                                Set.of(
                                        StandardOpenOption.CREATE_NEW,
                                        StandardOpenOption.WRITE,
                                        LinkOption.NOFOLLOW_LINKS),
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rw-------")))) {
                    created = true;
                    var attrs =
                            current.getFileAttributeView(
                                            temporary,
                                            BasicFileAttributeView.class,
                                            LinkOption.NOFOLLOW_LINKS)
                                    .readAttributes();
                    if (!attrs.isRegularFile() || attrs.fileKey() == null)
                        throw new IOException("Invalid temporary draft");
                    PrivateStorage.verify(
                            absolute.getParent().resolve(temporary), attrs.fileKey(), false);
                    if (!(channel instanceof FileChannel output))
                        throw new IOException("Draft synchronization unavailable");
                    var data = ByteBuffer.wrap(bytes);
                    while (data.hasRemaining()) output.write(data);
                    output.force(true);
                }
                current.move(temporary, current, absolute.getFileName());
                moved = true;
                try (var channel =
                        current.newByteChannel(
                                Path.of("."),
                                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                    if (!(channel instanceof FileChannel directory))
                        throw new IOException("Directory synchronization unavailable");
                    directory.force(true);
                }
            } finally {
                if (created && !moved)
                    try {
                        current.deleteFile(temporary);
                    } catch (NoSuchFileException ignored) {
                    }
            }
        } finally {
            IOException failure = null;
            for (int i = opened.size() - 1; i >= 0; i--) {
                try {
                    opened.get(i).close();
                } catch (IOException closeFailure) {
                    if (failure == null) failure = closeFailure;
                    else failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) throw failure;
        }
    }

    static List<Path> list(Path root) throws IOException {
        var absolute = root.toAbsolutePath().normalize();
        var opened = new ArrayList<DirectoryStream<Path>>();
        try {
            var first = Files.newDirectoryStream(absolute.getRoot());
            opened.add(first);
            if (!(first instanceof SecureDirectoryStream<Path> current))
                throw new IOException("Secure draft enumeration unavailable");
            for (var component : absolute) {
                var child = current.newDirectoryStream(component, LinkOption.NOFOLLOW_LINKS);
                opened.add(child);
                current = child;
            }
            var result = new ArrayList<Path>();
            listChildren(current, absolute, result);
            return result;
        } finally {
            IOException failure = null;
            for (int i = opened.size() - 1; i >= 0; i--) {
                try {
                    opened.get(i).close();
                } catch (IOException closeFailure) {
                    if (failure == null) failure = closeFailure;
                    else failure.addSuppressed(closeFailure);
                }
            }
            if (failure != null) throw failure;
        }
    }

    private static void listChildren(
            SecureDirectoryStream<Path> parent, Path path, List<Path> result) throws IOException {
        for (var item : parent) {
            var name = item.getFileName();
            var view =
                    parent.getFileAttributeView(
                            name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("Draft attributes unavailable");
            var attrs = view.readAttributes();
            if (attrs.isSymbolicLink()) throw new IOException("Symbolic link in draft storage");
            if (attrs.isDirectory()) {
                try (var child = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                    listChildren(child, path.resolve(name), result);
                }
            } else if (name.toString().endsWith(".draft")) {
                if (!attrs.isRegularFile()) throw new IOException("Invalid draft file");
                result.add(path.resolve(name));
            }
        }
    }
}
