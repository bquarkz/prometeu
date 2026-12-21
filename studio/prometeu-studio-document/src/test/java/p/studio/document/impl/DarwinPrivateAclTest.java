package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.MAC)
class DarwinPrivateAclTest {
    @TempDir Path temp;

    @Test
    void verifiesIdentityAndRejectsMismatchedFile() throws Exception {
        var first = Files.createFile(temp.toRealPath().resolve("first"));
        var second = Files.createFile(temp.toRealPath().resolve("second"));
        Files.setPosixFilePermissions(first, PosixFilePermissions.fromString("rw-------"));
        Files.setPosixFilePermissions(second, PosixFilePermissions.fromString("rw-------"));
        var key =
                Files.readAttributes(first, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                        .fileKey();
        DarwinPrivateAcl.requireNone(first, key, false);
        assertThrows(IOException.class, () -> DarwinPrivateAcl.requireNone(second, key, false));
        var chmod =
                new ProcessBuilder("chmod", "+a", "everyone allow read", first.toString()).start();
        assertEquals(0, chmod.waitFor());
        assertThrows(IOException.class, () -> DarwinPrivateAcl.requireNone(first, key, false));
    }
}
