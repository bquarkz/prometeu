package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryBenchmarkProtocolTest {
    @TempDir Path temp;

    private Path manifest(List<List<Object>> actions) throws Exception {
        Path original = temp.resolve("pbs/src/original.pbs");
        Files.createDirectories(original.getParent());
        Files.writeString(original, "abc");
        Path manifest = temp.resolve("manifest.json");
        new ObjectMapper().writeValue(manifest.toFile(), Map.of("schema", 1, "clockUnit", "ns", "corpus", temp.toString(),
                "cells", List.of(Map.of("frontend", "pbs", "kib", 10, "load", "multi", "documentCount", 3,
                        "originalPath", original.toString(), "originalSha256", RecoveryBenchmarkProtocol.hash("abc"),
                        "normalizedInitialSha256", RecoveryBenchmarkProtocol.hash("abc"), "actions", actions))));
        return manifest;
    }

    private List<Object> action(int index, long due, int document, int revision, String text) throws Exception {
        return List.of(index, due, document, revision, 3, "w", RecoveryBenchmarkProtocol.hash(text));
    }

    @Test void visualReadinessAcceptsOnlyAnExactPrefixOrItsDeclaredInsertSuccessor() {
        assertTrue(RecoveryBenchmarkProtocol.successor("abcwdef", "abcwdef", 4));
        assertTrue(RecoveryBenchmarkProtocol.successor("abcwwwdef", "abcwdef", 4));
        assertFalse(RecoveryBenchmarkProtocol.successor("abcdef", "abcwdef", 4));
        assertFalse(RecoveryBenchmarkProtocol.successor("abcwxdef", "abcwdef", 4));
        assertFalse(RecoveryBenchmarkProtocol.successor("abcwwwxyz", "abcwdef", 4));
    }

    @Test void tracksIndependentDocumentRevisionsAndOracles() throws Exception {
        var path = manifest(List.of(action(0, 0, 0, 1, "abcw"), action(1, 40_000_000, 1, 1, "abcw"),
                action(2, 80_000_000, 0, 2, "abcww")));
        var cell = RecoveryBenchmarkProtocol.read(path, 0);
        assertEquals(3, cell.actions().size());
        assertEquals(2, cell.actions().get(2).revision());
    }

    @Test void rejectsTamperedOriginalBeforeReplay() throws Exception {
        var path = manifest(List.of(action(0, 0, 0, 1, "abcw")));
        Files.writeString(temp.resolve("pbs/src/original.pbs"), "changed");
        assertThrows(IllegalArgumentException.class, () -> RecoveryBenchmarkProtocol.read(path, 0));
    }

    @Test void rejectsWrongOracleAndRevisionAndReversedSlots() throws Exception {
        var wrongHash = manifest(List.of(action(0, 0, 0, 1, "wrong")));
        assertThrows(IllegalArgumentException.class, () -> RecoveryBenchmarkProtocol.read(wrongHash, 0));
        var wrongRevision = manifest(List.of(action(0, 0, 1, 2, "abcw")));
        assertThrows(IllegalArgumentException.class, () -> RecoveryBenchmarkProtocol.read(wrongRevision, 0));
        var reversed = manifest(List.of(action(0, 40, 0, 1, "abcw"), action(1, 0, 1, 1, "abcw")));
        assertThrows(IllegalArgumentException.class, () -> RecoveryBenchmarkProtocol.read(reversed, 0));
    }
}
