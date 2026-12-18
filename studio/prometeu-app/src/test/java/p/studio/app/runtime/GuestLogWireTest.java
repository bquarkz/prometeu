package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;

class GuestLogWireTest {
    final ObjectMapper mapper = new ObjectMapper();

    @Test
    void nativeUint64ValuesAndHistoricalOverflowRemainLossless() throws Exception {
        var json =
                mapper.readTree(
                        """
                        {"sessionId":"session","logEpoch":0,"events":[{"sequence":0,"frame":18446744073709551615,
                        "timestampMs":18446744073709551615,"level":"info","source":"app","appId":"00000000-0000-4000-8000-0000ffffffff","tag":65535,"message":"é","name":"wire.test","category":"test","template":"{text}","properties":{"text":{"type":"string","value":"é"},"exact":{"type":"uint64","value":"18446744073709551615"}}}],
                        "oldestSequence":0,"newestSequence":0,"nextAfterSequence":0,"gap":false,"overflow":true,"health":{"filtered":0,"rejectedPayload":0,"quota":0,"eviction":1,"transport":0}}
                        """);
        var page = HeadlessWire.logs(json, "session", null, 1);
        assertEquals(new BigInteger("18446744073709551615"), page.events().getFirst().frame());
        assertTrue(page.overflow());
        assertFalse(page.gap());
        assertEquals("00000000-0000-4000-8000-0000ffffffff", page.events().getFirst().appId());
        assertEquals(
                new BigInteger("18446744073709551615"),
                page.events().getFirst().event().properties().get("exact").value());
        assertThrows(AutomationException.class, () -> HeadlessWire.logs(json, "other", null, 1));
        ((ObjectNode) json).put("nextAfterSequence", 1);
        assertThrows(AutomationException.class, () -> HeadlessWire.logs(json, "session", null, 1));
    }

    @Test
    void cursorAboveSignedLongRoundTripsWithoutSkippingFinalSequence() throws Exception {
        var max = new BigInteger("18446744073709551615");
        var json =
                mapper.readTree(
                        """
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
}
