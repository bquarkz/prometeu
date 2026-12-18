package p.studio.api.execution;

/** Native elapsed times for the displayed logical Game2D frame, in nanoseconds. */
public record GameplayFrameTiming(long total, long preparation, long blit, Audio audio) {
    public GameplayFrameTiming(long total, long preparation, long blit) {
        this(total, preparation, blit, null);
    }

    /** Overlap with this video frame and work/budget of the latest completed audio block. */
    public record Audio(long overlap, long blockWork, long blockBudget, long voices) {
        public Audio {
            if (overlap < 0 || blockWork < 0 || blockBudget <= 0 || voices < 0)
                throw new IllegalArgumentException("Invalid audio callback measurement");
        }
    }

    public GameplayFrameTiming {
        if (total <= 0
                || preparation < 0
                || blit < 0
                || preparation > total - blit
                || (audio != null && audio.overlap() > total))
            throw new IllegalArgumentException("Invalid Game2D frame durations");
    }

    public long remaining() {
        return total - preparation - blit;
    }
}
