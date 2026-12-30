package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene.Prefab;
import p.studio.api.project.GameObjectDocument;
import p.studio.api.project.ProjectPrefabLibrary;

/** Project catalogue, independent of which Arenas are loaded in the Studio. */
public final class ProjectPrefabFiles implements ProjectPrefabLibrary {
    private final Path project;
    private final ProjectPrefabs library;
    private final BehaviourSchemas.Source schemaSource;
    private final p.studio.api.project.PrefabSceneCoordinator coordinator;

    public ProjectPrefabFiles(Path project) {
        this(project, BehaviourSchemas.MANIFEST_LANGUAGE);
    }

    public ProjectPrefabFiles(Path project, ArenaBehaviourProvider provider) {
        this(project, BehaviourSchemas.forProvider(provider));
    }

    private ProjectPrefabFiles(Path project, BehaviourSchemas.Source schemaSource) {
        this(project, schemaSource, null);
    }

    public ProjectPrefabFiles(
            Path project,
            ArenaBehaviourProvider provider,
            p.studio.api.project.PrefabSceneCoordinator coordinator) {
        this(project, BehaviourSchemas.forProvider(provider), coordinator);
    }

    private ProjectPrefabFiles(
            Path project,
            BehaviourSchemas.Source schemaSource,
            p.studio.api.project.PrefabSceneCoordinator coordinator) {
        this.schemaSource = schemaSource;
        this.project = project;
        this.library = new ProjectPrefabs(project.resolve("prefabs"));
        this.coordinator = coordinator;
    }

    @Override
    public List<Prefab> list() {
        return library.list();
    }

    @Override
    public GameObjectDocument open(Prefab prefab) {
        var path = library.path(prefab.id());
        ProjectPrefabs.descriptor(prefab.id(), ProjectSceneFiles.readDocument(path));
        return new ProjectSceneFiles.SceneFile(path, schemaSource, null, coordinator);
    }

    @Override
    public Prefab create(String name) {
        synchronized (ProjectSceneFiles.class) {
            var root =
                    ProjectSceneFiles.JSON
                            .createObjectNode()
                            .put("id", UUID.randomUUID().toString());
            var schemas = new BehaviourSchemas(project, ProjectSceneFiles.JSON, schemaSource);
            return library.create(name, root, schemas);
        }
    }

    /** Return the referencing Arenas, or delete an unreferenced prefab and return an empty list. */
    @Override
    public List<String> remove(Prefab prefab) {
        if (coordinator != null) return coordinator.execute(() -> removeUncoordinated(prefab));
        return removeUncoordinated(prefab);
    }

    private List<String> removeUncoordinated(Prefab prefab) {
        synchronized (ProjectSceneFiles.class) {
            var references = new ArrayList<String>();
            var id = prefab.id().toString();
            for (var arena : ProjectSceneFiles.list(project)) {
                var document =
                        ProjectSceneFiles.readDocument(
                                project.resolve("scenes").resolve(arena.name() + ".json"));
                if (references(document.path("gameObjects"), id)) references.add(arena.name());
            }
            if (references.isEmpty()) {
                var path = library.path(prefab.id());
                ProjectSceneFiles.readDocument(path);
                try {
                    Files.delete(path);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
            return List.copyOf(references);
        }
    }

    private static boolean references(JsonNode objects, String id) {
        for (var object : objects) {
            if (id.equalsIgnoreCase(object.path("prefab").textValue())
                    || references(object.path("children"), id)) return true;
        }
        return false;
    }
}
