package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.GameplayFrameTiming;
import p.studio.api.execution.GameplaySpriteMetrics;

class LatestFramePoolTest {
    @Test
    void slowPresentationKeepsLeaseStableAndSkipsPendingFrames() throws Exception {
        var pool = new LatestFramePool(2, 1);
        byte[] first = pool.receive();
        Arrays.fill(first, (byte) 7);
        pool.publish(first, 1, 1);
        var held = pool.acquire();
        assertNotNull(held);
        assertNull(pool.acquire());
        for (int i = 2; i <= 100; i++) {
            byte[] next = pool.receive();
            Arrays.fill(next, (byte) i);
            pool.publish(
                    next,
                    i,
                    1,
                    1L,
                    new GameplayFrameTiming(
                            i * 10L, i, i, new GameplayFrameTiming.Audio(i, 120, 100, 2)));
        }
        assertEquals(7, held.pixels().get(0));
        assertTrue(held.pixels().isReadOnly());
        assertNull(held.gameplayTiming());
        held.close();
        held.close();
        try (var latest = pool.acquire()) {
            assertEquals(
                    new GameplayFrameTiming(
                            1000, 100, 100, new GameplayFrameTiming.Audio(100, 120, 100, 2)),
                    latest.gameplayTiming());
            assertEquals(100, latest.frameId());
            assertEquals(100, latest.pixels().get(0));
        }
        assertNull(pool.acquire());
        pool.close();
        assertThrows(IOException.class, pool::receive);
    }

    @Test
    void spriteMetricsFollowThePresentedFrame() throws Exception {
        var pool = new LatestFramePool(1, 1);
        var first = new GameplaySpriteMetrics(2, 0, 0, 1, 1, 1, 0);
        var second = new GameplaySpriteMetrics(3, 0, 0, 1, 2, 2, 0);
        pool.publishRecorded(pool.receive(), 1, 1, 100, null, first);
        pool.publishRecorded(pool.receive(), 2, 1, 200, null, second);
        try (var frame = pool.acquire()) {
            assertEquals(2, frame.frameId());
            assertEquals(second, frame.spriteMetrics());
        }
        pool.close();
    }

    @Test
    void summaryIncludesReplacedFramesAndExpiresWithoutNewFrames() throws Exception {
        var pool = new LatestFramePool(1, 1);
        var audio = new GameplayFrameTiming.Audio(10, 30, 20, 2);
        pool.publish(pool.receive(), 1, 1, 100, new GameplayFrameTiming(100, 30, 20, audio));
        pool.publish(pool.receive(), 2, 1, 200, new GameplayFrameTiming(300, 90, 60, audio));
        pool.publish(pool.receive(), 3, 1, 300, null);
        assertNull(pool.timingSummary(1_000_000_099L));
        var summary = pool.timingSummary(1_000_000_100L);
        assertEquals(2, summary.frames());
        assertEquals(200, summary.total());
        assertEquals(60, summary.preparation());
        assertEquals(40, summary.blit());
        assertEquals(100, summary.remaining());
        assertEquals(300, summary.peak());
        assertEquals(2, summary.audio().frames());
        assertEquals(10, summary.audio().overlap());
        assertEquals(200, summary.audio().frameTotal());
        assertEquals(150, summary.audio().deadlinePercent());
        try (var frame = pool.acquire()) {
            assertEquals(3, frame.frameId());
        }
        assertSame(summary, pool.timingSummary(1_500_000_100L));
        assertNull(pool.timingSummary(2_000_000_100L));
        pool.publish(pool.receive(), 4, 2, 2_000_000_200L, new GameplayFrameTiming(80, 20, 10));
        assertNull(pool.timingSummary(2_500_000_200L));
        var restarted = pool.timingSummary(3_000_000_200L);
        assertEquals(1, restarted.frames());
        assertEquals(80, restarted.total());
        assertEquals(80, restarted.peak());
        assertNull(restarted.audio());
        pool.close();
        assertNull(pool.timingSummary(3_000_000_300L));
    }

    @Test
    void timingIsRecordedBeforeConversionEvenWhenUiAdvancesWindow() throws Exception {
        var pool = new LatestFramePool(1, 1);
        var timing = new GameplayFrameTiming(100, 30, 20);
        var pixels = pool.receive();
        pool.recordTiming(1, 100, timing);
        var summary = pool.timingSummary(1_000_000_100L);
        assertNotNull(summary);
        assertEquals(1, summary.frames());
        assertEquals(100, summary.total());
        // Conversion and publication can finish after the UI has advanced the window.
        pool.publishRecorded(pixels, 1, 1, 100, timing);
        assertSame(summary, pool.timingSummary(1_500_000_100L));
        assertNull(pool.timingSummary(2_000_000_100L));
        pool.close();
    }

    @Test
    void overlapMayCoincideWithGraphicsAndBufferMayOverrunItsOwnDeadline() {
        var audio = new GameplayFrameTiming.Audio(600, 150, 100, 3);
        assertEquals(200, new GameplayFrameTiming(1000, 500, 300, audio).remaining());
        assertThrows(
                IllegalArgumentException.class, () -> new GameplayFrameTiming(500, 0, 0, audio));
        assertThrows(
                IllegalArgumentException.class, () -> new GameplayFrameTiming.Audio(0, 0, 0, 0));
    }

    @Test
    void rgbaConversionPremultipliesAndOrdersChannels() {
        byte[] bytes = HexFormat.of().parseHex("ff0000ff0000ff80ffffffff");
        LatestFramePool.rgbaToBgraPre(bytes);
        assertArrayEquals(HexFormat.of().parseHex("0000ffff80000080ffffffff"), bytes);
    }
}
