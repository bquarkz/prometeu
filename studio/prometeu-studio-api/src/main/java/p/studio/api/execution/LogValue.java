package p.studio.api.execution;

import java.math.BigInteger;
import java.util.Objects;

/** An immutable scalar with the exact native value domain. */
public record LogValue(String type, Object value) {
    public LogValue {
        boolean valid =
                switch (Objects.requireNonNull(type)) {
                    case "string" -> value instanceof String;
                    case "int32" -> value instanceof Integer;
                    case "int64" -> value instanceof BigInteger n && n.bitLength() <= 63;
                    case "uint64" ->
                            value instanceof BigInteger n && n.signum() >= 0 && n.bitLength() <= 64;
                    case "float64" -> value instanceof Double n && Double.isFinite(n);
                    case "boolean" -> value instanceof Boolean;
                    case "null" -> value == null;
                    default -> false;
                };
        if (!valid) throw new IllegalArgumentException("Invalid scalar value for " + type);
    }

    public static LogValue text(String value) {
        Objects.requireNonNull(value);
        if (value.length() <= 1024) return new LogValue("string", value);
        int end = Character.isHighSurrogate(value.charAt(1023)) ? 1023 : 1024;
        return new LogValue("string", value.substring(0, end) + "…");
    }

    public String render() {
        return String.valueOf(value);
    }

    public Object wireValue() {
        return value instanceof BigInteger ? render() : value;
    }
}
