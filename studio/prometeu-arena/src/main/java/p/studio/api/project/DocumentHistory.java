package p.studio.api.project;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

/** Session-local history for a single authoring document. */
public final class DocumentHistory {
    private final GameObjectDocument document;
    private final Deque<GameObjectDocument.RecordedChange> undo = new ArrayDeque<>();
    private final Deque<GameObjectDocument.RecordedChange> redo = new ArrayDeque<>();

    public DocumentHistory(GameObjectDocument document) {
        this.document = document;
    }

    public synchronized void execute(Supplier<List<EditorScene.GameObject>> operation) {
        var change = document.recordChange(operation);
        if (!change.before().equals(change.after())) {
            undo.push(change);
            redo.clear();
        }
    }

    public synchronized boolean canUndo() {
        return !undo.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redo.isEmpty();
    }

    public synchronized void clear() {
        undo.clear();
        redo.clear();
    }

    public synchronized void undo() {
        if (undo.isEmpty()) return;
        var change = undo.peek();
        document.restoreRevision(change.after(), change.before());
        undo.pop();
        redo.push(change);
    }

    public synchronized void redo() {
        if (redo.isEmpty()) return;
        var change = redo.peek();
        document.restoreRevision(change.before(), change.after());
        redo.pop();
        undo.push(change);
    }
}
