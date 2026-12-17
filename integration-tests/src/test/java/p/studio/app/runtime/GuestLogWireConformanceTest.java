package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;
import java.math.BigInteger;
import static org.junit.jupiter.api.Assertions.*;

class GuestLogWireConformanceTest {
    final ObjectMapper mapper=new ObjectMapper();
    @Test void canonicalRuntimeCasesKeepTemplatesAndTypedValues() throws Exception {
        String protocol = System.getProperty("studio.test.protocolFixtures", "../../runtime/devtools/studio-protocol/fixtures");
        var canonical = java.nio.file.Path.of(protocol).resolve("../../log-events/events.json").normalize();
        try (var resource = java.nio.file.Files.isRegularFile(canonical) ? java.nio.file.Files.newInputStream(canonical)
                : getClass().getResourceAsStream("/studio-protocol/fixtures/log-events.json")) {
            assertNotNull(resource);
            var fixture = mapper.readTree(resource);
            var page = mapper.createObjectNode().put("sessionId", "session").put("logEpoch", 0)
                    .put("oldestSequence", 0).put("newestSequence", fixture.size() - 1)
                    .put("nextAfterSequence", fixture.size() - 1).put("gap", false).put("overflow", false);
            var counters = page.putObject("health");
            for (var counter : java.util.List.of("filtered", "rejectedPayload", "quota", "eviction", "transport"))
                counters.put(counter, 0);
            var events = page.putArray("events");
            for (int i = 0; i < fixture.size(); i++) {
                var exemplar = fixture.get(i);
                var event = ((com.fasterxml.jackson.databind.node.ObjectNode) exemplar.path("packet")).deepCopy();
                event.put("sequence", i).put("timestampMs", 0).put("frame", 0)
                        .put("source", "app").put("appId", "00000000-0000-4000-8000-000000000001").put("level", "info");
                event.set("message", exemplar.path("message"));
                events.add(event);
            }
            var logs = HeadlessWire.logs(page, "session", null, 32);
            assertEquals(fixture.size(), logs.events().size());
            for (var logged : logs.events()) {
                var event = logged.event();
                assertEquals(event.message(), p.studio.api.execution.StructuredLogEvent.render(event.template(), event.properties()));
            }
            var report = logs.events().get(1).event();
            assertEquals("Guest test report", report.message());
            assertEquals(GuestTests.EventKind.assertion,
                    new GuestEventDecoder(mapper).decode((String) report.properties().get("report").value()).kind());
            var exact = logs.events().getLast().event().properties();
            assertEquals(BigInteger.valueOf(Long.MIN_VALUE), exact.get("signed").value());
            assertEquals(new BigInteger("18446744073709551615"), exact.get("unsigned").value());
            assertEquals(0.125d, exact.get("ratio").value());
            assertEquals(Boolean.FALSE, exact.get("ready").value());
            assertNull(exact.get("empty").value());
            assertTrue(exact.get("text").render().endsWith("𐐷"));
            assertThrows(AutomationException.class, () -> {
                ((com.fasterxml.jackson.databind.node.ObjectNode) events.get(0)).put("template", "{missing}");
                HeadlessWire.logs(page, "session", null, 32);
            });
        }
    }
}
