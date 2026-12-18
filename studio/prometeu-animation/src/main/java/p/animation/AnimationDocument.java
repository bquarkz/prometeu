package p.animation;

import java.util.List;
import java.util.Objects;

/** Canonical editorial values; slots, palette, position and playback clocks are external. */
public record AnimationDocument(
        int schemaVersion, String bankAssetUuid, List<Binding> bindings, List<Animator> animators) {
    public static final String FILE_NAME = "animations.studio.json";

    public AnimationDocument {
        Objects.requireNonNull(bankAssetUuid);
        bindings = List.copyOf(bindings);
        animators = List.copyOf(animators);
    }

    public record Binding(String artifactId, int glyphId, String fingerprint) {
        public Binding {
            Objects.requireNonNull(artifactId);
            Objects.requireNonNull(fingerprint);
        }
    }

    public record Animator(String id, String initialClip, List<Clip> clips) {
        public Animator {
            Objects.requireNonNull(id);
            Objects.requireNonNull(initialClip);
            clips = List.copyOf(clips);
        }
    }

    public record Clip(String name, String mode, List<Frame> frames) {
        public Clip {
            Objects.requireNonNull(name);
            Objects.requireNonNull(mode);
            frames = List.copyOf(frames);
        }
    }

    public record Frame(String artifactId, long durationTicks) {
        public Frame {
            Objects.requireNonNull(artifactId);
        }
    }
}
