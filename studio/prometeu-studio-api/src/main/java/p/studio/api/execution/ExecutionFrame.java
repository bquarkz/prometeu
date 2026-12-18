package p.studio.api.execution;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Exclusive lease of stable BGRA_PRE pixels. Copy before close; never retain pixels after close.
 */
public final class ExecutionFrame implements AutoCloseable {
    private final int width, height;
    private final long id, epoch;
    private final long receivedAtNanos;
    private final GameplayFrameTiming gameplayTiming;
    private final GameplaySpriteMetrics spriteMetrics;
    private final ByteBuffer pixels;
    private final Runnable release;
    private final AtomicBoolean closed = new AtomicBoolean();

    public ExecutionFrame(
            int width, int height, long id, long epoch, byte[] pixels, Runnable release) {
        this(width, height, id, epoch, pixels, System.nanoTime(), release);
    }

    public ExecutionFrame(
            int width,
            int height,
            long id,
            long epoch,
            byte[] pixels,
            long receivedAtNanos,
            Runnable release) {
        this(width, height, id, epoch, pixels, receivedAtNanos, null, release);
    }

    public ExecutionFrame(
            int width,
            int height,
            long id,
            long epoch,
            byte[] pixels,
            long receivedAtNanos,
            GameplayFrameTiming timing,
            Runnable release) {
        this(width, height, id, epoch, pixels, receivedAtNanos, timing, null, release);
    }

    public ExecutionFrame(
            int width,
            int height,
            long id,
            long epoch,
            byte[] pixels,
            long receivedAtNanos,
            GameplayFrameTiming timing,
            GameplaySpriteMetrics spriteMetrics,
            Runnable release) {
        this.gameplayTiming = timing;
        this.spriteMetrics = spriteMetrics;
        if (width <= 0
                || height <= 0
                || pixels.length % 4 != 0
                || (long) width * height != pixels.length / 4L)
            throw new IllegalArgumentException("Invalid frame dimensions");
        this.width = width;
        this.height = height;
        this.id = id;
        this.epoch = epoch;
        this.receivedAtNanos = receivedAtNanos;
        this.pixels = ByteBuffer.wrap(pixels).asReadOnlyBuffer();
        this.release = Objects.requireNonNull(release);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public long frameId() {
        return id;
    }

    public long epoch() {
        return epoch;
    }

    public long receivedAtNanos() {
        return receivedAtNanos;
    }

    public GameplayFrameTiming gameplayTiming() {
        return gameplayTiming;
    }

    public GameplaySpriteMetrics spriteMetrics() {
        return spriteMetrics;
    }

    public ByteBuffer pixels() {
        if (closed.get()) throw new IllegalStateException("Frame released");
        return pixels.duplicate();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) release.run();
    }
}
