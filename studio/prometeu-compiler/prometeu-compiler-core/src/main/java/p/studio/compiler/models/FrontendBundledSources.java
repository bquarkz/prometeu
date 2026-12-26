package p.studio.compiler.models;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import p.studio.AppMode;

/** Catalogue of sources installed with a frontend, selected by major version and target. */
@FunctionalInterface
public interface FrontendBundledSources {
    /** Lists source metadata without opening the members for reading. */
    List<Module> modules(int stdlibVersion, AppMode target, Runnable checkCancelled)
            throws IOException;

    enum Family {
        SDK,
        CORE
    }

    enum Role {
        SOURCE,
        MODULE_SURFACE
    }

    record Module(
            Family family,
            List<String> pathSegments,
            List<Source> sources,
            List<Source> resources) {
        public Module(Family family, List<String> pathSegments, List<Source> sources) {
            this(family, pathSegments, sources, List.of());
        }

        public Module {
            pathSegments = List.copyOf(pathSegments);
            sources = List.copyOf(sources);
            resources = List.copyOf(resources);
        }
    }

    /** Optional capability for opening the exact installed member. */
    record Source(String name, Role role, Optional<Opener> opener) {
        public Source {
            Objects.requireNonNull(opener);
        }

        public Source(String name, Role role) {
            this(name, role, Optional.empty());
        }

        // A fresh capability does not change the member's catalogue metadata.
        @Override
        public boolean equals(Object other) {
            return other instanceof Source source
                    && Objects.equals(name, source.name)
                    && role == source.role;
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, role);
        }
    }

    @FunctionalInterface
    interface Opener {
        /** Opens a fresh stream for this member. The caller closes the stream. */
        InputStream open() throws IOException;
    }
}
