package p.studio.api.session;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Resource locations needed to review an interrupted publication. */
public record ResourceEditContext(String label, List<String> resourcePaths) {
    public ResourceEditContext {
        Objects.requireNonNull(label);
        resourcePaths = List.copyOf(resourcePaths);
        if (label.isBlank()
                || label.length() > 1024
                || resourcePaths.isEmpty()
                || resourcePaths.size() > 1024)
            throw new IllegalArgumentException("Invalid resource edit description");
        for (var path : resourcePaths) {
            var value = Path.of(path);
            if (path.isBlank()
                    || path.equals(".")
                    || path.length() > 4096
                    || value.isAbsolute()
                    || !value.normalize().equals(value)
                    || value.startsWith(".."))
                throw new IllegalArgumentException("Invalid resource path");
        }
    }
}
