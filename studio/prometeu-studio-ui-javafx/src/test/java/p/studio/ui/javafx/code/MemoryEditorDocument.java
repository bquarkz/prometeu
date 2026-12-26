package p.studio.ui.javafx.code;

import java.util.function.BooleanSupplier;
import p.studio.api.session.ProjectDocuments;

final class MemoryEditorDocument implements ProjectDocuments.Editor {
    private ProjectDocuments.Document state =
            new ProjectDocuments.Document(
                    "test", "test.txt", "text", null, 0, "hello", false, true);
    boolean changeBeforeObservation;
    boolean rejectNext;
    boolean rejectWithSnapshot;
    private Runnable listener = () -> {};

    @Override
    public ProjectDocuments.Document snapshot() {
        return state;
    }

    @Override
    public Runnable observe(Runnable listener) {
        if (changeBeforeObservation) replace(0, 5, 5, "!");
        this.listener = listener;
        return () -> this.listener = () -> {};
    }

    @Override
    public ProjectDocuments.Document replace(int revision, int start, int end, String inserted) {
        if (rejectWithSnapshot) {
            rejectWithSnapshot = false;
            return state;
        }
        if (rejectNext) {
            rejectNext = false;
            throw new IllegalStateException("rejected");
        }
        if (state.revision() != revision) throw new IllegalStateException("stale");
        var text = state.text().substring(0, start) + inserted + state.text().substring(end);
        state =
                new ProjectDocuments.Document(
                        "test", "test.txt", "text", null, revision + 1, text, true, true);
        listener.run();
        return state;
    }

    @Override
    public ProjectDocuments.SaveResult save(int revision, BooleanSupplier cancelled) {
        return new ProjectDocuments.SaveResult(ProjectDocuments.SaveStatus.UNSUPPORTED, "");
    }

    @Override
    public boolean close(int revision, boolean discard) {
        return true;
    }
}
