package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import p.studio.api.automation.GuestTests;

/** Versioned tagged-event codec; ordinary native game records never reach this decoder. */
public final class GuestEventDecoder implements GuestTests.Decoder {
    private final ObjectMapper mapper;

    public GuestEventDecoder(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper);
    }

    public GuestTests.Event decode(String report) {
        try {
            com.fasterxml.jackson.databind.JsonNode value =
                    mapper.reader()
                            .with(
                                    com.fasterxml.jackson.core.JsonParser.Feature
                                            .STRICT_DUPLICATE_DETECTION)
                            .with(
                                    com.fasterxml.jackson.databind.DeserializationFeature
                                            .FAIL_ON_TRAILING_TOKENS)
                            .readTree(report);
            if (value == null || !value.isObject())
                throw new IllegalArgumentException("Expected event object");
            value.fieldNames()
                    .forEachRemaining(name -> {
                        if (!Set.of(
                                        "schemaVersion",
                                        "suiteId",
                                        "caseId",
                                        "eventId",
                                        "kind",
                                        "payload")
                                .contains(name))
                            throw new IllegalArgumentException("Unknown event field");
                    });
            if (!value.path("schemaVersion").isIntegralNumber()
                    || !value.path("schemaVersion").canConvertToInt()
                    || !value.path("suiteId").isTextual()
                    || !value.path("eventId").isTextual()
                    || !value.path("kind").isTextual()
                    || !value.path("payload").isObject()
                    || value.has("caseId")
                            && !value.path("caseId").isNull()
                            && !value.path("caseId").isTextual())
                throw new IllegalArgumentException("Invalid typed event envelope");
            return mapper.treeToValue(value, GuestTests.Event.class);
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("Invalid JSON in the report property", invalid);
        }
    }
}
