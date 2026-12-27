package p.studio.api.project;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Transform;

/** GameObject operations shared by Arena and prefab source inspectors. */
public interface GameObjectDocument {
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
