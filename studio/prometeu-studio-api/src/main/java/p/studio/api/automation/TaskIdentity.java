package p.studio.api.automation;

import java.nio.file.Path;
import java.util.Objects;

public record TaskIdentity(Path projectRoot, String value) {
    public TaskIdentity {
        projectRoot = Objects.requireNonNull(projectRoot).toAbsolutePath().normalize();
        if (Objects.requireNonNull(value).isBlank())
            throw new IllegalArgumentException("empty task identity");
    }
}
