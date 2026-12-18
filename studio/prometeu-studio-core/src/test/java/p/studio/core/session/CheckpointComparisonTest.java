package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.Evidence;

class CheckpointComparisonTest {
    final CheckpointComparison service = new CheckpointComparison();

    Evidence.Pixels image(byte... rgba) {
        return new Evidence.Pixels(rgba.length / 4, 1, rgba);
    }

    Evidence.Pixels a() {
        return image(
                (byte) 10,
                (byte) 20,
                (byte) 30,
                (byte) 0,
                (byte) 40,
                (byte) 50,
                (byte) 60,
                (byte) 255);
    }

    @Test
    void exactIndependentPixelsAndDeliberateDeltaRetainOriginalCoordinates() {
        var pass = service.compare(a(), a(), Evidence.Parameters.exact(Evidence.Alpha.compare));
        assertEquals(Evidence.Verdict.passed, pass.verdict());
        assertEquals(2, pass.comparedPixels());
        assertNull(pass.boundingBox());
        var fail =
                service.compare(
                        a(),
                        image(
                                (byte) 10,
                                (byte) 20,
                                (byte) 31,
                                (byte) 0,
                                (byte) 44,
                                (byte) 50,
                                (byte) 60,
                                (byte) 255),
                        Evidence.Parameters.exact(Evidence.Alpha.compare));
        assertEquals(Evidence.Verdict.rejected, fail.verdict());
        assertEquals(2, fail.differentPixels());
        assertEquals(4, fail.maximumChannelError());
        assertEquals(new Evidence.Rect(0, 0, 2, 1), fail.boundingBox());
        assertEquals(255, Byte.toUnsignedInt(fail.diff().rgba()[3]));
    }

    @Test
    void alphaPolicyIsExplicitAndTransparentRgbStillCounts() {
        assertThrows(NullPointerException.class, () -> Evidence.Parameters.exact(null));
        var alpha =
                image(
                        (byte) 10,
                        (byte) 20,
                        (byte) 30,
                        (byte) 1,
                        (byte) 40,
                        (byte) 50,
                        (byte) 60,
                        (byte) 255);
        assertEquals(
                1,
                service.compare(a(), alpha, Evidence.Parameters.exact(Evidence.Alpha.compare))
                        .differentPixels());
        assertEquals(
                0,
                service.compare(a(), alpha, Evidence.Parameters.exact(Evidence.Alpha.ignore))
                        .differentPixels());
        var rgb =
                image(
                        (byte) 11,
                        (byte) 20,
                        (byte) 30,
                        (byte) 0,
                        (byte) 40,
                        (byte) 50,
                        (byte) 60,
                        (byte) 255);
        assertEquals(
                1,
                service.compare(a(), rgb, Evidence.Parameters.exact(Evidence.Alpha.ignore))
                        .differentPixels());
    }

    @Test
    void halfOpenRoiAndOverlappingMaskUnionAreNotClipped() {
        var expected = new Evidence.Pixels(3, 2, new byte[24]);
        var actual = new byte[24];
        actual[0] = 99;
        actual[20] = 1;
        var p =
                new Evidence.Parameters(
                        new Evidence.Rect(1, 0, 2, 2),
                        List.of(new Evidence.Rect(1, 0, 1, 1), new Evidence.Rect(1, 0, 2, 1)),
                        Evidence.Alpha.ignore,
                        0,
                        0);
        var r = service.compare(expected, new Evidence.Pixels(3, 2, actual), p);
        assertEquals(2, r.comparedPixels());
        assertEquals(1, r.differentPixels());
        assertEquals(new Evidence.Rect(2, 1, 1, 1), r.boundingBox());
        assertEquals(0, r.diff().rgba()[3]);
        assertEquals(255, Byte.toUnsignedInt(r.diff().rgba()[19]));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        service.compare(
                                a(),
                                a(),
                                new Evidence.Parameters(
                                        new Evidence.Rect(1, 0, 2, 1),
                                        List.of(),
                                        Evidence.Alpha.compare,
                                        0,
                                        0)));
    }

    @Test
    void toleranceIsInclusiveAndDifferentPixelAllowanceIsSeparate() {
        var changed =
                image(
                        (byte) 12,
                        (byte) 20,
                        (byte) 30,
                        (byte) 0,
                        (byte) 43,
                        (byte) 50,
                        (byte) 60,
                        (byte) 255);
        var r =
                service.compare(
                        a(),
                        changed,
                        new Evidence.Parameters(null, List.of(), Evidence.Alpha.compare, 2, 1));
        assertEquals(Evidence.Verdict.passed, r.verdict());
        assertEquals(1, r.differentPixels());
        assertEquals(3, r.maximumChannelError());
        assertEquals(new Evidence.Rect(1, 0, 1, 1), r.boundingBox());
        assertEquals(
                Evidence.Verdict.rejected,
                service.compare(
                                a(),
                                changed,
                                new Evidence.Parameters(
                                        null, List.of(), Evidence.Alpha.compare, 2, 0))
                        .verdict());
    }

    @Test
    void emptyRegionsAndBadLimitsAreOperationalErrorsWhileDimensionMismatchIsARejection() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        service.compare(
                                a(),
                                a(),
                                new Evidence.Parameters(
                                        null,
                                        List.of(new Evidence.Rect(0, 0, 2, 1)),
                                        Evidence.Alpha.compare,
                                        0,
                                        0)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Evidence.Parameters(null, List.of(), Evidence.Alpha.compare, 256, 0));
        var mismatch =
                service.compare(
                        a(),
                        image((byte) 0, (byte) 0, (byte) 0, (byte) 0),
                        Evidence.Parameters.exact(Evidence.Alpha.compare));
        assertEquals(Evidence.Verdict.dimension_mismatch, mismatch.verdict());
        assertEquals(0, mismatch.comparedPixels());
    }
}
