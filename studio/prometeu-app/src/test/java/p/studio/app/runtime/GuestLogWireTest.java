package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;
import java.math.BigInteger;
import static org.junit.jupiter.api.Assertions.*;

class GuestLogWireTest {
    final ObjectMapper mapper=new ObjectMapper();
    @Test void nativeUint64ValuesAndHistoricalOverflowRemainLossless()throws Exception {
        var json=mapper.readTree("""
            {"sessionId":"session","logEpoch":0,"events":[{"sequence":0,"frame":18446744073709551615,
            "timestampMs":18446744073709551615,"level":"info","source":"app","appId":"00000000-0000-4000-8000-0000ffffffff","tag":65535,"message":"é","name":"wire.test","category":"test","template":"{text}","properties":{"text":{"type":"string","value":"é"},"exact":{"type":"uint64","value":"18446744073709551615"}}}],
            "oldestSequence":0,"newestSequence":0,"nextAfterSequence":0,"gap":false,"overflow":true,"health":{"filtered":0,"rejectedPayload":0,"quota":0,"eviction":1,"transport":0}}
            """);
        var page=HeadlessWire.logs(json,"session",null,1);
        assertEquals(new BigInteger("18446744073709551615"),page.events().getFirst().frame());assertTrue(page.overflow());assertFalse(page.gap());
        assertEquals("00000000-0000-4000-8000-0000ffffffff",page.events().getFirst().appId());
        assertEquals(new BigInteger("18446744073709551615"),page.events().getFirst().event().properties().get("exact").value());
        assertThrows(AutomationException.class,()->HeadlessWire.logs(json,"other",null,1));
        ((com.fasterxml.jackson.databind.node.ObjectNode)json).put("nextAfterSequence",1);
        assertThrows(AutomationException.class,()->HeadlessWire.logs(json,"session",null,1));
    }

    @Test void cursorAboveSignedLongRoundTripsWithoutSkippingFinalSequence() throws Exception {
        var max = new BigInteger("18446744073709551615");
        var json = mapper.readTree("""
            {"sessionId":"session","logEpoch":0,"events":[{"sequence":18446744073709551615,"frame":18446744073709551615,
             "timestampMs":0,"level":"warn","source":"vm","appId":null,"tag":0,"message":"last",
             "name":"wire.last","category":"test","template":"last","properties":{}}],
             "oldestSequence":18446744073709551615,"newestSequence":18446744073709551615,
             "nextAfterSequence":18446744073709551615,"gap":false,"overflow":true,
             "health":{"filtered":0,"rejectedPayload":0,"quota":0,"eviction":18446744073709551615,"transport":0}}
            """);
        var page = HeadlessWire.logs(json, "session", max.subtract(BigInteger.ONE), 1);
        assertEquals(max, page.events().getFirst().event().nativeContext().sequence());
        assertEquals(max, page.nextAfterSequence());
        assertEquals(max, page.health().eviction());
        assertFalse(page.gap());
        assertTrue(page.overflow());
    }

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
