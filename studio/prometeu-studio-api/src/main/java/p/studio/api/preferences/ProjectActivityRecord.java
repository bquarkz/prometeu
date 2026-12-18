package p.studio.api.preferences;

import java.util.Objects;

public record ProjectActivityRecord(
        String source, String message, String severity, boolean sticky) {
    public ProjectActivityRecord {
        source = Objects.requireNonNull(source, "source");
        message = Objects.requireNonNull(message, "message");
        severity = Objects.requireNonNull(severity, "severity");
    }
}
