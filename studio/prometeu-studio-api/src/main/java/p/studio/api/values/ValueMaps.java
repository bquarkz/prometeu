package p.studio.api.values;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/** Plain Java immutable value trees; no codec, filesystem or framework dependency. */
public final class ValueMaps {
    private ValueMaps() {}

    public static Map<String, Object> object(Map<String, ?> source) {
        var result = new LinkedHashMap<String, Object>();
        if (source != null)
            source.forEach((key, value) -> result.put(Objects.requireNonNull(key), value(value)));
        return Collections.unmodifiableMap(result);
    }

    private static Object value(Object source) {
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
        if (source instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>();
            map.forEach((key, value) -> result.put((String) key, value(value)));
            return Collections.unmodifiableMap(result);
        }
        if (source instanceof Collection<?> values)
            return values.stream().map(ValueMaps::value).toList();
        throw new IllegalArgumentException("Expected scalar, map or collection");
    }

    public static Map<String, Object> fields(Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("Expected key/value pairs");
        var result = new LinkedHashMap<String, Object>();
        for (int at = 0; at < pairs.length; at += 2) result.put((String) pairs[at], pairs[at + 1]);
        return object(result);
    }
}
