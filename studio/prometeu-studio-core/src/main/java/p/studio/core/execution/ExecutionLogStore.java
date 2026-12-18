package p.studio.core.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import p.studio.api.execution.*;

/** Single-session retention, accessed under the execution session monitor. */
final class ExecutionLogStore {
    private static final int MAX_RECORDS = 2048;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Stored(ExecutionLogEntry entry, int bytes) {}

    private final ArrayDeque<Stored> records = new ArrayDeque<>();
    private final HashMap<NativeLogContext.Identity, ExecutionLogEntry> retained = new HashMap<>();
    private final String storeId = UUID.randomUUID().toString();
    private long nextSequence = 1, generation, localEviction;
    private int bytes;
    private List<ExecutionLogEntry> snapshot = List.of();
    private NativeLogContext.Identity latest;
    private LogHealth health = LogHealth.EMPTY;

    void clear() {
        records.clear();
        retained.clear();
        snapshot = List.of();
        latest = null;
        bytes = 0;
        localEviction = 0;
        health = LogHealth.EMPTY;
        nextSequence = 1;
        generation++;
    }

    void health(LogHealth update) {
        if (health.tail() != LogHealth.Tail.OPEN && update.tail() == LogHealth.Tail.OPEN) return;
        var cursor = update.admittedCursor();
        if (health.admittedCursor() != null) {
            cursor = cursor == null ? health.admittedCursor() : cursor.max(health.admittedCursor());
        }
        health =
                new LogHealth(
                        update.filtered().max(health.filtered()),
                        update.rejectedPayload().max(health.rejectedPayload()),
                        update.quota().max(health.quota()),
                        update.eviction().max(health.eviction()),
                        update.transport().max(health.transport()),
                        0,
                        update.gap() || health.gap(),
                        update.overflow() || health.overflow(),
                        update.tail(),
                        update.finalWatermark() == null
                                ? health.finalWatermark()
                                : update.finalWatermark(),
                        cursor);
    }

    boolean add(
            ExecutionLogSource source,
            ExecutionLogSeverity severity,
            Instant time,
            StructuredLogEvent event) {
        var nativeContext = event.nativeContext();
        if (nativeContext != null) {
            var prior = retained.get(nativeContext.identity());
            if (prior != null) {
                if (prior.severity() != severity || !prior.event().equals(event))
                    throw new IllegalArgumentException("Conflicting native log identity");
                return false;
            }
            if (latest != null) {
                if (!latest.sessionId().equals(nativeContext.sessionId())
                        || !latest.logEpoch().equals(nativeContext.logEpoch()))
                    throw new IllegalArgumentException(
                            "Native log stream changed within the execution attempt");
                if (nativeContext.sequence().compareTo(latest.sequence()) <= 0) return false;
            }
        }
        var entry =
                new ExecutionLogEntry(
                        nextSequence++, time, source, severity, event.message(), event);
        int size;
        try {
            size = JSON.writeValueAsBytes(exportEntry(entry, generation)).length;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Log entry is not serializable", e);
        }
        if (size > MAX_BYTES) {
            localEviction++;
            return true;
        }
        while (records.size() >= MAX_RECORDS || bytes + size > MAX_BYTES) {
            var discarded = records.removeFirst();
            bytes -= discarded.bytes();
            localEviction++;
            var discardedContext = discarded.entry().event().nativeContext();
            if (discardedContext != null) retained.remove(discardedContext.identity());
        }
        records.addLast(new Stored(entry, size));
        snapshot = null;
        if (nativeContext != null) {
            latest = nativeContext.identity();
            retained.put(latest, entry);
        }
        bytes += size;
        return true;
    }

    List<ExecutionLogEntry> entries() {
        if (snapshot == null) snapshot = records.stream().map(Stored::entry).toList();
        return snapshot;
    }

    ExecutionLogPage query(ExecutionLogQuery query) {
        return ExecutionLogPage.query(
                entries(), query, health.withLocalEviction(localEviction), generation);
    }

    String export(ExecutionLogPage page) {
        var response = JSON.createObjectNode();
        response.put("generation", page.generation());
        response.put("oldestSequence", page.oldestSequence());
        response.put("newestSequence", page.newestSequence());
        response.put("nextAfterSequence", page.nextAfterSequence());
        response.set("health", JSON.valueToTree(page.health()));
        var entries = response.putArray("entries");
        page.entries().forEach(entry -> entries.add(exportEntry(entry, page.generation())));
        return response.toString();
    }

    private ObjectNode exportEntry(ExecutionLogEntry entry, long generation) {
        var row = JSON.createObjectNode();
        var event = entry.event();
        row.put("sequence", entry.sequence());
        row.put("receivedAt", entry.timestamp().toString());
        row.put("source", entry.source().name());
        row.put("severity", entry.severity().name());
        row.put("name", event.name());
        row.put("category", event.category());
        row.put("template", event.template());
        row.put("message", event.message());
        if (event.tag() != null) row.put("tag", event.tag());
        var properties = row.putObject("properties");
        event.properties()
                .forEach((key, scalar) -> {
                    var value = properties.putObject(key);
                    value.put("type", scalar.type());
                    value.set("value", JSON.valueToTree(scalar.wireValue()));
                });
        if (!event.context().isEmpty()) row.set("context", JSON.valueToTree(event.context()));
        var context = event.nativeContext();
        if (context == null) {
            var identity = row.putObject("identity");
            identity.put("sessionId", storeId);
            identity.put("logEpoch", generation);
            identity.put("sequence", entry.sequence());
        } else {
            row.set("nativeContext", JSON.valueToTree(context));
        }
        return row;
    }
}
