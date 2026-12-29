package p.studio.api.execution;

import java.util.List;

/** Read-only snapshot of the virtual cameras in one Play session. */
public record CameraObservation(long revision, List<Entry> cameras) {
    public CameraObservation {
        cameras = List.copyOf(cameras);
    }

    public record Entry(
            String scene,
            String object,
            int sceneInstance,
            int priority,
            long registration,
            boolean selected) {}
}
