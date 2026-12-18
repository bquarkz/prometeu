package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectFiles.Entry;
import p.studio.api.project.ProjectFiles.Kind;

class ProjectFileTreeTest {
    @TempDir Path temp;

    @Test
    void listsAuthoredEntriesAndSeparatesTechnicalFilesFromTheTree() throws IOException {
        var root = Files.createDirectory(temp.resolve("project"));
        for (String path :
                List.of(
                        "prometeu.json",
                        "src/main.pbs",
                        "assets/build/icon.png",
                        "docs/guide.md",
                        "cartridge/manifest.json",
                        ".gitignore",
                        ".git",
                        ".studio/session.json",
                        ".workspace/cached.pbs",
                        ".codex/config.toml",
                        "build/generated.pbx",
                        "target/stale.pbx",
                        "out/render.png",
                        "assets/.cache/image.png",
                        "docs/guide.md~",
                        ".DS_Store")) {
            write(root, path);
        }
        var before = inventory(root);
        var children = new ProjectFileTree(root).scan(() -> false);

        assertEquals(
                List.of("assets", "cartridge", "docs", "src", ".gitignore", "prometeu.json"),
                children.stream().map(Entry::name).toList());
        assertEquals(
                List.of(
                        "assets",
                        "assets/build",
                        "assets/build/icon.png",
                        "cartridge",
                        "cartridge/manifest.json",
                        "docs",
                        "docs/guide.md",
                        "src",
                        "src/main.pbs",
                        ".gitignore",
                        "prometeu.json"),
                children.stream().flatMap(ProjectFileTreeTest::paths).toList());
        assertEquals(Kind.DIRECTORY, children.getFirst().kind());
        assertEquals(Kind.FILE, children.getLast().kind());
        assertEquals(before, inventory(root));
        assertEquals("src/main.pbs", Files.readString(root.resolve("src/main.pbs")));
    }

    @Test
    void skipsLinksAndRejectsReplacingTheAdmittedRootWithALink() throws IOException {
        var root = Files.createDirectory(temp.resolve("project"));
        var outside = Files.createDirectory(temp.resolve("outside"));
        write(root, "src/main.pbs");
        write(outside, "unowned.pbs");
        try {
            Files.createSymbolicLink(root.resolve("external"), outside);
            Files.createSymbolicLink(root.resolve("alias.pbs"), root.resolve("src/main.pbs"));
            Files.createSymbolicLink(root.resolve("src/cycle"), root);
        } catch (UnsupportedOperationException | FileSystemException unavailable) {
            assumeTrue(false, "Symbolic links unavailable in the test filesystem: " + unavailable);
        }
        var tree = new ProjectFileTree(root);
        assertEquals(
                List.of("src", "src/main.pbs"),
                tree.scan(() -> false).stream().flatMap(ProjectFileTreeTest::paths).toList());

        Files.move(root, temp.resolve("former-project"));
        Files.createSymbolicLink(root, outside);
        assertThrows(IOException.class, () -> tree.scan(() -> false));
    }

    @Test
    void marksOnlyManagedProjectDataThatIsVisibleInFiles() throws IOException {
        var root = Files.createDirectory(temp.resolve("managed-project"));
        for (String path :
                List.of(
                        "prometeu.json",
                        "assets/bank/icon.png",
                        "assets/.cache/image.png",
                        "scenes/level.json",
                        "prefabs/actors/player.json",
                        ".gitignore",
                        "README.md",
                        "behaviours/player.pbs",
                        "src/main.pbs",
                        "src/assets/icon.png",
                        "src/prometeu.json",
                        "assets-export/copy.png")) {
            write(root, path);
        }
        var entries =
                new ProjectFileTree(root)
                        .scan(() -> false).stream().flatMap(ProjectFileTreeTest::entries).toList();
        assertEquals(
                Set.of(
                        "assets",
                        "assets/bank",
                        "assets/bank/icon.png",
                        "scenes",
                        "scenes/level.json",
                        "prefabs",
                        "prefabs/actors",
                        "prefabs/actors/player.json",
                        "prometeu.json"),
                Set.copyOf(
                        entries.stream()
                                .filter(Entry::studioManaged)
                                .map(Entry::relativePath)
                                .toList()));
        assertEquals(
                Set.of(
                        "assets-export",
                        "assets-export/copy.png",
                        "behaviours",
                        "behaviours/player.pbs",
                        "src",
                        "src/assets",
                        "src/assets/icon.png",
                        "src/main.pbs",
                        "src/prometeu.json",
                        ".gitignore",
                        "README.md"),
                Set.copyOf(
                        entries.stream()
                                .filter(entry -> !entry.studioManaged())
                                .map(Entry::relativePath)
                                .toList()));
    }

    @Test
    void leavesManagedRootNamesWithTheWrongKindUnderOrdinaryAuthorship() throws IOException {
        var root = Files.createDirectory(temp.resolve("other-kinds"));
        write(root, "assets");
        write(root, "prometeu.json/readme.md");

        assertTrue(
                new ProjectFileTree(root)
                        .scan(() -> false).stream()
                                .flatMap(ProjectFileTreeTest::entries)
                                .noneMatch(Entry::studioManaged));
    }

    @Test
    void nestedProjectsStayVisibleWithoutFileActions() throws IOException {
        var root = Files.createDirectory(temp.resolve("main-project"));
        for (String path :
                List.of(
                        "prometeu.json",
                        "src/main.pbs",
                        "examples/inner/prometeu.json",
                        "examples/inner/src/nested.pbs")) write(root, path);
        Files.createDirectory(root.resolve("empty"));
        var all =
                new ProjectFileTree(root)
                        .scan(() -> false).stream().flatMap(ProjectFileTreeTest::entries).toList();
        assertEquals(
                Set.of("empty", "src", "src/main.pbs", "examples"),
                Set.copyOf(
                        all.stream()
                                .filter(Entry::fileActionsAllowed)
                                .map(Entry::relativePath)
                                .toList()));
        assertTrue(
                all.stream()
                        .anyMatch(entry ->
                                entry.relativePath().equals("examples/inner/src/nested.pbs")));
    }

    @Test
    void reportsAnUnavailableBranchAndKeepsItsSibling() throws IOException {
        var root = Files.createDirectory(temp.resolve("project"));
        var restricted = Files.createDirectory(root.resolve("assets"));
        write(restricted, "secret.txt");
        write(root, "visible.txt");
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(restricted);
        try {
            Files.setPosixFilePermissions(restricted, Set.of());
            assumeTrue(
                    !Files.isReadable(restricted),
                    "The test user can bypass directory permissions");
            var entries = new ProjectFileTree(root).scan(() -> false);
            var unavailable =
                    entries.stream()
                            .filter(entry -> entry.name().equals("assets"))
                            .findFirst()
                            .orElseThrow();
            assertTrue(unavailable.unreadable());
            assertTrue(unavailable.studioManaged());
            assertTrue(unavailable.children().isEmpty());
            assertTrue(
                    entries.stream()
                            .anyMatch(entry ->
                                    entry.name().equals("visible.txt") && !entry.unreadable()));
        } finally {
            Files.setPosixFilePermissions(restricted, original);
        }
    }

    @Test
    void cancellationDoesNotReturnAPartialTree() throws IOException {
        var root = Files.createDirectory(temp.resolve("project"));
        write(root, "src/main.pbs");
        write(root, "docs/guide.md");
        var checks = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () -> new ProjectFileTree(root).scan(() -> checks.incrementAndGet() >= 4));
    }

    private static void write(Path root, String relative) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, relative);
    }

    private static List<Path> inventory(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.sorted().toList();
        }
    }

    private static Stream<String> paths(Entry entry) {
        return entries(entry).map(Entry::relativePath);
    }

    private static Stream<Entry> entries(Entry entry) {
        return Stream.concat(
                Stream.of(entry), entry.children().stream().flatMap(ProjectFileTreeTest::entries));
    }
}
