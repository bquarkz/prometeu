package p.studio.compiler.models;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

/** A source root in descriptor order, retaining the declaration that resolved to it. */
public record SourceRoot(Optional<Path> declaredPath, Path canonicalPath, Set<Role> roles) {
    public SourceRoot {
        roles = Set.copyOf(roles);
    }

    public enum Role {
        SOURCE,
        SUPPORT
    }

    public static SourceRoot unclassified(Path canonicalPath) {
        return new SourceRoot(Optional.empty(), canonicalPath, Set.of());
    }
}
