package p.studio.api.session;

import java.util.Optional;
import java.util.function.BooleanSupplier;

/** Session-scoped source context for background highlighting. */
public interface ProjectHighlightContext extends AutoCloseable {
    /** Captures a coherent view on a worker, or empty when unavailable or cancelled. */
    Optional<ProjectHighlightView> capture(
            ProjectDocuments.Document target, BooleanSupplier cancelled);

    /** Checks the complete view before applying or repainting a result. */
    boolean isCurrent(ProjectHighlightView view);

    /** Registers a change signal. Callbacks can run on any thread. */
    AutoCloseable observe(Runnable changed);

    @Override
    void close();
}
