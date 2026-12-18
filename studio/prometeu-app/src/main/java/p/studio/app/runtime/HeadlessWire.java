package p.studio.app.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.identity.TitleIdentity;

/** Validates required v1 fields while permitting compatible minor additions. */
public final class HeadlessWire {
    static final Set<String> CAPABILITIES =
            Set.of(
                    "boot",
                    "reset",
                    "set_input",
                    "clear_input",
                    "advance",
                    "capture",
                    "get_state",
                    "get_fault",
                    "cancel",
                    "shutdown");

    static String text(JsonNode node, String key) {
        var value = node.path(key);
        if (!value.isTextual() || value.textValue().isBlank()) throw invalid("Missing " + key);
        return value.textValue();
    }

    static BigInteger uint(JsonNode value) {
        if (!value.isIntegralNumber()
                || value.bigIntegerValue().signum() < 0
                || value.bigIntegerValue().bitLength() > 64) throw invalid("Invalid uint64");
        return value.bigIntegerValue();
    }

    static long count(JsonNode node, String key) {
        try {
            return uint(node.path(key)).longValueExact();
        } catch (ArithmeticException overflow) {
            throw invalid("Counter exceeds requested operation range");
        }
    }

    static void version(JsonNode value) {
        if (!value.path("major").isIntegralNumber()
                || !value.path("major").bigIntegerValue().equals(BigInteger.TWO))
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                    "Unsupported headless protocol major");
        uint(value.path("minor"));
    }

    static void capabilities(JsonNode value, Set<String> required) {
        if (!value.isArray()) throw invalid("Missing capabilities");
        var actual = new HashSet<String>();
        for (var item : value) {
            if (!item.isTextual()) throw invalid("Invalid capability");
            actual.add(item.textValue());
        }
        if (!actual.containsAll(required))
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                    "Required headless capability unavailable");
    }

    public static GuestTests.LogPage logs(
            JsonNode value, String session, BigInteger after, int limit) {
        return logs(value, session, after, limit, Map.of());
    }

    public static GuestTests.LogPage logs(
            JsonNode value,
            String session,
            BigInteger after,
            int limit,
            Map<String, String> eventContext) {
        try {
            if (!text(value, "sessionId").equals(session)
                    || !value.path("events").isArray()
                    || value.path("events").size() > limit
                    || !value.path("gap").isBoolean()
                    || !value.path("overflow").isBoolean())
                throw invalid("Invalid native log page identity/types");
            var events = new ArrayList<GuestTests.LogEvent>();
            var epoch = uint(value.path("logEpoch"));
            for (var event : value.path("events")) {
                String app = event.path("appId").isNull() ? null : text(event, "appId");
                if (!event.has("appId")
                        || !event.path("message").isTextual()
                        || !event.path("template").isTextual())
                    throw invalid("Invalid native log source/message");
                var sequence = uint(event.path("sequence"));
                var frame = uint(event.path("frame"));
                var time = uint(event.path("timestampMs"));
                var source = text(event, "source");
                var tag = uint(event.path("tag")).intValueExact();
                var message = event.path("message").textValue();
                var context =
                        new NativeLogContext(session, source, epoch, sequence, time, frame, app);
                String name = text(event, "name"), category = event.path("category").textValue();
                if (!name.matches("[A-Za-z0-9._-]{1,96}")
                        || category == null
                        || category.isEmpty()
                        || utf8Size(category) > 64)
                    throw invalid("Invalid native log name/category");
                var template = event.path("template").textValue();
                var properties = properties(event.path("properties"));
                if (utf8Size(template) > 8192
                        || utf8Size(message) > 8192
                        || utf8Size(event.toString()) > 15 * 1024
                        || utf8Size(StructuredLogEvent.render(template, properties)) > 8192)
                    throw invalid("Oversized encoded log event");
                var body = JsonNodeFactory.instance.objectNode();
                for (String key : Set.of("name", "category", "template", "properties", "tag"))
                    body.set(key, event.get(key));
                if (utf8Size(body.toString()) > 8192) throw invalid("Oversized encoded log body");
                var structured =
                        new StructuredLogEvent(
                                name,
                                category,
                                template,
                                message,
                                Integer.toString(tag),
                                properties,
                                context,
                                eventContext);
                events.add(
                        new GuestTests.LogEvent(
                                sequence,
                                frame,
                                time,
                                text(event, "level"),
                                source,
                                app,
                                tag,
                                message,
                                structured));
            }
            var next = nullableUint(value, "nextAfterSequence");
            var oldest = nullableUint(value, "oldestSequence");
            var newest = nullableUint(value, "newestSequence");
            boolean gap = value.path("gap").booleanValue(),
                    overflow = value.path("overflow").booleanValue();
            BigInteger requested = after == null ? BigInteger.ZERO : after.add(BigInteger.ONE);
            BigInteger first = oldest == null ? requested : oldest.max(requested);
            if (!Objects.equals(next, events.isEmpty() ? after : events.getLast().sequence())
                    || !events.isEmpty() && !events.getFirst().sequence().equals(first)
                    || events.isEmpty() && newest != null && first.compareTo(newest) <= 0
                    || gap != (oldest != null && oldest.compareTo(requested) > 0))
                throw invalid("Invalid native log cursor/gap");
            var counters = value.path("health");
            var health =
                    new LogHealth(
                            uint(counters.path("filtered")),
                            uint(counters.path("rejectedPayload")),
                            uint(counters.path("quota")),
                            uint(counters.path("eviction")),
                            uint(counters.path("transport")),
                            0,
                            gap,
                            overflow,
                            LogHealth.Tail.OPEN,
                            null,
                            next);
            return new GuestTests.LogPage(
                    session, epoch, events, oldest, newest, next, gap, overflow, health);
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            throw invalid("Invalid lossless native log values");
        }
    }

    public static Map<String, LogValue> properties(JsonNode object) {
        if (!object.isObject() || object.size() > 16) throw invalid("Invalid log properties");
        var properties = new LinkedHashMap<String, LogValue>();
        object.fields()
                .forEachRemaining(field -> {
                    if (!field.getKey().matches("[A-Za-z0-9._-]{1,48}"))
                        throw invalid("Invalid property key");
                    var tagged = field.getValue();
                    if (!tagged.isObject() || tagged.size() != 2 || !tagged.has("value"))
                        throw invalid("Invalid tagged log value");
                    var value = tagged.path("value");
                    String type = text(tagged, "type");
                    Object scalar =
                            switch (type) {
                                case "string" -> {
                                    String string = value.textValue();
                                    if (string == null || utf8Size(string) > 8192)
                                        throw invalid("Invalid log string");
                                    yield string;
                                }
                                case "int32" ->
                                        value.isIntegralNumber() && value.canConvertToInt()
                                                ? value.intValue()
                                                : null;
                                case "int64", "uint64" -> {
                                    String decimal = value.textValue();
                                    if (decimal == null || !decimal.matches("0|-?[1-9][0-9]{0,19}"))
                                        throw invalid("Noncanonical log integer");
                                    yield new BigInteger(decimal);
                                }
                                case "float64" -> value.isNumber() ? value.doubleValue() : null;
                                case "boolean" -> value.isBoolean() ? value.booleanValue() : null;
                                case "null" -> {
                                    if (!value.isNull()) throw invalid("Invalid log null");
                                    yield null;
                                }
                                default -> throw invalid("Unknown log scalar type");
                            };
                    properties.put(field.getKey(), new LogValue(type, scalar));
                });
        return Map.copyOf(properties);
    }

    private static int utf8Size(String message) {
        var utf8 = StandardCharsets.UTF_8;
        if (!utf8.newEncoder().canEncode(message)) throw invalid("Malformed Unicode log text");
        return message.getBytes(utf8).length;
    }

    private static BigInteger nullableUint(JsonNode value, String key) {
        if (!value.has(key)) throw invalid("Missing " + key);
        return value.path(key).isNull() ? null : uint(value.path(key));
    }

    static void appId(JsonNode value) {
        try {
            TitleIdentity.requireAppId(value.isTextual() ? value.textValue() : null);
        } catch (IllegalArgumentException error) {
            throw invalid("Invalid canonical UUIDv4 appId");
        }
    }

    static void state(JsonNode value) {
        if (!value.has("appId")) throw invalid("Missing appId");
        if (!value.path("appId").isNull()) appId(value.path("appId"));
        for (var key : List.of("pc", "logicalFrameIndex", "tickIndex")) uint(value.path(key));
        if (!Set.of("running", "paused", "terminated", "faulted").contains(text(value, "status"))
                || !value.path("stackTop").isArray()) throw invalid("Invalid state");
        for (var item : value.path("stackTop")) {
            var data = item.path("value");
            boolean valid =
                    switch (text(item, "kind")) {
                        case "int32" -> data.isIntegralNumber() && data.canConvertToInt();
                        case "int64" -> data.isTextual() && signed64(data.textValue());
                        case "float64", "string" -> data.isTextual();
                        case "boolean" -> data.isBoolean();
                        case "null" -> data.isNull();
                        case "rom_ref" -> item.size() == 1;
                        case "heap_ref" -> {
                            if (data.isObject()) {
                                yield uint(data.path("index")).bitLength() <= 32
                                        && uint(data.path("generation")).bitLength() <= 32;
                            }
                            uint(data);
                            yield true;
                        }
                        default -> false;
                    };
            if (!valid) throw invalid("Invalid typed stack value");
        }
    }

    private static boolean signed64(String text) {
        try {
            Long.parseLong(text);
            return true;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    static void error(JsonNode value) {
        text(value, "code");
        if (!value.path("message").isTextual() || !value.path("details").isObject())
            throw invalid("Invalid structured error");
    }

    static void fault(JsonNode value) {
        if (value.isNull()) return;
        if (!value.path("pc").isNull()) uint(value.path("pc"));
        if (!value.path("summary").isTextual()) throw invalid("Invalid fault summary");
        switch (text(value, "kind")) {
            case "vm_trap" -> {
                var trap = value.path("trap");
                for (var key : List.of("pc", "code", "opcode")) uint(trap.path(key));
                if (!trap.path("message").isTextual()
                        || !(trap.path("span").isObject() || trap.path("span").isNull()))
                    throw invalid("Invalid trap");
            }
            case "vm_panic" -> {
                if (!value.path("message").isTextual()) throw invalid("Invalid panic");
            }
            case "vm_init" -> {
                text(value.path("initError"), "code");
                text(value.path("initError"), "message");
            }
            default -> throw invalid("Invalid fault kind");
        }
    }

    static CanonicalCapture capture(JsonNode value, String session, String build) {
        if (!text(value, "mimeType").equals("image/png")
                || !text(value, "encoding").equals("base64")
                || !text(value, "pixelFormat").equals("RGBA8888"))
            throw invalid("Invalid capture encoding");
        int width = dimension(value, "width"),
                height = dimension(value, "height"),
                stride = dimension(value, "stridePixels");
        if (stride < width || (long) width * height > 16_777_216)
            throw invalid("Invalid or oversized framebuffer layout");
        final byte[] png;
        try {
            png = Base64.getDecoder().decode(text(value, "data"));
        } catch (IllegalArgumentException malformed) {
            throw invalid("Invalid capture base64");
        }
        byte[] signature = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        if (png.length < 33 || !Arrays.equals(signature, Arrays.copyOf(png, 8)))
            throw invalid("Invalid PNG");
        var header = ByteBuffer.wrap(png);
        if (header.getInt(8) != 13
                || header.getInt(12) != 0x49484452
                || header.getInt(16) != width
                || header.getInt(20) != height
                || png[24] != 8
                || png[25] != 6) throw invalid("PNG does not match RGBA8888 metadata");
        try (var encoded = new MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
            var readers = ImageIO.getImageReaders(encoded);
            if (!readers.hasNext()) throw invalid("Undecodable PNG");
            var reader = readers.next();
            try {
                reader.setInput(encoded);
                var decoded = reader.read(0);
                if (decoded == null || decoded.getWidth() != width || decoded.getHeight() != height)
                    throw invalid("Undecodable PNG");
            } finally {
                reader.dispose();
            }
        } catch (IOException malformed) {
            throw invalid("Undecodable PNG");
        }
        return new CanonicalCapture(
                session,
                build,
                uint(value.path("logicalFrameIndex")),
                uint(value.path("frameId")),
                width,
                height,
                stride,
                png);
    }

    private static int dimension(JsonNode value, String key) {
        long number = count(value, key);
        if (number < 1 || number > Integer.MAX_VALUE) throw invalid("Invalid dimension");
        return (int) number;
    }

    static AutomationException invalid(String message) {
        return new AutomationException(
                new AutomationFailure(
                        AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                        "Invalid headless response: " + message,
                        Map.of(),
                        Map.of("failureKind", "protocol")));
    }
}
