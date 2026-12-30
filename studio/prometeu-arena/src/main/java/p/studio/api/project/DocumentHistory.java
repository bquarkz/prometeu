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

    /** Record an already-applied change only while its exact resulting revision is current. */
    public synchronized boolean confirmApplied(GameObjectDocument.RecordedChange change) {
        if (change.before().equals(change.after())
                || !change.beforeScenes().isEmpty()
                || !change.afterScenes().isEmpty()
                || !document.isCurrentRevision(change.after())) return false;
        undo.push(change);
        redo.clear();
        return true;
    }

    /** Check whether the next undo or redo has, or has not, reached its target revision. */
    public synchronized boolean matchesPending(boolean redoOperation, boolean applied) {
        var source = redoOperation ? redo : undo;
        if (source.isEmpty()) return false;
        var change = source.peek();
        if (!change.beforeScenes().isEmpty() || !change.afterScenes().isEmpty()) return false;
        var revision = redoOperation == applied ? change.after() : change.before();
        return document.isCurrentRevision(revision);
    }

    /** Complete the history bookkeeping for a restore that is already proven applied. */
    public synchronized boolean confirmPending(boolean redoOperation) {
        if (!matchesPending(redoOperation, true)) return false;
        if (redoOperation) undo.push(redo.pop());
        else redo.push(undo.pop());
        return true;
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
        document.restoreChange(change, true);
        undo.pop();
        redo.push(change);
    }

    public synchronized void redo() {
        if (redo.isEmpty()) return;
        var change = redo.peek();
        document.restoreChange(change, false);
        redo.pop();
        undo.push(change);
    }
}
