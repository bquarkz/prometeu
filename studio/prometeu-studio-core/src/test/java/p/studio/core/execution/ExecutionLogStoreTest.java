package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.execution.*;
import p.studio.api.runtime.RuntimeLogEntry;

class ExecutionLogStoreTest {
    @Test
    void retainedIdentityDeduplicatesAndConflictingContentFails() {
        var session = new DefaultExecutionSession();
        session.appendRuntimeLog(nativeEvent(1, "first"));
        session.appendRuntimeLog(nativeEvent(1, "first"));
        assertEquals(1, session.queryLogs(ExecutionLogQuery.all()).entries().size());
        assertThrows(
                IllegalArgumentException.class,
                () -> session.appendRuntimeLog(nativeEvent(1, "different")));
        assertEquals(
                "first", session.queryLogs(ExecutionLogQuery.all()).entries().getFirst().message());
    }

    @Test
    void countAndEncodedByteLimitsEvictWithoutAdmittingOldOverlaps() {
        var session = new DefaultExecutionSession();
        for (int i = 0; i < 2049; i++) session.appendRuntimeLog(nativeEvent(i, "short"));
        var first = session.queryLogs(ExecutionLogQuery.all());
        assertEquals(2048, first.entries().size());
        assertEquals(1, first.health().localEviction());
        session.appendRuntimeLog(nativeEvent(0, "short"));
        assertEquals(first, session.queryLogs(ExecutionLogQuery.all()));

        for (int i = 2049; i < 2449; i++)
            session.appendRuntimeLog(nativeEvent(i, "\n".repeat(3000)));
        var oversize = session.queryLogs(ExecutionLogQuery.all());
        assertTrue(oversize.entries().size() < 2048);
        assertTrue(oversize.health().localEviction() > 1);
    }

    @Test
    void queryAndJsonExportUseLosslessPropertiesAndStableCursor() throws Exception {
        var session = new DefaultExecutionSession();
        var max = new BigInteger("18446744073709551615");
        var context =
                new NativeLogContext(
                        "session",
                        "app",
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        max,
                        max,
                        "12345678-1234-4234-8234-1234deadbeef");
        var properties =
                Map.of("code", new LogValue("uint64", max), "explicit", new LogValue("null", null));
        var event =
                new StructuredLogEvent(
                        "test.exact",
                        "test",
                        "{code}\n\n",
                        max + "\n\n",
                        "65535",
                        properties,
                        context);
        session.appendRuntimeLog(
                new RuntimeLogEntry(
                        ExecutionLogSeverity.WARN, event.message(), Instant.EPOCH, event, null));
        session.appendRuntimeLog(nativeEvent(1, "unrelated"));
        var query =
                new ExecutionLogQuery(
                        0,
                        2048,
                        Set.of(ExecutionLogSeverity.WARN),
                        Set.of("app"),
                        "\n\n",
                        properties,
                        "test.exact");
        var page = session.queryLogs(query);
        assertEquals(1, page.entries().size());
        assertEquals(2, page.nextAfterSequence());
        var absent =
                new ExecutionLogQuery(
                        0,
                        2048,
                        Set.of(),
                        Set.of(),
                        "",
                        Map.of("absent", new LogValue("null", null)));
        assertTrue(session.queryLogs(absent).entries().isEmpty());
        var entry = new ObjectMapper().readTree(session.exportLogs(query)).path("entries").get(0);
        assertEquals(max, entry.path("nativeContext").path("timestampMs").bigIntegerValue());
        assertEquals(
                max.toString(), entry.path("properties").path("code").path("value").textValue());
        assertTrue(entry.path("properties").path("explicit").path("value").isNull());
        assertEquals(max + "\n\n", entry.path("message").textValue());

        session.beginPreparationCycle();
        var reset = session.queryLogs(query);
        assertTrue(reset.entries().isEmpty());
        assertTrue(reset.generation() > page.generation());
    }

    @Test
    void sessionExportPreservesATagOnStudioEvents() throws Exception {
        var session = new DefaultExecutionSession();
        var local =
                new StructuredLogEvent(
                        "studio.tagged",
                        "studio",
                        "Local message",
                        "Local message",
                        "7",
                        Map.of(),
                        null);
        session.appendRuntimeLog(
                new RuntimeLogEntry(
                        ExecutionLogSeverity.INFO, local.message(), Instant.EPOCH, local, null));
        var entry =
                new ObjectMapper()
                        .readTree(session.exportLogs(ExecutionLogQuery.all()))
                        .path("entries")
                        .get(0);
        assertEquals("7", entry.path("tag").textValue());
        assertTrue(entry.path("identity").isObject());
        assertFalse(entry.has("nativeContext"));
    }

    @Test
    void fileExportPreservesUtf8TypedValuesAndHealthWithoutMutatingTheSession(
            @TempDir Path directory) throws Exception {
        var session = new DefaultExecutionSession();
        var max = new BigInteger("18446744073709551615");
        var event =
                new StructuredLogEvent(
                        "studio.export",
                        "studio",
                        "ação {counter}",
                        "ação " + max,
                        "7",
                        Map.of("counter", new LogValue("uint64", max)),
                        null);
        var health =
                new LogHealth(
                        BigInteger.ZERO,
                        BigInteger.valueOf(3),
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        0,
                        false,
                        false,
                        LogHealth.Tail.UNKNOWN_TAIL,
                        max,
                        max);
        session.appendRuntimeLog(
                new RuntimeLogEntry(
                        ExecutionLogSeverity.WARN, event.message(), Instant.EPOCH, event, health));
        var query = ExecutionLogQuery.all();
        var snapshot = session.queryLogs(query);
        var target = directory.resolve("console.json");
        Files.writeString(target, "previous export");
        session.exportLogsTo(query, target);

        String json = Files.readString(target, StandardCharsets.UTF_8);
        var exported = new ObjectMapper().readTree(json);
        var entry = exported.path("entries").get(0);
        assertEquals(event.message(), entry.path("message").textValue());
        assertEquals("uint64", entry.at("/properties/counter/type").textValue());
        assertEquals(max.toString(), entry.at("/properties/counter/value").textValue());
        assertEquals(max, exported.at("/health/admittedCursor").bigIntegerValue());
        assertEquals(3, exported.at("/health/rejectedPayload").intValue());
        assertEquals("UNKNOWN_TAIL", exported.at("/health/tail").textValue());
        var occupiedTarget = Files.createDirectory(directory.resolve("occupied.json"));
        var preserved = Files.writeString(occupiedTarget.resolve("sentinel"), "keep");
        assertThrows(IOException.class, () -> session.exportLogsTo(query, occupiedTarget));
        assertEquals(snapshot, session.queryLogs(query));
        assertEquals(json, Files.readString(target));
        assertEquals("keep", Files.readString(preserved));
        try (var items = Files.list(directory)) {
            assertEquals(Set.of(target, occupiedTarget), Set.copyOf(items.toList()));
        }
    }

    private RuntimeLogEntry nativeEvent(int id, String message) {
        var context =
                new NativeLogContext(
                        "session",
                        "vm",
                        BigInteger.ZERO,
                        BigInteger.valueOf(id),
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        null);
        var event =
                new StructuredLogEvent(
                        "test.retention",
                        "test",
                        "{message}",
                        message,
                        "0",
                        Map.of("message", new LogValue("string", message)),
                        context);
        return new RuntimeLogEntry(ExecutionLogSeverity.INFO, message, Instant.EPOCH, event, null);
    }
}
