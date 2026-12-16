package p.studio.api.project;

import p.studio.api.project.EditorScene.Prefab;

import java.util.List;

/** Project prefabs available independently of the Arena catalogue. */
public interface ProjectPrefabLibrary {
    List<Prefab> list();

    GameObjectDocument open(Prefab prefab);

    Prefab create(String name);

    /** Delete an unreferenced prefab, or return the names of the Arenas referencing it. */
    List<String> remove(Prefab prefab);
}
