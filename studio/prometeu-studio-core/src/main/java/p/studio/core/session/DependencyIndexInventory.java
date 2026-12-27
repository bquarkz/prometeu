package p.studio.core.session;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.ProjectHighlightDependencyIndex;
import p.vfs.impl.CatalogVfs;
import p.vfs.impl.CatalogVfsSource;

/** Observes only the fixed published index in each dependency root admitted by the graph. */
final class DependencyIndexInventory implements AutoCloseable {
    static final String INDEX = "authoring-resources-v1.json";
    private final Supplier<List<Path>> admittedRoots;
    private final CatalogVfs vfs = new CatalogVfs(this::load);
    private Map<Path, Path> roots = Map.of();
    private Optional<List<Path>> admitted = Optional.empty();

    record Snapshot(
            boolean available,
            Optional<List<Path>> admittedRoots,
            List<ProjectHighlightDependencyIndex> indices) {
        List<Path> roots() {
            return admittedRoots.orElse(List.of());
        }
    }

    DependencyIndexInventory(Supplier<List<Path>> admittedRoots) {
        this.admittedRoots = admittedRoots;
    }

    private Map<Path, CatalogVfsSource> load() throws IOException {
        var members = new LinkedHashMap<Path, CatalogVfsSource>();
        var next = new LinkedHashMap<Path, Path>();
        admitted = currentRoots();
        if (admitted.isEmpty()) throw new IOException("Dependency roots unavailable");
        for (var root : admitted.orElseThrow()) {
            try {
                open(root).close();
            } catch (NoSuchFileException absent) {
                continue;
            }
            var key =
                    Path.of(
                            java.util.Base64.getUrlEncoder()
                                    .withoutPadding()
                                    .encodeToString(
                                            root.toString().getBytes(StandardCharsets.UTF_8)));
            next.put(key, root);
            members.put(
                    key,
                    new CatalogVfsSource() {
                        public String id() {
                            return root.toString();
                        }

                        public InputStream open() throws IOException {
                            return DependencyIndexInventory.open(root);
                        }
                    });
        }
        roots = Map.copyOf(next);
        return members;
    }

    synchronized Snapshot capture() throws IOException {
        vfs.refresh();
        if (vfs.snapshot().degraded())
            throw new IOException("Dependency resource inventory unavailable");
        var result = new ArrayList<ProjectHighlightDependencyIndex>();
        for (var item : roots.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            var read = vfs.readWithEntry(item.getKey());
            var decoder = StandardCharsets.UTF_8.newDecoder();
            var text = decoder.decode(java.nio.ByteBuffer.wrap(read.bytes())).toString();
            result.add(
                    new ProjectHighlightDependencyIndex(
                            item.getValue(),
                            text,
                            new SourceRevision(read.entry().id(), read.entry().revision())));
        }
        return new Snapshot(true, admitted, List.copyOf(result));
    }

    synchronized Snapshot unavailableSnapshot() {
        return new Snapshot(false, admitted, List.of());
    }

    /** Reads the admission graph without inspecting any dependency source or resource files. */
    Optional<List<Path>> currentRoots() {
        try {
            return Optional.of(
                    admittedRoots.get().stream()
                            .map(path -> path.toAbsolutePath().normalize())
                            .distinct()
                            .sorted()
                            .toList());
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    synchronized boolean isCurrent(Snapshot captured) {
        try {
            return capture().equals(captured);
        } catch (IOException | RuntimeException failure) {
            return !captured.available();
        }
    }

    private static InputStream open(Path root) throws IOException {
        var stream = Files.newDirectoryStream(root.getRoot());
        if (!(stream instanceof SecureDirectoryStream<Path> secure)) {
            stream.close();
            throw new IOException("Secure dependency index access unavailable");
        }
        var opened = new ArrayList<java.nio.file.DirectoryStream<Path>>();
        opened.add(stream);
        try {
            var current = secure;
            for (var segment : root) {
                current = current.newDirectoryStream(segment, LinkOption.NOFOLLOW_LINKS);
                opened.add(current);
            }
            var channel =
                    current.newByteChannel(
                            Path.of(INDEX),
                            Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
            return new FilterInputStream(java.nio.channels.Channels.newInputStream(channel)) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        for (int i = opened.size() - 1; i >= 0; i--) opened.get(i).close();
                    }
                }
            };
        } catch (IOException | RuntimeException failure) {
            for (int i = opened.size() - 1; i >= 0; i--)
                try {
                    opened.get(i).close();
                } catch (IOException suppressed) {
                    failure.addSuppressed(suppressed);
                }
            throw failure;
        }
    }

    @Override
    public synchronized void close() {
        vfs.close();
    }
}
