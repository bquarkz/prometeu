package p.studio.app.runtime.studio;

import p.studio.api.execution.GameplayFrameTiming;
import p.studio.api.execution.GameplayTimingSummary;

/** One-second reception windows. Call under the frame pool lock. */
final class GameplayTimingAccumulator {
    private static final long SECOND = 1_000_000_000L;
    private boolean started;
    private long epoch, start, count, audioCount;
    private double total, preparation, blit, peak, overlap, audioTotal, deadline, voices;
    private GameplayTimingSummary completed;

    void add(long frameEpoch, long now, GameplayFrameTiming timing) {
        if (!started || epoch != frameEpoch) {
            started = true;
            epoch = frameEpoch;
            start = now;
            completed = null;
            clear();
        }
        advance(now);
        if (timing == null) return;
        count++;
        total += timing.total();
        preparation += timing.preparation();
        blit += timing.blit();
        peak = Math.max(peak, timing.total());
        var audio = timing.audio();
        if (audio != null) {
            audioCount++;
            overlap += audio.overlap();
            audioTotal += timing.total();
            deadline += 100.0 * audio.blockWork() / audio.blockBudget();
            voices += audio.voices();
        }
    }

    GameplayTimingSummary snapshot(long now) {
        if (!started) return null;
        advance(now);
        return completed;
    }

    private void advance(long now) {
        long elapsed = now - start;
        if (elapsed < SECOND) return;
        long windows = elapsed / SECOND;
        if (windows == 1 && count > 0) {
            var audio =
                    audioCount == 0
                            ? null
                            : new GameplayTimingSummary.Audio(
                                    overlap / audioCount,
                                    audioTotal / audioCount,
                                    deadline / audioCount,
                                    voices / audioCount,
                                    audioCount);
            completed =
                    new GameplayTimingSummary(
                            total / count, preparation / count, blit / count, peak, count, audio);
        } else completed = null;
        clear();
        start += windows * SECOND;
    }

    private void clear() {
        count = audioCount = 0;
        total = preparation = blit = peak = overlap = audioTotal = deadline = voices = 0;
    }
}
