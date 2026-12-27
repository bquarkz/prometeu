package p.studio.api.session;

import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Session-scoped source context for background highlighting. */
public interface ProjectHighlightContext extends AutoCloseable {
    /** Captures a coherent view on a worker, or empty when unavailable or cancelled. */
    Optional<ProjectHighlightView> capture(
            ProjectDocuments.Document target, BooleanSupplier cancelled);

    /** Captures the current project inventory and overlays without an editor target. */
    default Optional<ProjectHighlightView> captureProject(BooleanSupplier cancelled) {
        return Optional.empty();
    }

    /** Captures the selected source origins without an editor target. */
    default Optional<ProjectHighlightView> captureProject(
            Set<ProjectHighlightScope> scopes, BooleanSupplier cancelled) {
        return captureProject(cancelled);
    }

    /** Captures an installed read-only source identified by its real reader request. */
    default Optional<ProjectHighlightView> captureInstalled(
            p.studio.api.project.ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        return Optional.empty();
    }

    /** Captures the document and admitted dependency sources for navigation queries. */
    default Optional<ProjectHighlightView> captureConsultation(
            ProjectDocuments.Document target, BooleanSupplier cancelled) {
        return capture(target, cancelled);
    }

    /** Captures an installed or admitted read-only dependency source for navigation queries. */
    default Optional<ProjectHighlightView> captureConsultation(
            p.studio.api.project.ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        return request instanceof p.studio.api.project.ProjectSourceReader.InstalledSource
                ? captureInstalled(request, cancelled)
                : Optional.empty();
    }

    /** Captures the document and its admitted dependency sources for hover documentation. */
    default Optional<ProjectHighlightView> captureHover(
            ProjectDocuments.Document target, BooleanSupplier cancelled) {
        return capture(target, cancelled);
    }

    /** Captures an installed or admitted read-only dependency source for hover documentation. */
    default Optional<ProjectHighlightView> captureHover(
            p.studio.api.project.ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        return request instanceof p.studio.api.project.ProjectSourceReader.InstalledSource
                ? captureInstalled(request, cancelled)
                : Optional.empty();
    }

    /** Checks the complete view before applying or repainting a result. */
    boolean isCurrent(ProjectHighlightView view);

    /** Refreshes source observations and validates the captured view. */
    default boolean isCurrentOnDisk(ProjectHighlightView view, BooleanSupplier cancelled) {
        return !cancelled.getAsBoolean() && isCurrent(view);
    }

    /** Observes dependency source changes while a result from the capture remains available. */
    default AutoCloseable observeDependencySources(
            ProjectHighlightView view, Runnable invalidated) {
        return () -> {};
    }

    /** Checks whether every dependency except the captured target remains unchanged. */
    default boolean dependenciesCurrent(ProjectHighlightView view) {
        return false;
    }

    /** In-memory observed identity/version for an admitted source; empty when unavailable. */
    default Optional<p.studio.api.project.SourceRevision> backingVersion(
            p.studio.api.project.ProjectSourceReader.Request request,
            java.nio.file.Path sourceKey) {
        return Optional.empty();
    }

    default Optional<p.studio.api.project.SourceRevision> backingVersion(
            p.studio.api.project.ProjectSourceReader.Request request) {
        return Optional.empty();
    }

    /** Validates a view after exactly one new target document was opened from it. */
    default boolean isCurrentAfterOpening(
            ProjectHighlightView view,
            ProjectHighlightSource source,
            ProjectDocuments.Document opened) {
        return false;
    }

    /** Registers a change signal. Callbacks can run on any thread. */
    AutoCloseable observe(Runnable changed);

    /** Registers a change signal for navigation inputs, excluding documentation-only changes. */
    default AutoCloseable observeConsultation(Runnable changed) {
        return observe(changed);
    }

    @Override
    void close();
}
