package p.studio.api.automation;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.util.*;
import org.junit.jupiter.api.Test;

class EvidenceTest {
    @Test
    void imageAndReadValuesNeverExposeMutableBackingArrays() {
        byte[] bytes = {1, 2, 3, 4};
        var image = new Evidence.Pixels(1, 1, bytes);
        var read = new Evidence.Read("id", 0, 4, bytes);
        bytes[0] = 99;
        image.rgba()[0] = 98;
        read.bytes()[0] = 97;
        assertEquals(1, image.channel(0, 0, 0));
        assertEquals(1, read.bytes()[0]);
        assertThrows(IllegalArgumentException.class, () -> new Evidence.Pixels(2, 1, bytes));
        assertThrows(IllegalArgumentException.class, () -> image.channel(1, 0, 0));
    }

    @Test
    void historicalCountersRemainLosslessAndProvenanceIsDeeplyImmutable() {
        var max = new BigInteger("18446744073709551615");
        var mutable = new LinkedHashMap<String, Object>();
        mutable.put("frameId", max.toString());
        mutable.put("logicalFrameIndex", 0);
        mutable.put("source", new ArrayList<>(List.of("original")));
        var artifact =
                new Evidence.Artifact(
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        "a".repeat(64),
                        32,
                        "image/png",
                        1,
                        1,
                        mutable);
        mutable.put("frameId", 0);
        assertEquals(max, artifact.provenance().get("frameId"));
        assertEquals(BigInteger.ZERO, artifact.provenance().get("logicalFrameIndex"));
        assertThrows(
                UnsupportedOperationException.class, () -> artifact.provenance().put("frameId", 1));
        assertThrows(
                UnsupportedOperationException.class,
                () -> ((List<Object>) artifact.provenance().get("source")).add("changed"));
    }

    @Test
    void alphaBoundsAndZeroSizedOrOutOfBoundsRegionsCannotInventAValidComparison() {
        assertThrows(NullPointerException.class, () -> Evidence.Parameters.exact(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Evidence.Parameters(null, List.of(), Evidence.Alpha.compare, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Evidence.Rect(0, 0, 0, 1));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Evidence.Rect(Integer.MAX_VALUE, 0, Integer.MAX_VALUE, 1)
                                .requireInside(100, 100));
        assertEquals(512L * 1024 * 1024, Evidence.DEFAULT_QUOTA);
    }
}
