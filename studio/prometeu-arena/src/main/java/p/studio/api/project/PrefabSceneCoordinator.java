package p.studio.api.project;

import java.util.function.Supplier;

/** Coordinates prefab operations that read or update Scene documents. */
public interface PrefabSceneCoordinator {
    <T> T execute(Supplier<T> operation);
}
