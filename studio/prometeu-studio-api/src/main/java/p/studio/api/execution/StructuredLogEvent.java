package p.studio.api.execution;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record StructuredLogEvent(
        String name,
        String category,
        String template,
        String message,
        String tag,
        Map<String, LogValue> properties,
        NativeLogContext nativeContext,
        Map<String, String> context) {
    private static final int MAX_BODY_BYTES = 8192;

    public StructuredLogEvent {
        if (!Objects.requireNonNull(name).matches("[A-Za-z0-9._-]{1,96}")
                || category.isEmpty()
                || utf8Size(category) > 64)
            throw new IllegalArgumentException("Invalid log name or category");
        if (properties.size() > 16
                || context.size() > 16
                || utf8Size(template) > MAX_BODY_BYTES
                || utf8Size(message) > MAX_BODY_BYTES)
            throw new IllegalArgumentException("Log fields exceed their limits");
        if (tag != null && (!tag.matches("0|[1-9][0-9]{0,4}") || Integer.parseInt(tag) > 65535))
            throw new IllegalArgumentException("Invalid log tag");
        int bytes =
                62
                        + escapedBytes(name)
                        + escapedBytes(category)
                        + escapedBytes(template)
                        + (tag == null ? 1 : tag.length())
                        + Math.max(0, properties.size() - 1);
        for (var field : properties.entrySet()) {
            if (!field.getKey().matches("[A-Za-z0-9._-]{1,48}"))
                throw new IllegalArgumentException("Invalid log property name");
            var scalar = field.getValue();
            String wire = String.valueOf(scalar.wireValue());
            bytes +=
                    23
                            + field.getKey().length()
                            + scalar.type().length()
                            + (scalar.wireValue() instanceof String
                                    ? 2 + escapedBytes(wire)
                                    : wire.length());
            if (bytes > MAX_BODY_BYTES)
                throw new IllegalArgumentException("Encoded log body exceeds its limit");
        }
        if (bytes > MAX_BODY_BYTES)
            throw new IllegalArgumentException("Encoded log body exceeds its limit");
        context.forEach((key, value) -> {
            if (utf8Size(key) > 48 || utf8Size(value) > 256)
                throw new IllegalArgumentException("Oversized log context");
        });
        String projection = render(template, properties);
        if (nativeContext == null && !message.equals(projection))
            throw new IllegalArgumentException("Log message differs from its template projection");
        properties = Map.copyOf(properties);
        context = Map.copyOf(context);
    }

    private static int utf8Size(String value) {
        var utf8 = StandardCharsets.UTF_8;
        if (value.length() > MAX_BODY_BYTES || !utf8.newEncoder().canEncode(value))
            throw new IllegalArgumentException("Invalid or oversized log text");
        return value.getBytes(utf8).length;
    }

    private static int escapedBytes(String value) {
        int bytes = utf8Size(value);
        for (int i = 0; i < value.length(); i++) {
            bytes +=
                    switch (value.charAt(i)) {
                        case '"', '\\', '\b', '\f', '\n', '\r', '\t' -> 1;
                        default -> value.charAt(i) < ' ' ? 5 : 0;
                    };
        }
        return bytes;
    }

    public StructuredLogEvent(
            String name,
            String category,
            String template,
            String message,
            String tag,
            Map<String, LogValue> properties,
            NativeLogContext nativeContext) {
        this(name, category, template, message, tag, properties, nativeContext, Map.of());
    }

    public StructuredLogEvent withContext(Map<String, String> additions) {
        var merged = new LinkedHashMap<>(context);
        merged.putAll(additions);
        return new StructuredLogEvent(
                name, category, template, message, tag, properties, nativeContext, merged);
    }

    public static StructuredLogEvent local(
            String name, String category, String template, Map<String, LogValue> properties) {
        return new StructuredLogEvent(
                name, category, template, render(template, properties), null, properties, null);
    }

    public static String render(String template, Map<String, LogValue> properties) {
        var result = new StringBuilder();
        for (int i = 0; i < template.length(); i++) {
            char ch = template.charAt(i);
            if (ch != '{' && ch != '}') {
                result.append(ch);
                continue;
            }
            if (i + 1 < template.length() && template.charAt(i + 1) == ch) {
                i++;
                result.append(ch);
                continue;
            }
            if (ch != '{') throw new IllegalArgumentException("Unpaired log template brace");
            int end = template.indexOf('}', i + 1);
            if (end < 0) throw new IllegalArgumentException("Unpaired log template brace");
            var value = properties.get(template.substring(i + 1, end));
            if (value == null) throw new IllegalArgumentException("Missing log template property");
            String rendered = value.render();
            if (result.length() + rendered.length() > MAX_BODY_BYTES)
                throw new IllegalArgumentException("Rendered log message exceeds its limit");
            result.append(rendered);
            i = end;
        }
        String rendered = result.toString();
        if (utf8Size(rendered) > MAX_BODY_BYTES)
            throw new IllegalArgumentException("Rendered log message exceeds its limit");
        return rendered;
    }

    public static StructuredLogEvent text(String name, String category, String message) {
        return new StructuredLogEvent(
                name,
                category,
                "{text}",
                message,
                null,
                Map.of("text", new LogValue("string", message)),
                null);
    }
}
