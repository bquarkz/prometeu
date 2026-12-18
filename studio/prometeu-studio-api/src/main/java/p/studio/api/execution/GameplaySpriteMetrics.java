package p.studio.api.execution;

/** Sprite selection counters associated with one completed gameplay frame. */
public record GameplaySpriteMetrics(
        long submitted,
        long invalid,
        long candidateOverflow,
        long culled,
        long visible,
        long admitted,
        long visibleOverflow) {}
