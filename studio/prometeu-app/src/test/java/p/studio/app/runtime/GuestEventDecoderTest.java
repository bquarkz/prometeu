package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.GuestTests;

class GuestEventDecoderTest {
    final GuestEventDecoder decoder = new GuestEventDecoder(new ObjectMapper());
    final String valid =
            """
            {"schemaVersion":1,"suiteId":"life","eventId":"assert-1","kind":"assertion","caseId":"health","payload":{"name":"damage","message":"public health","expected":10,"actual":9,"passed":false}}
            """;

    @Test
    void versionedEventsRetainTypedAssertionPayloadAndRejectAmbiguousEnvelopes() {
        var event = decoder.decode(valid);
        assertEquals(GuestTests.EventKind.assertion, event.kind());
        assertEquals(false, event.payload().get("passed"));
        assertEquals(9, event.payload().get("actual"));
        for (var invalid :
                List.of(
                        "plain game text",
                        valid + " {}",
                        valid.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
                        valid.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                        valid.replace("\"passed\":false", "\"passed\":true,\"passed\":false"),
                        valid.replace("\"suiteId\":\"life\"", "\"suiteId\":3"),
                        valid.replace("\"kind\":\"assertion\"", "\"kind\":\"unknown\"")))
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(invalid), invalid);
    }
}
