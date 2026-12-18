package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;
import p.studio.api.execution.StructuredLogEvent;

class GuestLogWireConformanceTest {
    final ObjectMapper mapper = new ObjectMapper();

    @Test
    void canonicalRuntimeCasesKeepTemplatesAndTypedValues() throws Exception {
        String protocol =
                System.getProperty(
                        "studio.test.protocolFixtures",
                        "../../runtime/devtools/studio-protocol/fixtures");
        var canonical = Path.of(protocol).resolve("../../log-events/events.json").normalize();
        try (var resource =
                Files.isRegularFile(canonical)
                        ? Files.newInputStream(canonical)
                        : getClass()
                                .getResourceAsStream("/studio-protocol/fixtures/log-events.json")) {
            assertNotNull(resource);
            var fixture = mapper.readTree(resource);
            var page =
                    mapper.createObjectNode()
                            .put("sessionId", "session")
                            .put("logEpoch", 0)
                            .put("oldestSequence", 0)
                            .put("newestSequence", fixture.size() - 1)
                            .put("nextAfterSequence", fixture.size() - 1)
                            .put("gap", false)
                            .put("overflow", false);
            var counters = page.putObject("health");
            for (var counter :
                    List.of("filtered", "rejectedPayload", "quota", "eviction", "transport"))
                counters.put(counter, 0);
            var events = page.putArray("events");
            for (int i = 0; i < fixture.size(); i++) {
                var exemplar = fixture.get(i);
                var event = ((ObjectNode) exemplar.path("packet")).deepCopy();
                event.put("sequence", i)
                        .put("timestampMs", 0)
                        .put("frame", 0)
                        .put("source", "app")
                        .put("appId", "00000000-0000-4000-8000-000000000001")
                        .put("level", "info");
                event.set("message", exemplar.path("message"));
                events.add(event);
            }
            var logs = HeadlessWire.logs(page, "session", null, 32);
            assertEquals(fixture.size(), logs.events().size());
            for (var logged : logs.events()) {
                var event = logged.event();
                assertEquals(
                        event.message(),
                        StructuredLogEvent.render(event.template(), event.properties()));
            }
            var report = logs.events().get(1).event();
            assertEquals("Guest test report", report.message());
            assertEquals(
                    GuestTests.EventKind.assertion,
                    new GuestEventDecoder(mapper)
                            .decode((String) report.properties().get("report").value())
                            .kind());
            var exact = logs.events().getLast().event().properties();
            assertEquals(BigInteger.valueOf(Long.MIN_VALUE), exact.get("signed").value());
            assertEquals(new BigInteger("18446744073709551615"), exact.get("unsigned").value());
            assertEquals(0.125d, exact.get("ratio").value());
            assertEquals(Boolean.FALSE, exact.get("ready").value());
            assertNull(exact.get("empty").value());
            assertTrue(exact.get("text").render().endsWith("𐐷"));
            assertThrows(
                    AutomationException.class,
                    () -> {
                        ((ObjectNode) events.get(0)).put("template", "{missing}");
                        HeadlessWire.logs(page, "session", null, 32);
                    });
        }
    }
}
