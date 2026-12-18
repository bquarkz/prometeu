package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiagnosticNavigationTest {
    @TempDir Path root;

    @Test
    void unicodeRangeIsSelectedOnlyForMatchingAdmittedRevision() throws Exception {
        Path file = root.resolve("main.pbs");
        byte[] bytes = "// á 😀\r\nfn x() {}\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var origin =
                Map.<String, Object>of(
                        "uri",
                        file.toUri().toString(),
                        "revision",
                        sha,
                        "range",
                        Map.of(
                                "start",
                                Map.of("line", 1, "character", 3),
                                "end",
                                Map.of("line", 1, "character", 4)));
        var current = DiagnosticNavigation.read(root, origin);
        assertEquals("x", current.text().substring(current.start(), current.end()));
        Files.writeString(file, "changed");
        var stale = DiagnosticNavigation.read(root, origin);
        assertTrue(stale.status().startsWith("Stale"));
        assertEquals(0, stale.start());
        assertEquals(0, stale.end());
        assertNull(DiagnosticNavigation.read(root.resolve("other"), origin).path());
        assertNull(
                DiagnosticNavigation.read(root, Map.of("uri", "prometeu-source:unowned")).path());
        assertNull(DiagnosticNavigation.read(root, Map.of()).path());
    }

    @Test
    void strictSharedReadPreservesDiagnosticTextAndByteRevisionWithBom() throws Exception {
        final var text = "\ufeffa\0😀\r\n";
        final var bytes = text.getBytes(StandardCharsets.UTF_8);
        final var file = root.resolve("existing.pbs");
        Files.write(file, bytes);
        final var sha =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        final var origin =
                Map.<String, Object>of(
                        "uri",
                        file.toUri().toString(),
                        "revision",
                        sha,
                        "range",
                        Map.of(
                                "start",
                                Map.of("line", 0, "character", 3),
                                "end",
                                Map.of("line", 0, "character", 5)));
        final var result = DiagnosticNavigation.read(root, origin);
        assertEquals(text, result.text());
        assertEquals("😀", result.text().substring(result.start(), result.end()));
        assertEquals("Current source · read-only", result.status());

        Files.write(file, new byte[] {(byte) 0xf0, (byte) 0x80});
        assertNull(DiagnosticNavigation.read(root, origin).path());
        Files.write(file, new byte[4 * 1024 * 1024 + 1]);
        assertEquals(
                "Source exceeds navigation limit",
                DiagnosticNavigation.read(root, origin).status());
    }
}
