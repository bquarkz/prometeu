package p.studio.ui.javafx.code;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import org.fxmisc.richtext.model.PlainTextChange;
import org.reactfx.Subscription;
import p.studio.api.session.ProjectDocuments;

/** Connects the visual text area to the authoritative project document. */
public final class EditorDocumentBinding {
    private final StudioEditorArea area;
    private final ProjectDocuments.Editor document;
    private ProjectDocuments.Document state;
    private EditorDocumentListener listener;
    private BooleanSupplier externallyRendering;
    private Subscription changes;
    private Runnable stopObservation;
    private boolean rendering;

    public EditorDocumentBinding(StudioEditorArea area, ProjectDocuments.Editor document) {
        this.area = Objects.requireNonNull(area);
        this.document = document;
    }

    public ProjectDocuments.Document state() {
        return state;
    }

    public void state(ProjectDocuments.Document value) {
        state = value;
    }

    /** Coalesces document signals onto the JavaFX thread; closing stops delivery. */
    public Runnable observe(Runnable listener) {
        if (document == null) return () -> {};
        AtomicBoolean queued = new AtomicBoolean();
        AtomicBoolean closed = new AtomicBoolean();
        Runnable stop =
                document.observe(() -> {
                    if (!closed.get() && queued.compareAndSet(false, true)) {
                        Platform.runLater(() -> {
                            queued.set(false);
                            if (!closed.get()) listener.run();
                        });
                    }
                });
        return () -> {
            closed.set(true);
            stop.run();
        };
    }

    /** Connects an editor without any project-specific presentation hooks. */
    public void connect() {
        connect(new EditorDocumentListener() {}, () -> false);
    }

    /** Connects both edit and observation streams. Call on the JavaFX thread. */
    public void connect(EditorDocumentListener listener, BooleanSupplier externallyRendering) {
        if (changes != null) throw new IllegalStateException("Already connected");
        if (state == null && document != null) {
            state = document.snapshot();
            area.replaceText(state.text());
            area.getUndoManager().forgetHistory();
        }
        this.listener = Objects.requireNonNull(listener);
        this.externallyRendering = Objects.requireNonNull(externallyRendering);
        changes = area.plainTextChanges().subscribe(this::changed);
        stopObservation = observe(() -> synchronize(false));
        if (document != null && !Objects.equals(state, document.snapshot())) {
            Platform.runLater(() -> {
                if (changes != null) synchronize(false);
            });
        }
    }

    private void changed(PlainTextChange change) {
        boolean suppressed = rendering || externallyRendering.getAsBoolean();
        listener.beforeChange(change, suppressed);
        if (suppressed) return;
        if (document == null) {
            listener.unboundChanged();
            return;
        }
        try {
            var before = state.text();
            int start = change.getPosition();
            int end = start + change.getRemoved().length();
            String expected =
                    before.substring(0, start) + change.getInserted() + before.substring(end);
            var next = replace(state.revision(), change);
            if (!expected.equals(next.text()))
                throw new IllegalStateException("Document rejected edit");
            listener.committed(next, change);
            state = next;
        } catch (IllegalStateException
                | IllegalArgumentException
                | IndexOutOfBoundsException error) {
            listener.rejected(error);
            Platform.runLater(() -> {
                if (changes != null) synchronize(true);
            });
        }
    }

    /** Reconciles the current document snapshot, preserving viewport and selection. */
    public void synchronize(boolean force) {
        if (document == null || !listener.canSynchronize()) return;
        var latest = document.snapshot();
        if (!listener.acceptSnapshot(latest)) return;
        var previous = state;
        boolean changedText =
                (latest.revision() != previous.revision() || force)
                        && !latest.text().equals(area.getText());
        if (changedText) {
            boolean continuous =
                    previous.id().equals(latest.id())
                            && Objects.equals(previous.binding(), latest.binding())
                            && Objects.equals(previous.sourceId(), latest.sourceId())
                            && previous.bound() == latest.bound()
                            && latest.revision() > previous.revision()
                            && previous.text().equals(area.getText());
            rendering = true;
            try {
                render(previous.text(), latest.text(), continuous);
            } finally {
                rendering = false;
            }
            area.getUndoManager().forgetHistory();
        }
        listener.synchronizedDocument(previous, latest);
        state = latest;
    }

    public void close() {
        if (changes != null) {
            changes.unsubscribe();
            changes = null;
        }
        if (stopObservation != null) {
            stopObservation.run();
            stopObservation = null;
        }
    }

    public ProjectDocuments.Document replace(int revision, PlainTextChange change) {
        return document.replace(
                revision,
                change.getPosition(),
                change.getPosition() + change.getRemoved().length(),
                change.getInserted());
    }

    /** Applies a document update while preserving selection and viewport. */
    public void render(String before, String after, boolean continuous) {
        int anchor = area.getAnchor();
        int caret = area.getCaretPosition();
        double scrollX = area.estimatedScrollXProperty().getValue();
        double scrollY = area.estimatedScrollYProperty().getValue();
        if (continuous) {
            var edit = CodeTextSplice.between(before, after);
            area.replaceText(edit.start(), edit.end(), edit.inserted());
        } else {
            area.replaceText(after);
        }
        area.selectRange(Math.min(anchor, area.getLength()), Math.min(caret, area.getLength()));
        area.estimatedScrollXProperty().setValue(scrollX);
        area.estimatedScrollYProperty().setValue(scrollY);
    }
}
