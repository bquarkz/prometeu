package p.studio.api.automation;

import java.util.UUID;
import p.studio.api.project.ScenePlayComposition;

/** Explicit build identity; a target never changes the machine mode or app identity. */
public record BuildSelection(String targetId, String buildId, ScenePlayComposition scenePlay) {
    public BuildSelection(String targetId, String buildId) {
        this(targetId, buildId, null);
    }

    public BuildSelection {
        targetId = targetId == null ? GuestTests.PRODUCTION : targetId;
        if (!targetId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
                || buildId == null
                || !buildId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid build target/identity");
    }

    public boolean production() {
        return GuestTests.PRODUCTION.equals(targetId);
    }

    public static BuildSelection productionBuild() {
        return new BuildSelection(GuestTests.PRODUCTION, UUID.randomUUID().toString());
    }
}
