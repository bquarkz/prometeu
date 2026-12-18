package p.studio.compiler.irbackend.protobuf;

import static org.junit.jupiter.api.Assertions.*;

import com.google.protobuf.ByteString;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;

class FactsCodecTest {
    @Test
    void preservesNestedNullNumericKindsAndRawFloatingBits() {
        var values = new ArrayList<>();
        values.add(null);
        values.add((byte) -1);
        values.add((short) 2);
        values.add(3);
        values.add(4L);
        values.add(Float.intBitsToFloat(0x7fc01234));
        values.add(Double.longBitsToDouble(0x7ff8000012345678L));
        values.add(new BigInteger("123456789012345678901234567890"));
        values.add(new BigDecimal("12.3400"));
        var original = new LinkedHashMap<String, Object>();
        original.put("nested", Map.of("values", values));
        original.put("null", null);
        var wire = FactsCodec.encode(original);
        var decoded = FactsCodec.decode(wire);
        assertTrue(decoded.containsKey("null"));
        assertNull(decoded.get("null"));
        var actual = (List<?>) ((Map<?, ?>) decoded.get("nested")).get("values");
        assertNull(actual.get(0));
        assertEquals(Byte.class, actual.get(1).getClass());
        assertEquals(Short.class, actual.get(2).getClass());
        assertEquals(Integer.class, actual.get(3).getClass());
        assertEquals(Long.class, actual.get(4).getClass());
        assertEquals(0x7fc01234, Float.floatToRawIntBits((Float) actual.get(5)));
        assertEquals(0x7ff8000012345678L, Double.doubleToRawLongBits((Double) actual.get(6)));
        assertEquals(values.get(7), actual.get(7));
        assertEquals(values.get(8), actual.get(8));
        assertEquals(4, ((BigDecimal) actual.get(8)).scale());
        assertEquals(wire, FactsCodec.encode(decoded));
    }

    @Test
    void rejectsDuplicateMissingAndInvalidValues() {
        var entry =
                IRBackendWire.ObjectEntry.newBuilder()
                        .setKey("k")
                        .setValue(IRBackendWire.Value.newBuilder().setIntValue(1))
                        .build();
        var duplicate =
                IRBackendWire.ValueObject.newBuilder().addEntries(entry).addEntries(entry).build();
        assertThrows(IllegalArgumentException.class, () -> FactsCodec.decode(duplicate));
        var missing =
                IRBackendWire.ValueObject.newBuilder()
                        .addEntries(IRBackendWire.ObjectEntry.newBuilder().setKey("x"))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> FactsCodec.decode(missing));
        var missingScale =
                IRBackendWire.ValueObject.newBuilder()
                        .addEntries(
                                IRBackendWire.ObjectEntry.newBuilder()
                                        .setKey("decimal")
                                        .setValue(
                                                IRBackendWire.Value.newBuilder()
                                                        .setBigDecimal(
                                                                IRBackendWire.BigDecimal
                                                                        .newBuilder()
                                                                        .setUnscaled(
                                                                                ByteString.copyFrom(
                                                                                        new byte[] {
                                                                                            1
                                                                                        })))))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> FactsCodec.decode(missingScale));
        var noKey =
                IRBackendWire.ValueObject.newBuilder()
                        .addEntries(
                                IRBackendWire.ObjectEntry.newBuilder()
                                        .setValue(
                                                IRBackendWire.Value.newBuilder().setBoolean(true)))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> FactsCodec.decode(noKey));
        var emptyKey =
                IRBackendWire.ValueObject.newBuilder()
                        .addEntries(
                                IRBackendWire.ObjectEntry.newBuilder()
                                        .setKey("")
                                        .setValue(
                                                IRBackendWire.Value.newBuilder().setBoolean(true)))
                        .build();
        assertEquals(Boolean.TRUE, FactsCodec.decode(emptyKey).get(""));
        var invalid =
                IRBackendWire.ValueObject.newBuilder()
                        .addEntries(
                                IRBackendWire.ObjectEntry.newBuilder()
                                        .setKey("x")
                                        .setValue(
                                                IRBackendWire.Value.newBuilder().setByteValue(128)))
                        .build();
        assertThrows(IllegalArgumentException.class, () -> FactsCodec.decode(invalid));
    }
}
