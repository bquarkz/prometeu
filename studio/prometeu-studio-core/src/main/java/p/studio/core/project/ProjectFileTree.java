package p.studio.core.project;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectFiles;

/** Lists project-relative entries without reading file contents or following child links. */
public final class ProjectFileTree implements ProjectFiles {
    private static final Comparator<Entry> ORDER =
            Comparator.comparing((Entry entry) -> entry.kind() != Kind.DIRECTORY)
                    .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Entry::name);

    private final Path root;

    private record Branch(List<Entry> children, boolean nestedProject) {}

    public ProjectFileTree(Path projectRoot) {
        root = existingRoot(projectRoot);
    }

    private static Path existingRoot(Path projectRoot) {
        try {
            return projectRoot.toRealPath();
        } catch (IOException unavailable) {
            return projectRoot.toAbsolutePath().normalize();
        }
    }

    @Override
    public List<Entry> scan(BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !root.equals(root.toRealPath())) {
            throw new IOException("Project directory is unavailable");
        }
        var entries = new ArrayList<Entry>();
        var branches = new ArrayDeque<Branch>();
        branches.push(new Branch(entries, false));
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path directory, BasicFileAttributes attributes) throws IOException {
                        checkCancelled(cancelled);
                        if (directory.equals(root)) {
                            if (!root.equals(directory.toRealPath())) {
                                throw new IOException("Project directory changed");
                            }
                            return FileVisitResult.CONTINUE;
                        }
                        Path relative = root.relativize(directory);
                        if (ProjectFileVisibility.hidesDirectory(relative)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        try {
                            if (!directory.equals(directory.toRealPath())) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        } catch (IOException failure) {
                            branches.peek()
                                    .children()
                                    .add(entry(relative, Kind.DIRECTORY, true, false, List.of()));
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        final var nested =
                                branches.peek().nestedProject()
                                        || !Files.notExists(
                                                directory.resolve("prometeu.json"),
                                                LinkOption.NOFOLLOW_LINKS);
                        branches.push(new Branch(new ArrayList<>(), nested));
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                            throws IOException {
                        checkCancelled(cancelled);
                        if (file.equals(root)) {
                            throw new IOException("Project directory changed");
                        }
                        Path relative = root.relativize(file);
                        if (attributes.isRegularFile()
                                && !ProjectFileVisibility.hidesFile(relative)) {
                            final var branch = branches.peek();
                            branch.children()
                                    .add(
                                            entry(
                                                    relative,
                                                    Kind.FILE,
                                                    false,
                                                    !branch.nestedProject(),
                                                    List.of()));
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException failure)
                            throws IOException {
                        checkCancelled(cancelled);
                        if (file.equals(root)) {
                            throw failure;
                        }
                        Path relative = root.relativize(file);
                        if (!Files.isSymbolicLink(file)
                                && !ProjectFileVisibility.hidesDirectory(relative)
                                && !ProjectFileVisibility.hidesFile(relative)) {
                            branches.peek()
                                    .children()
                                    .add(entry(relative, Kind.UNKNOWN, true, false, List.of()));
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                            throws IOException {
                        checkCancelled(cancelled);
                        if (directory.equals(root)) {
                            if (failure != null) {
                                throw failure;
                            }
                            if (!root.equals(directory.toRealPath())) {
                                throw new IOException("Project directory changed");
                            }
                        } else {
                            var branch = branches.pop();
                            branch.children().sort(ORDER);
                            branches.peek()
                                    .children()
                                    .add(
                                            entry(
                                                    root.relativize(directory),
                                                    Kind.DIRECTORY,
                                                    failure != null,
                                                    !branch.nestedProject(),
                                                    branch.children()));
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        checkCancelled(cancelled);
        entries.sort(ORDER);
        return List.copyOf(entries);
    }

    private static Entry entry(
            Path relative,
            Kind kind,
            boolean unreadable,
            boolean ownedProject,
            List<Entry> children) {
        String portablePath =
                relative.toString().replace(relative.getFileSystem().getSeparator(), "/");
        final var managed = ProjectFileOwnership.isStudioManaged(relative, kind);
        return new Entry(
                relative.getFileName().toString(),
                portablePath,
                kind,
                unreadable,
                managed,
                ownedProject && !unreadable && !managed,
                children);
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }
}
