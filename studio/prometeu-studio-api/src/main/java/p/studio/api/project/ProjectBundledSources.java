package p.studio.api.project;

import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** Read-only source metadata for the libraries installed with the selected frontend. */
@FunctionalInterface
public interface ProjectBundledSources {
    Snapshot scan(BooleanSupplier cancelled);

    enum Family {
        SDK,
        CORE
    }

    enum State {
        AVAILABLE,
        UNAVAILABLE
    }

    enum Role {
        SOURCE,
        MODULE_SURFACE
    }

    record Selection(String languageId, int stdlibVersion, ProjectTarget target) {}

    record Snapshot(Selection selection, List<Root> roots) {
        public Snapshot {
            roots = List.copyOf(roots);
        }
    }

    /** Installed families have no add or remove operation. */
    record Root(Family family, State state, List<Module> modules, Optional<String> diagnostic) {
        public Root {
            modules = List.copyOf(modules);
        }
    }

    record Module(
            String id, List<String> pathSegments, List<Source> sources, List<Resource> resources) {
        public Module(String id, List<String> pathSegments, List<Source> sources) {
            this(id, pathSegments, sources, List.of());
        }

        public Module {
            pathSegments = List.copyOf(pathSegments);
            sources = List.copyOf(sources);
            resources = List.copyOf(resources);
        }
    }

    record Resource(String id, String name) {}

    /** IDs are opaque and carry no authority to open paths or mutate content. */
    record Source(String id, String name, Role role) {}
}
