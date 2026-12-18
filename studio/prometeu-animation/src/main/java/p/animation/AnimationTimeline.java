package p.animation;

import static p.animation.AnimationDocument.*;

import java.util.*;

/** Explicit-tick editorial playback, qualified against the PBS implementation. */
public final class AnimationTimeline {
    public enum State {
        Stopped,
        Playing,
        Paused,
        Finished
    }

    public record Observation(
            String clipName, String artifactId, int glyphId, long phase, State state) {}

    private final Animator animator;
    private final Map<String, Binding> bindings;
    private Clip clip;
    private long phase;
    private State state = State.Stopped;

    public AnimationTimeline(AnimationDocument document, String animatorId) {
        animator =
                document.animators().stream()
                        .filter(a -> a.id().equals(animatorId))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("unknown_animator"));
        var values = new HashMap<String, Binding>();
        document.bindings().forEach(b -> values.put(b.artifactId(), b));
        bindings = Map.copyOf(values);
        clip = find(animator.initialClip());
    }

    private Clip find(String name) {
        return animator.clips().stream()
                .filter(c -> c.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown_clip"));
    }

    public void select(String name) {
        var selected = find(name);
        clip = selected;
        phase = 0;
        state = State.Stopped;
    }

    public void play(String name) {
        select(name);
        state = State.Playing;
    }

    public void pause() {
        if (state == State.Playing) state = State.Paused;
    }

    public void resume() {
        if (state == State.Paused) state = State.Playing;
    }

    public void stop() {
        phase = 0;
        state = State.Stopped;
    }

    public void restart() {
        phase = 0;
        state = State.Playing;
    }

    public void advance(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("invalid_ticks");
        if (ticks == 0 || state != State.Playing) return;
        if (phase > Long.MAX_VALUE - ticks) throw new IllegalArgumentException("overflow");
        long next = phase + ticks;
        long total = total(clip);
        var nextState = state;
        if (clip.mode().equals("loop")) next %= total;
        else if (next >= total) {
            next = total;
            nextState = State.Finished;
        }
        phase = next;
        state = nextState;
    }

    public Observation observation() {
        long end = 0;
        Frame selected = clip.frames().getLast();
        for (var frame : clip.frames()) {
            end = Math.addExact(end, frame.durationTicks());
            if (phase < end) {
                selected = frame;
                break;
            }
        }
        var binding = bindings.get(selected.artifactId());
        if (binding == null) throw new IllegalArgumentException("unbound_frame");
        return new Observation(clip.name(), selected.artifactId(), binding.glyphId(), phase, state);
    }

    public static Observation sample(
            AnimationDocument doc, String animatorId, String clipName, long elapsedTicks) {
        if (elapsedTicks < 0) throw new IllegalArgumentException("invalid_ticks");
        var timeline = new AnimationTimeline(doc, animatorId);
        timeline.play(clipName);
        long total = total(timeline.clip);
        if (timeline.clip.mode().equals("loop")) timeline.phase = elapsedTicks % total;
        else {
            timeline.phase = Math.min(elapsedTicks, total);
            if (elapsedTicks >= total) timeline.state = State.Finished;
        }
        return timeline.observation();
    }

    private static long total(Clip clip) {
        long total = 0;
        for (var frame : clip.frames()) total = Math.addExact(total, frame.durationTicks());
        return total;
    }
}
