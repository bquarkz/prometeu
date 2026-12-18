package p.studio.api.session;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;

/** Private, project-local recovery for one editing session. */
public interface ProjectDocumentRecovery {
    /**
     * Revision zero denotes presentation without an attached editor. Positions use UTF-16 offsets.
     */
    record Tab(
            String id,
            CodeDocumentRef source,
            int revision,
            boolean pinned,
            int caret,
            int anchor,
            double scrollX,
            double scrollY) {
        public Tab {
            Objects.requireNonNull(id);
            if (id.isEmpty()
                    || revision < 0
                    || caret < 0
                    || anchor < 0
                    || !Double.isFinite(scrollX)
                    || scrollX < 0
                    || !Double.isFinite(scrollY)
                    || scrollY < 0) {
                throw new IllegalArgumentException("Invalid recovered tab");
            }
        }
    }

    /** Tabs appear in display order. A null active ID means no tab is selected. */
    record Layout(List<Tab> tabs, String activeId) {
        public Layout {
            tabs = List.copyOf(tabs);
        }
    }

    enum State {
        IDLE,
        PENDING,
        DURABLE,
        DEGRADED
    }

    record Status(State state, long generation, long durableGeneration, long lagNanos) {}

    /** A null layout indicates that no readable checkpoint is available. */
    record Startup(
            Layout layout,
            Map<String, ProjectDocuments.Editor> editors,
            Map<String, String> cleanHashes,
            Status status) {
        public Startup {
            editors = Map.copyOf(editors);
            cleanHashes = Map.copyOf(cleanHashes);
        }
    }

    /** A divergent draft has a separate write identity and can be saved to a new source. */
    record Conflict(String originalPath, String baseText, Optional<String> diskText) {}

    interface Capture {
        long generation();
    }

    /**
     * Opens the private journal and restores editable drafts. Runs once on a worker before
     * reopening tabs.
     */
    Startup restore();

    /** Freezes tab state and matching document revisions without filesystem I/O. */
    Capture capture(Layout layout);

    /**
     * Publishes a captured checkpoint on a worker. Superseded captures cannot become authoritative.
     */
    Status publish(Capture capture);

    /**
     * Retires the exact confirmed dirty revisions and publishes the resulting layout on a worker.
     */
    Status discard(Layout afterClose, Map<String, Integer> revisions);

    /** Current durability state without filesystem I/O. */
    Status status();
}
