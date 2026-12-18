package p.studio.api.execution;

/** Means of frame measurements received during one completed second, in nanoseconds. */
public record GameplayTimingSummary(
        double total, double preparation, double blit, double peak, long frames, Audio audio) {
    public double remaining() {
        return total - preparation - blit;
    }

    /**
     * Means over frames carrying audio data; the same completed audio block may occur more than
     * once.
     */
    public record Audio(
            double overlap,
            double frameTotal,
            double deadlinePercent,
            double voices,
            long frames) {}
}
