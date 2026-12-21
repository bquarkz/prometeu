package p.studio.core.session;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ResourceEditDescription;
import p.studio.core.project.ProjectSourceFileReader;

/** Observes selected files and trees through anchored, no-follow directory handles. */
final class ProjectResourceObserver {
    private static final long MAX_FILE = 64L * 1024 * 1024;
    private static final long MAX_TOTAL = 256L * 1024 * 1024;
    private static final int MAX_ENTRIES = 100000;
    private static final int MAX_DEPTH = 64;
    private final ProjectSourceFileReader.Root root;

    ProjectResourceObserver(ProjectSourceFileReader files) throws IOException {
        root = files.rootAnchor().orElseThrow(() -> new IOException("Project root is unavailable"));
    }

    ProjectResourceObservation observe(
            ResourceEditDescription description, BooleanSupplier cancelled) throws IOException {
        var first = capture(description, cancelled);
        var second = capture(description, cancelled);
        if (!first.equals(second))
            throw new IOException("Resource tree changed during observation");
        return second;
    }

    private ProjectResourceObservation capture(
            ResourceEditDescription description, BooleanSupplier cancelled) throws IOException {
        var selected = new ArrayList<String>(description.context().resourcePaths());
        selected.addAll(description.sourcePaths());
        var result = new HashMap<Path, ProjectResourceEntry>();
        long[] bytes = {0};
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root.path())) {
            if (!(stream instanceof SecureDirectoryStream<Path> secure))
                throw new IOException("Guarded directory access is unavailable");
            var before = attributes(secure);
            requireDirectory(before, root.key());
            result.put(Path.of(""), entry("directory", before, ""));
            for (var selector : selected) {
                check(cancelled);
                var path = Path.of(selector);
                if (path.getNameCount() > MAX_DEPTH)
                    throw new IOException("Resource path too deep");
                visitPath(secure, path, 0, Path.of(""), result, bytes, cancelled);
            }
            requireSame(before, attributes(secure));
            requireSame(
                    before,
                    Files.readAttributes(
                            root.path(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        } catch (DirectoryIteratorException failure) {
            throw new IOException("Resource tree could not be enumerated", failure);
        }
        return new ProjectResourceObservation(result);
    }

    private static void visitPath(
            SecureDirectoryStream<Path> parent,
            Path selected,
            int index,
            Path prefix,
            Map<Path, ProjectResourceEntry> result,
            long[] bytes,
            BooleanSupplier cancelled)
            throws IOException {
        check(cancelled);
        var name = selected.getName(index);
        var path = prefix.resolve(name);
        BasicFileAttributes before;
        try {
            before = attributes(parent, name);
        } catch (NoSuchFileException absent) {
            put(result, path, new ProjectResourceEntry("missing", null, 0, null, ""));
            return;
        }
        if (index == selected.getNameCount() - 1) {
            scan(parent, name, path, before, result, bytes, cancelled, index);
            return;
        }
        requireDirectory(before, before.fileKey());
        put(result, path, entry("directory", before, ""));
        try (var child = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
            requireSame(before, attributes(child));
            visitPath(child, selected, index + 1, path, result, bytes, cancelled);
            requireSame(before, attributes(child));
        }
        requireSame(before, attributes(parent, name));
    }

    private static void scan(
            SecureDirectoryStream<Path> parent,
            Path name,
            Path path,
            BasicFileAttributes before,
            Map<Path, ProjectResourceEntry> result,
            long[] bytes,
            BooleanSupplier cancelled,
            int depth)
            throws IOException {
        check(cancelled);
        if (before.isRegularFile()) {
            if (before.fileKey() == null || before.size() < 0 || before.size() > MAX_FILE)
                throw new IOException("Resource file cannot be verified");
            MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IOException(impossible);
            }
            long length = 0;
            try (SeekableByteChannel channel =
                    parent.newByteChannel(
                            name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                requireSame(before, attributes(parent, name));
                var buffer = ByteBuffer.allocate(8192);
                int count;
                int noProgress = 0;
                while ((count = channel.read(buffer)) != -1) {
                    check(cancelled);
                    if (count == 0) {
                        if (++noProgress > 16)
                            throw new IOException("Resource read made no progress");
                        continue;
                    }
                    noProgress = 0;
                    length += count;
                    bytes[0] += count;
                    if (length > MAX_FILE || bytes[0] > MAX_TOTAL)
                        throw new IOException("Resource observation exceeds limit");
                    buffer.flip();
                    digest.update(buffer);
                    buffer.clear();
                }
                if (length != before.size() || channel.size() != before.size())
                    throw new IOException("Resource changed during observation");
            }
            requireSame(before, attributes(parent, name));
            put(result, path, entry("file", before, HexFormat.of().formatHex(digest.digest())));
            return;
        }
        requireDirectory(before, before.fileKey());
        if (depth >= MAX_DEPTH) throw new IOException("Resource tree too deep");
        put(result, path, entry("directory", before, ""));
        try (var child = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
            requireSame(before, attributes(child));
            var names = new ArrayList<Path>();
            for (var entry : child) {
                check(cancelled);
                names.add(entry.getFileName());
                if (names.size() > MAX_ENTRIES)
                    throw new IOException("Resource tree exceeds limit");
            }
            names.sort(Comparator.comparing(Path::toString));
            for (var childName : names)
                scan(
                        child,
                        childName,
                        path.resolve(childName),
                        attributes(child, childName),
                        result,
                        bytes,
                        cancelled,
                        depth + 1);
            requireSame(before, attributes(child));
        }
        requireSame(before, attributes(parent, name));
    }

    private static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory)
            throws IOException {
        var view = directory.getFileAttributeView(BasicFileAttributeView.class);
        if (view == null) throw new IOException("Directory attributes unavailable");
        return view.readAttributes();
    }

    private static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory, Path name)
            throws IOException {
        var view =
                directory.getFileAttributeView(
                        name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) throw new IOException("Resource attributes unavailable");
        return view.readAttributes();
    }

    private static void requireDirectory(BasicFileAttributes attributes, Object key)
            throws IOException {
        if (!attributes.isDirectory() || key == null || !Objects.equals(key, attributes.fileKey()))
            throw new IOException("Resource directory cannot be verified");
    }

    private static void requireSame(BasicFileAttributes first, BasicFileAttributes second)
            throws IOException {
        if (first.fileKey() == null
                || !Objects.equals(first.fileKey(), second.fileKey())
                || first.isDirectory() != second.isDirectory()
                || first.isRegularFile() != second.isRegularFile()
                || first.size() != second.size()
                || !first.lastModifiedTime().equals(second.lastModifiedTime()))
            throw new IOException("Resource changed during observation");
    }

    private static ProjectResourceEntry entry(
            String kind, BasicFileAttributes attributes, String content) {
        return new ProjectResourceEntry(
                kind,
                attributes.fileKey(),
                attributes.size(),
                attributes.lastModifiedTime(),
                content);
    }

    private static void put(
            Map<Path, ProjectResourceEntry> result, Path path, ProjectResourceEntry value)
            throws IOException {
        result.put(path, value);
        if (result.size() > MAX_ENTRIES) throw new IOException("Resource tree exceeds limit");
    }

    private static void check(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new IOException("Resource observation cancelled");
    }
}
