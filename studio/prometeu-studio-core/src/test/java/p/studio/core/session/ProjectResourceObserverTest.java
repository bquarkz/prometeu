package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.session.ResourceEditContext;
import p.studio.api.session.ResourceEditDescription;
import p.studio.core.project.ProjectSourceFileReader;

final class ProjectResourceObserverTest {
    @TempDir Path temp;

    @Test
    void capturesResourceTreesAndRejectsChangesAndLinks() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        try (var stream = Files.newDirectoryStream(root)) {
            assumeTrue(stream instanceof SecureDirectoryStream<?>);
        }
        var bank = Files.createDirectories(root.resolve("assets/bank"));
        Files.write(bank.resolve("image.bin"), new byte[] {0, 1, 2});
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/main.pbs"), "source");
        var observer = new ProjectResourceObserver(new ProjectSourceFileReader(root));
        var description =
                new ResourceEditDescription(
                        new ResourceEditContext("Move bank", List.of("assets/bank", "assets/new")),
                        List.of("src/main.pbs"));
        var before = observer.observe(description, () -> false);
        assertEquals("missing", before.entries().get(Path.of("assets/new")).kind());
        assertEquals(before, observer.observe(description, () -> false));
        Files.write(bank.resolve("image.bin"), new byte[] {0, 1, 3});
        assertNotEquals(before, observer.observe(description, () -> false));
        Files.createSymbolicLink(bank.resolve("link"), temp.resolve("outside"));
        assertThrows(IOException.class, () -> observer.observe(description, () -> false));
        assertThrows(IOException.class, () -> observer.observe(description, () -> true));
    }

    @Test
    void rejectsReplacementOfTheAnchoredProjectRoot() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        try (var stream = Files.newDirectoryStream(root)) {
            assumeTrue(stream instanceof SecureDirectoryStream<?>);
        }
        Files.createDirectory(root.resolve("assets"));
        var observer = new ProjectResourceObserver(new ProjectSourceFileReader(root));
        Files.move(root, temp.toRealPath().resolve("old"));
        Files.createDirectory(root);
        var description =
                new ResourceEditDescription(
                        new ResourceEditContext("Review", List.of("assets")), List.of());
        assertThrows(IOException.class, () -> observer.observe(description, () -> false));
    }
}
