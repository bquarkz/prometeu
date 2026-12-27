package p.studio.api.session;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A session-owned immutable analysis view. Implementations retain its validation token privately.
 */
public interface ProjectHighlightView {
    /** Null for a project-wide capture. */
    ProjectDocuments.Document target();

    /** Null for a project-wide capture. */
    ProjectHighlightSource targetSource();

    List<ProjectHighlightSource> sources();

    default ProjectHighlightScope sourceScope(ProjectHighlightSource source) {
        return scopeOf(source);
    }

    /** Identifies the dependency that admitted this exact captured source. */
    default Optional<Path> dependencyRoot(ProjectHighlightSource source) {
        return Optional.empty();
    }

    static ProjectHighlightScope scopeOf(ProjectHighlightSource source) {
        return switch (source.origin()) {
            case "SDK", "CORE" -> ProjectHighlightScope.SDK;
            default -> ProjectHighlightScope.PROJECT;
        };
    }

    /** Whether all admitted sources for this scope were enumerated and read. */
    default boolean scopeComplete(ProjectHighlightScope scope) {
        return false;
    }

    /** Whether the source is the only enumerated module surface at its coordinates. */
    default boolean moduleSurfaceConfirmed(ProjectHighlightSource source) {
        return false;
    }

    default Optional<ProjectAnalysisInputs> projectInputs() {
        return Optional.empty();
    }

    default List<ProjectHighlightResource> installedResources() {
        return List.of();
    }

    default List<ProjectHighlightDependencyIndex> dependencyIndices() {
        return List.of();
    }

    default boolean dependencyIndicesAvailable() {
        return false;
    }

    /** Unknown availability is deliberately incomplete. */
    default ProjectHighlightAvailability availability() {
        return new ProjectHighlightAvailability(false, Map.of(), List.of());
    }
}
