package p.studio.api.assets;

import java.util.Objects;

public record AssetCapacityState(
        double progress,
        AssetCapacityLevel level,
        boolean blocked,
        String labelText,
        String hintText) {

    public AssetCapacityState {
        // A negative value represents an unavailable measurement.
        progress = progress < 0 || !Double.isFinite(progress) ? -1.0d : Math.min(1.0d, progress);
        level = Objects.requireNonNullElse(level, AssetCapacityLevel.SAFE);
        labelText = Objects.requireNonNullElse(labelText, "");
        hintText = Objects.requireNonNullElse(hintText, "");
    }
}
