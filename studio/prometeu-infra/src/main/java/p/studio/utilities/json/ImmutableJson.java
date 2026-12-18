package p.studio.utilities.json;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/** Immutable JSON-shaped values, including explicit null observations. */
public final class ImmutableJson {
    private ImmutableJson() {}

    public static Map<String, Object> object(Map<String, ?> source) {
        var result = new LinkedHashMap<String, Object>();
        if (source != null)
            source.forEach((key, value) -> result.put(Objects.requireNonNull(key), value(value)));
        return Collections.unmodifiableMap(result);
    }

    /** Copies JSON data with sorted object keys at every depth and ordered arrays only. */
    public static Map<String, Object> canonicalObject(Map<String, ?> source) {
        return canonicalMap(source == null ? Map.of() : source);
    }

    private static Map<String, Object> canonicalMap(Map<?, ?> source) {
        var result = new TreeMap<String, Object>();
        source.forEach((key, value) -> {
            if (!(key instanceof String name)) {
                throw new IllegalArgumentException("Expected JSON object key to be a string");
            }
            result.put(name, canonicalValue(value));
        });
        return Collections.unmodifiableMap(result);
    }

    private static Object canonicalValue(Object source) {
        if (source instanceof Map<?, ?> values) return canonicalMap(values);
        if (source instanceof List<?> values)
            return values.stream().map(ImmutableJson::canonicalValue).toList();
        if (source instanceof Collection<?>) {
            throw new IllegalArgumentException("Expected ordered JSON array as a list");
        }
        return value(source);
    }

    public static Object value(Object source) {
        if (source == null
                || source instanceof String
                || source instanceof Boolean
                || source instanceof Byte
                || source instanceof Short
                || source instanceof Integer
                || source instanceof Long
                || source instanceof Float
                || source instanceof Double
                || source instanceof BigInteger
                || source instanceof BigDecimal) return source;
        if (source instanceof Map<?, ?> values) {
            var result = new LinkedHashMap<String, Object>();
            values.forEach((key, value) -> result.put((String) key, value(value)));
            return Collections.unmodifiableMap(result);
        }
        if (source instanceof Collection<?> values)
            return values.stream().map(ImmutableJson::value).toList();
        throw new IllegalArgumentException(
                "Expected JSON scalar, map or collection, got " + source.getClass().getName());
    }

    public static Map<String, Object> fields(Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("Expected key/value pairs");
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return object(result);
    }
}
