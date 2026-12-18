package p.studio.app.runtime.studio;

import java.io.IOException;
import java.util.ArrayDeque;
import p.studio.api.execution.ExecutionFrame;
import p.studio.api.execution.GameplayFrameTiming;
import p.studio.api.execution.GameplaySpriteMetrics;
import p.studio.api.execution.GameplayTimingSummary;

/** Three CPU buffers; at most one presentation lease, independent of reception. */
final class LatestFramePool implements AutoCloseable {
    private final int width, height;
    private final ArrayDeque<byte[]> free = new ArrayDeque<>(3);
    private Pending pending;
    private boolean leased, closed;
    private final GameplayTimingAccumulator timings = new GameplayTimingAccumulator();

    private record Pending(
            byte[] pixels,
            long id,
            long epoch,
            long receivedAt,
            GameplayFrameTiming timing,
            GameplaySpriteMetrics sprites) {}

    LatestFramePool(int width, int height) throws IOException {
        this.width = width;
        this.height = height;
        int size = StudioWire.frameBytes(width, height, width);
        for (int i = 0; i < 3; i++) free.add(new byte[size]);
    }

    synchronized byte[] receive() throws IOException {
        if (closed) throw new IOException("Video pool closed");
        byte[] pixels = free.poll();
        if (pixels == null) throw new IOException("Video ownership exhausted");
        return pixels;
    }

    synchronized void recycle(byte[] pixels) {
        if (!closed) free.add(pixels);
    }

    synchronized void publish(byte[] pixels, long id, long epoch) {
        publish(pixels, id, epoch, System.nanoTime());
    }

    synchronized void publish(byte[] pixels, long id, long epoch, long receivedAt) {
        publish(pixels, id, epoch, receivedAt, null);
    }

    synchronized long recordTiming(long epoch, GameplayFrameTiming timing) {
        long receivedAt = System.nanoTime();
        recordTiming(epoch, receivedAt, timing);
        return receivedAt;
    }

    synchronized void recordTiming(long epoch, long receivedAt, GameplayFrameTiming timing) {
        if (!closed) timings.add(epoch, receivedAt, timing);
    }

    synchronized void publish(
            byte[] pixels, long id, long epoch, long receivedAt, GameplayFrameTiming timing) {
        recordTiming(epoch, receivedAt, timing);
        publishRecorded(pixels, id, epoch, receivedAt, timing);
    }

    synchronized void publishRecorded(
            byte[] pixels, long id, long epoch, long receivedAt, GameplayFrameTiming timing) {
        publishRecorded(pixels, id, epoch, receivedAt, timing, null);
    }

    synchronized void publishRecorded(
            byte[] pixels,
            long id,
            long epoch,
            long receivedAt,
            GameplayFrameTiming timing,
            GameplaySpriteMetrics sprites) {
        if (closed) return;
        if (pending != null) free.add(pending.pixels());
        pending = new Pending(pixels, id, epoch, receivedAt, timing, sprites);
    }

    synchronized GameplayTimingSummary timingSummary(long now) {
        return closed ? null : timings.snapshot(now);
    }

    synchronized ExecutionFrame acquire() {
        if (closed || leased || pending == null) return null;
        Pending owned = pending;
        pending = null;
        leased = true;
        return new ExecutionFrame(
                width,
                height,
                owned.id(),
                owned.epoch(),
                owned.pixels(),
                owned.receivedAt(),
                owned.timing(),
                owned.sprites(),
                () -> {
                    synchronized (this) {
                        leased = false;
                        if (!closed) free.add(owned.pixels());
                    }
                });
    }

    @Override
    public synchronized void close() {
        closed = true;
        pending = null;
        free.clear();
    }

    static void rgbaToBgraPre(byte[] pixels) {
        for (int i = 0; i < pixels.length; i += 4) {
            int r = pixels[i] & 255,
                    g = pixels[i + 1] & 255,
                    b = pixels[i + 2] & 255,
                    a = pixels[i + 3] & 255;
            pixels[i] = (byte) ((b * a + 127) / 255);
            pixels[i + 1] = (byte) ((g * a + 127) / 255);
            pixels[i + 2] = (byte) ((r * a + 127) / 255);
        }
    }
}
