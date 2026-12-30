package p.studio.api.project;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Transform;

/** GameObject operations shared by Arena and prefab source inspectors. */
public interface GameObjectDocument {
    /** Session-backed documents may provide a shared history for all their consumers. */
    default DocumentHistory history() {
        return new DocumentHistory(this);
    }

    /** A saved authoring document cannot be interpreted as a GameObject document. */
    final class InvalidDocument extends IllegalArgumentException {
        public InvalidDocument(String message, Throwable cause) {
            super(message, cause);
        }

        public InvalidDocument(String message) {
            super(message);
        }
    }

    /** Exact authoring bytes and the resolved prefab/schema state at the time of capture. */
    record Revision(String contents, List<GameObject> resolved) {
        public Revision {
            resolved = List.copyOf(resolved);
        }
    }

    record RecordedChange(
            Revision before,
            Revision after,
            Map<String, String> beforeScenes,
            Map<String, String> afterScenes) {
        public RecordedChange(Revision before, Revision after) {
            this(before, after, Map.of(), Map.of());
        }

        public RecordedChange {
            beforeScenes = Map.copyOf(beforeScenes);
            afterScenes = Map.copyOf(afterScenes);
        }
    }

    /** A local operation failed after a revision could be observed. */
    final class InterruptedChange extends RuntimeException {
        private final RecordedChange change;

        public InterruptedChange(RecordedChange change, RuntimeException cause) {
            super(cause.getMessage(), cause);
            this.change = change;
        }

        public RecordedChange change() {
            return change;
        }
    }

    /** Confirm that a captured revision remains the current document state. */
    default boolean isCurrentRevision(Revision revision) {
        return false;
    }

    default RecordedChange recordChange(Supplier<List<GameObject>> operation) {
        throw new UnsupportedOperationException();
    }

    default void restoreRevision(Revision expected, Revision target) {
        throw new UnsupportedOperationException();
    }

    default void restoreChange(RecordedChange change, boolean undo) {
        restoreRevision(
                undo ? change.after() : change.before(), undo ? change.before() : change.after());
    }

    record BankOption(UUID id, String address, String family, List<MemberOption> members) {
        @Override
        public String toString() {
            return address;
        }
    }

    record MemberOption(String route, String id, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    default List<BankOption> bankOptions() {
        return List.of();
    }

    List<GameObject> load();

    /** Add an authored object under the selected parent. */
    default List<GameObject> add(String parentId, String id, String name) {
        throw new UnsupportedOperationException();
    }

    /** Remove an authored object and its descendants. */
    default List<GameObject> remove(String id) {
        throw new UnsupportedOperationException();
    }

    /** One position update with the inspected object used for optimistic concurrency. */
    record PositionAncestor(
            String id,
            Transform transform,
            EditorScene.PrefabLink prefab,
            EditorScene.PositionInheritance positionInheritance) {
        public PositionAncestor(GameObject object) {
            this(object.id(), object.transform(), object.prefab(), object.positionInheritance());
        }
    }

    record PositionChange(
            GameObject previous,
            Transform position,
            boolean resetOverride,
            List<PositionAncestor> ancestors) {
        public PositionChange(GameObject previous, Transform position, boolean resetOverride) {
            this(previous, position, resetOverride, null);
        }

        public PositionChange {
            if (ancestors != null) ancestors = List.copyOf(ancestors);
        }
    }

    /** Apply all position changes to one document as a single transaction. */
    default List<GameObject> movePositions(List<PositionChange> changes) {
        throw new UnsupportedOperationException();
    }

    Map<String, ArenaBehaviourProvider.Schema> behaviourCatalog();

    /** Replace a saved incompatible field, or reset an instance override to its source. */
    default List<GameObject> repairField(
            GameObject previous,
            EditorScene.FieldIssue issue,
            String replacementJson,
            boolean reset) {
        throw new UnsupportedOperationException();
    }

    List<GameObject> attach(String objectId, String behaviour);

    List<GameObject> detach(String objectId, String behaviour);

    /**
     * Moves an attachment within its authored list, using the inspected object's order as a
     * concurrency check.
     */
    default List<GameObject> moveBehaviour(GameObject previous, String behaviour, int offset) {
        throw new UnsupportedOperationException();
    }

    List<GameObject> setInheritedBehaviourRemoved(
            GameObject instance, String behaviour, boolean removed);

    List<GameObject> edit(
            GameObject previous,
            String name,
            Transform transform,
            Map<PropertyKey, Integer> changes,
            Set<PropertyKey> resets);

    default List<GameObject> edit(
            GameObject previous,
            String name,
            Transform transform,
            Map<PropertyKey, Integer> changes,
            Map<PropertyKey, BehaviourReferenceTarget> references,
            Set<PropertyKey> resets) {
        if (!references.isEmpty()) throw new UnsupportedOperationException();
        return edit(previous, name, transform, changes, resets);
    }

    default List<GameObject> edit(
            GameObject previous,
            String name,
            Transform transform,
            Map<PropertyKey, Integer> changes,
            Map<PropertyKey, BehaviourReferenceTarget> references,
            Map<PropertyKey, EditorScene.Vector2> vectors,
            Set<PropertyKey> resets) {
        if (!vectors.isEmpty()) throw new UnsupportedOperationException();
        return edit(previous, name, transform, changes, references, resets);
    }
}
