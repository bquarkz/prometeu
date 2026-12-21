package p.studio.api.project;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** A read-only view of the known logical sources of the open project. */
@FunctionalInterface
public interface ProjectSolution {
    Snapshot scan(BooleanSupplier cancelled);

    enum State {
        COMPLETE,
        PARTIAL,
        UNAVAILABLE
    }

    enum GroupKind {
        UNIT,
        CONTAINER
    }

    enum GroupPresentation {
        GROUP_NODE,
        ROOT_CONTENTS
    }

    enum RootRole {
        SOURCE,
        SUPPORT
    }

    enum SourceRole {
        SOURCE,
        MODULE_SURFACE
    }

    record Diagnostic(
            boolean error, Optional<String> code, String message, Optional<String> detail) {}

    record Target(String id, State state, List<Diagnostic> diagnostics) {
        public Target {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    record Group(
            String id,
            Optional<String> parentId,
            String name,
            GroupKind kind,
            GroupPresentation presentation,
            Optional<ProjectGroupCoordinates> coordinates) {
        public Group {
            Objects.requireNonNull(presentation, "presentation");
        }

        public Group(
                String id,
                Optional<String> parentId,
                String name,
                GroupKind kind,
                GroupPresentation presentation) {
            this(id, parentId, name, kind, presentation, Optional.empty());
        }

        public Group(String id, Optional<String> parentId, String name, GroupKind kind) {
            this(id, parentId, name, kind, GroupPresentation.GROUP_NODE, Optional.empty());
        }
    }

    /** The ID is opaque. The path is for display and grants no document access. */
    record Source(String id, String name, String relativePath) {}

    record Participation(
            String targetId,
            Set<RootRole> rootRoles,
            boolean entrypoint,
            Optional<SourceRole> role) {
        public Participation {
            rootRoles = Set.copyOf(rootRoles);
        }
    }

    /** An absent group places the source in the neutral list of admitted sources. */
    record Occurrence(Optional<String> groupId, Source source, List<Participation> participations) {
        public Occurrence {
            participations = List.copyOf(participations);
        }
    }

    /** State describes local admission. Organization failure is reported separately. */
    record Snapshot(
            Optional<UUID> observationId,
            String projectName,
            State state,
            List<Target> targets,
            List<Group> groups,
            List<Occurrence> occurrences,
            List<Diagnostic> diagnostics,
            Optional<Diagnostic> organizationFailure) {
        public Snapshot {
            targets = List.copyOf(targets);
            groups = List.copyOf(groups);
            occurrences = List.copyOf(occurrences);
            diagnostics = List.copyOf(diagnostics);
        }
    }
}
