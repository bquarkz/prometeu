package p.studio.compiler.irbackend.protobuf;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.protobuf.ByteString;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;

/** Lossless representation of diagnostic facts, including explicit null and numeric kinds. */
final class FactsCodec {
    private FactsCodec() {}

    static IRBackendWire.ValueObject encode(Map<String, Object> input) {
        var out = IRBackendWire.ValueObject.newBuilder();
        new TreeMap<>(input)
                .forEach((key, value) ->
                        out.addEntries(
                                IRBackendWire.ObjectEntry.newBuilder()
                                        .setKey(key)
                                        .setValue(encodeValue(value))));
        return out.build();
    }

    private static IRBackendWire.Value encodeValue(Object value) {
        var b = IRBackendWire.Value.newBuilder();
        if (value == null) b.setNullValue(true);
        else if (value instanceof Boolean x) b.setBoolean(x);
        else if (value instanceof String x) b.setStringValue(x);
        else if (value instanceof Byte x) b.setByteValue(x);
        else if (value instanceof Short x) b.setShortValue(x);
        else if (value instanceof Integer x) b.setIntValue(x);
        else if (value instanceof Long x) b.setLongValue(x);
        else if (value instanceof Float x) b.setFloatBits(Float.floatToRawIntBits(x));
        else if (value instanceof Double x) b.setDoubleBits(Double.doubleToRawLongBits(x));
        else if (value instanceof BigInteger x)
            b.setBigInteger(ByteString.copyFrom(x.toByteArray()));
        else if (value instanceof BigDecimal x)
            b.setBigDecimal(
                    IRBackendWire.BigDecimal.newBuilder()
                            .setUnscaled(ByteString.copyFrom(x.unscaledValue().toByteArray()))
                            .setScale(x.scale()));
        else if (value instanceof List<?> x) {
            var list = IRBackendWire.ValueList.newBuilder();
            x.forEach(item -> list.addValues(encodeValue(item)));
            b.setList(list);
        } else if (value instanceof Map<?, ?> x) {
            var map = new LinkedHashMap<String, Object>();
            x.forEach((key, item) -> {
                if (!(key instanceof String s))
                    throw new IllegalArgumentException("non-string fact key");
                map.put(s, item);
            });
            b.setObject(encode(map));
        } else
            throw new IllegalArgumentException(
                    "unsupported fact value: " + value.getClass().getName());
        return b.build();
    }

    static Map<String, Object> decode(IRBackendWire.ValueObject input) {
        var result = new LinkedHashMap<String, Object>();
        for (var entry : input.getEntriesList()) {
            if (!entry.hasKey() || !entry.hasValue() || result.containsKey(entry.getKey()))
                throw new IllegalArgumentException("missing or duplicate fact value");
            result.put(entry.getKey(), decodeValue(entry.getValue()));
        }
        return result;
    }

    /** Decode the compiler CLI's typed diagnostic facts without dropping explicit nulls. */
    static Map<String, Object> decodeDiagnostic(JsonNode entries) {
        if (!entries.isArray()) throw new IllegalArgumentException("invalid diagnostic facts");
        var result = new LinkedHashMap<String, Object>();
        for (var entry : entries) {
            if (!entry.path("key").isTextual()
                    || !entry.has("value")
                    || result.containsKey(entry.path("key").asText()))
                throw new IllegalArgumentException("invalid diagnostic fact entry");
            result.put(entry.path("key").asText(), decodeDiagnosticValue(entry.path("value")));
        }
        return result;
    }

    private static byte[] diagnosticBytes(JsonNode value) {
        if (!value.isArray()) throw new IllegalArgumentException("invalid fact bytes");
        var bytes = new byte[value.size()];
        for (int i = 0; i < bytes.length; i++) {
            var item = value.get(i);
            if (!item.isInt() || item.intValue() < 0 || item.intValue() > 255)
                throw new IllegalArgumentException("invalid fact byte");
            bytes[i] = (byte) item.intValue();
        }
        return bytes;
    }

    private static Object decodeDiagnosticValue(JsonNode node) {
        var value = node.path("value");
        return switch (node.path("kind").asText()) {
            case "null" -> null;
            case "boolean" -> value.booleanValue();
            case "string" -> value.textValue();
            case "byte" -> (byte) value.intValue();
            case "short" -> (short) value.intValue();
            case "int" -> value.intValue();
            case "long" -> Long.parseLong(value.asText());
            case "float_bits" -> Float.intBitsToFloat((int) value.longValue());
            case "double_bits" -> Double.longBitsToDouble(Long.parseUnsignedLong(value.asText()));
            case "big_integer" -> new BigInteger(diagnosticBytes(value));
            case "big_decimal" ->
                    new BigDecimal(
                            new BigInteger(diagnosticBytes(value.path("unscaled"))),
                            value.path("scale").intValue());
            case "list" -> {
                var list = new ArrayList<>();
                for (var item : value) list.add(decodeDiagnosticValue(item));
                yield list;
            }
            case "object" -> decodeDiagnostic(value);
            default -> throw new IllegalArgumentException("unknown diagnostic fact kind");
        };
    }

    private static Object decodeValue(IRBackendWire.Value x) {
        return switch (x.getKindCase()) {
            case NULL_VALUE -> {
                if (!x.getNullValue()) throw new IllegalArgumentException("invalid null fact");
                yield null;
            }
            case BOOLEAN -> x.getBoolean();
            case STRING_VALUE -> x.getStringValue();
            case BYTE_VALUE -> {
                int n = x.getByteValue();
                if (n < Byte.MIN_VALUE || n > Byte.MAX_VALUE)
                    throw new IllegalArgumentException("byte fact range");
                yield (byte) n;
            }
            case SHORT_VALUE -> {
                int n = x.getShortValue();
                if (n < Short.MIN_VALUE || n > Short.MAX_VALUE)
                    throw new IllegalArgumentException("short fact range");
                yield (short) n;
            }
            case INT_VALUE -> x.getIntValue();
            case LONG_VALUE -> x.getLongValue();
            case FLOAT_BITS -> Float.intBitsToFloat(x.getFloatBits());
            case DOUBLE_BITS -> Double.longBitsToDouble(x.getDoubleBits());
            case BIG_INTEGER -> new BigInteger(x.getBigInteger().toByteArray());
            case BIG_DECIMAL -> {
                if (!x.getBigDecimal().hasScale())
                    throw new IllegalArgumentException("missing decimal scale");
                yield new BigDecimal(
                        new BigInteger(x.getBigDecimal().getUnscaled().toByteArray()),
                        x.getBigDecimal().getScale());
            }
            case LIST -> {
                var list = new ArrayList<>();
                for (var item : x.getList().getValuesList()) list.add(decodeValue(item));
                yield list;
            }
            case OBJECT -> decode(x.getObject());
            case KIND_NOT_SET -> throw new IllegalArgumentException("missing fact kind");
        };
    }
}
