package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader.Issue;
import p.studio.api.project.ProjectSourceReader.Origin;
import p.studio.api.project.ProjectSourceReader.Problem;
import p.studio.api.project.ProjectSourceReader.Snapshot;

final class ProjectSourceFileReaderTest {
    @TempDir Path temp;
    private Path root;
    private ProjectSourceFileReader reader;

    @BeforeEach
    void captureProjectRoot() throws Exception {
        try (var filesystemRoot = Files.newDirectoryStream(temp.toRealPath().getRoot())) {
            assumeTrue(
                    filesystemRoot instanceof SecureDirectoryStream<?>,
                    "Provider cannot anchor a local source read");
        }
        root = Files.createDirectory(temp.resolve("project")).toRealPath();
        reader = new ProjectSourceFileReader(root);
    }

    @Test
    void readsLocalTextAsOneIdentityAcrossFilesAndAdmittedSolutionPaths() throws Exception {
        final var file = write("src/nested/plain", "💡\r\n");
        final var first =
                assertInstanceOf(
                        Snapshot.class, reader.read("src/nested/plain", "text", () -> false));
        final var second =
                assertInstanceOf(
                        Snapshot.class,
                        reader.readAdmitted(file.toRealPath(), "fixture", () -> false));
        assertEquals(first.id(), second.id());
        assertEquals(first.format(), second.format());
        assertEquals("src/nested/plain", first.path());
        assertEquals("text", first.languageId());
        assertEquals("fixture", second.languageId());
        assertEquals("💡\r\n", first.text());
        assertEquals(Origin.PROJECT, first.origin());

        final var manifest = write("prometeu.json", "{}\n");
        final var asset = write("assets/metadata.json", "{ \"note\": true }\n");
        assertEquals(
                Origin.STUDIO_MANAGED,
                assertInstanceOf(Snapshot.class, reader.read("prometeu.json", "text", () -> false))
                        .origin());
        assertEquals(
                Origin.STUDIO_MANAGED,
                assertInstanceOf(
                                Snapshot.class,
                                reader.readAdmitted(asset.toRealPath(), "text", () -> false))
                        .origin());
        assertEquals("{}\n", Files.readString(manifest));
        try (var files = Files.walk(root)) {
            assertEquals(
                    List.of("assets/metadata.json", "prometeu.json", "src/nested/plain"),
                    files.filter(Files::isRegularFile)
                            .map(root::relativize)
                            .map(Path::toString)
                            .sorted()
                            .toList());
        }
    }

    @Test
    void refusesHiddenDirectoriesLinksAbsoluteSelectorsTraversalAndCaseAliases() throws Exception {
        final var outside = Files.writeString(temp.resolve("outside.pbs"), "Outside");
        final var local = write("src/ReadMe.pbs", "Inside");
        write(".studio/notes.txt", "Internal");
        write("nested/.git/settings", "Internal");
        write("build/output.pbs", "Generated");
        write("src/temporary.tmp", "Temporary");
        Files.createSymbolicLink(root.resolve("leaf.pbs"), outside);
        Files.createSymbolicLink(root.resolve("alias"), local.getParent());

        for (final var selector :
                List.of(
                        "",
                        "../outside.pbs",
                        "src/../prometeu.json",
                        "src/./ReadMe.pbs",
                        "src//ReadMe.pbs",
                        "src/readme.pbs",
                        outside.toString(),
                        ".studio/notes.txt",
                        "nested/.git/settings",
                        "build/output.pbs",
                        "src/temporary.tmp",
                        "src",
                        "leaf.pbs",
                        "alias/ReadMe.pbs",
                        "missing.pbs")) {
            assertEquals(
                    Issue.NOT_ADMITTED,
                    assertInstanceOf(
                                    Problem.class,
                                    reader.read(selector, "text", () -> false),
                                    selector)
                            .issue(),
                    selector);
        }
        assertEquals(
                Issue.NOT_ADMITTED,
                assertInstanceOf(
                                Problem.class,
                                reader.readAdmitted(outside.toRealPath(), "text", () -> false))
                        .issue());
        assertEquals(
                "Inside",
                assertInstanceOf(
                                Snapshot.class,
                                reader.read("src/ReadMe.pbs", "fixture", () -> false))
                        .text());
    }

    @Test
    void detectsAReplacedRootAndRejectsCaptureFailure() throws Exception {
        write("source.pbs", "original");
        Files.move(root, temp.resolve("retired"));
        Files.createDirectory(root);
        write("source.pbs", "replacement");
        assertEquals(
                Issue.CHANGED,
                assertInstanceOf(Problem.class, reader.read("source.pbs", "fixture", () -> false))
                        .issue());

        final var unavailable = new ProjectSourceFileReader(temp.resolve("missing-project"));
        assertEquals(
                Issue.UNAVAILABLE,
                assertInstanceOf(
                                Problem.class,
                                unavailable.read("source.pbs", "fixture", () -> false))
                        .issue());
    }

    @Test
    void rejectsASymlinkInsertedIntoTheCapturedRootPath() throws Exception {
        final var parent = Files.createDirectory(temp.resolve("container"));
        final var nestedRoot = Files.createDirectory(parent.resolve("nested"));
        Files.writeString(nestedRoot.resolve("source.pbs"), "original");
        final var nestedReader = new ProjectSourceFileReader(nestedRoot);
        final var displaced = Files.move(parent, temp.resolve("retired-container"));
        Files.createSymbolicLink(parent, displaced);

        assertInstanceOf(Problem.class, nestedReader.read("source.pbs", "fixture", () -> false));
    }

    @Test
    void observesCancellationBeforeOpeningAnEntry() throws Exception {
        write("source.pbs", "local");
        assertThrows(
                CancellationException.class, () -> reader.read("source.pbs", "text", () -> true));
        assertEquals(
                "local",
                assertInstanceOf(Snapshot.class, reader.read("source.pbs", "text", () -> false))
                        .text());
    }

    @Test
    void creationReceiptRejectsSubsequentChanges() throws Exception {
        var creation = reader.createForMutation("created.pbs", "initial", () -> false);
        var original = reader.observeForDelete("created.pbs", "text", () -> false);
        assertTrue(creation.matches(original));
        Files.writeString(root.resolve("created.pbs"), "changed");
        var changed = reader.observeForDelete("created.pbs", "text", () -> false);
        assertFalse(creation.matches(changed));
    }

    @Test
    void deletionRefusesAFileChangedAfterPreparation() throws Exception {
        var path = write("source.pbs", "original");
        var original = reader.observeForDelete("source.pbs", "text", () -> false);
        Files.writeString(path, "changed");
        assertThrows(IOException.class, () -> reader.delete(original, () -> false));
        assertEquals("changed", Files.readString(path));
    }

    private Path write(String relative, String text) throws Exception {
        final var target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        return Files.writeString(target, text);
    }
}
