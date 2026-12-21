package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;

class FileDraftStoreTest {
    @TempDir Path temp;

    @Test
    @EnabledOnOs(OS.MAC)
    void rejectsExtendedAcl() throws Exception {
        var root = temp.toRealPath().resolve("private");
        var store = new FileDraftStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        store.save(key, new Draft("text", new byte[0], null, null));
        Path file;
        try (var paths = Files.walk(root)) {
            file =
                    paths.filter(path -> path.toString().endsWith(".draft"))
                            .findFirst()
                            .orElseThrow();
        }
        assertEquals(
                0,
                new ProcessBuilder("chmod", "+a", "everyone allow read", file.toString())
                        .start()
                        .waitFor());
        assertThrows(IOException.class, () -> store.load(key));
        assertThrows(IOException.class, store::list);
    }

    @Test
    void rejectsPublicDraftAndSymbolicLink() throws Exception {
        var root = temp.toRealPath().resolve("private");
        var store = new FileDraftStore(root);
        var key = new DocumentKey("project", Path.of("source.pbs"));
        store.save(key, new Draft("text", new byte[0], null, null));
        Path file;
        try (var paths = Files.walk(root)) {
            file =
                    paths.filter(path -> path.toString().endsWith(".draft"))
                            .findFirst()
                            .orElseThrow();
        }
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(IOException.class, () -> store.load(key));
        assertThrows(IOException.class, store::list);
        Files.delete(file);
        Files.createSymbolicLink(file, temp.resolve("outside"));
        assertThrows(IOException.class, () -> store.load(key));
        assertThrows(IOException.class, store::list);
        assertThrows(IOException.class, () -> store.remove(key));
    }
}
