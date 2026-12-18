package p.studio.core.session;

import java.util.*;
import java.util.concurrent.CancellationException;
import p.studio.api.automation.Evidence;

/** Deterministic channel comparison in original top-left coordinates; no image toolkit. */
public final class CheckpointComparison {
    public record Result(
            Evidence.Parameters parameters,
            Evidence.Verdict verdict,
            long comparedPixels,
            long differentPixels,
            int maximumChannelError,
            Evidence.Rect boundingBox,
            Evidence.Pixels diff) {}

    public Result compare(Evidence.Pixels expected, Evidence.Pixels actual, Evidence.Parameters p) {
        Objects.requireNonNull(p);
        var roi =
                p.roi() == null
                        ? new Evidence.Rect(0, 0, expected.width(), expected.height())
                        : p.roi();
        roi.requireInside(expected.width(), expected.height());
        p.masks().forEach(r -> r.requireInside(expected.width(), expected.height()));
        var normalized =
                new Evidence.Parameters(
                        roi, p.masks(), p.alpha(), p.channelLimit(), p.allowedDifferentPixels());
        long eligible = 0;
        for (int y = roi.y(); y < (long) roi.y() + roi.height(); y++) {
            cancelled();
            for (int x = roi.x(); x < (long) roi.x() + roi.width(); x++)
                if (!masked(p.masks(), x, y)) eligible++;
        }
        if (eligible == 0)
            throw new IllegalArgumentException("Comparison region contains no pixels");
        byte[] a = expected.rgba(), b = actual.rgba(), diff = new byte[a.length];
        if (expected.width() != actual.width() || expected.height() != actual.height())
            return new Result(
                    normalized,
                    Evidence.Verdict.dimension_mismatch,
                    0,
                    0,
                    0,
                    null,
                    new Evidence.Pixels(expected.width(), expected.height(), diff));
        long compared = 0, different = 0;
        int max = 0, minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
        for (int y = 0; y < expected.height(); y++)
            for (int x = 0; x < expected.width(); x++) {
                if (x == 0) cancelled();
                int index = (y * expected.width() + x) * 4;
                if (!roi.contains(x, y) || masked(p.masks(), x, y))
                    continue; // excluded: transparent black
                compared++;
                int error = 0;
                for (int c = 0; c < (p.alpha() == Evidence.Alpha.compare ? 4 : 3); c++)
                    error =
                            Math.max(
                                    error,
                                    Math.abs(
                                            Byte.toUnsignedInt(a[index + c])
                                                    - Byte.toUnsignedInt(b[index + c])));
                max = Math.max(max, error);
                diff[index + 3] = (byte) 255;
                if (error > p.channelLimit()) {
                    different++;
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                    diff[index] = (byte) 255;
                    diff[index + 1] = (byte) error; // differing: opaque red/yellow
                } else {
                    diff[index + 1] = (byte) 96;
                } // compared within tolerance: opaque green
            }
        return new Result(
                normalized,
                different <= p.allowedDifferentPixels()
                        ? Evidence.Verdict.passed
                        : Evidence.Verdict.rejected,
                compared,
                different,
                max,
                different == 0
                        ? null
                        : new Evidence.Rect(minX, minY, maxX - minX + 1, maxY - minY + 1),
                new Evidence.Pixels(expected.width(), expected.height(), diff));
    }

    private static void cancelled() {
        if (Thread.currentThread().isInterrupted())
            throw new CancellationException("Comparison cancelled before publication");
    }

    private static boolean masked(List<Evidence.Rect> masks, int x, int y) {
        return masks.stream().anyMatch(r -> r.contains(x, y));
    }
}
