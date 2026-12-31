package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.core.project.ProjectPrefabFiles;
import p.studio.core.project.ProjectSceneFiles;

class BeaconBehaviourRefreshTest {
    @TempDir Path project;

    @Test
    void changedBehaviourUsesCurrentSchemaWithoutRewritingPrefab() throws Exception {
        var source = Path.of("../test-projects/beacon-workshop").toRealPath();
        for (var name : List.of("prometeu.json", "src", "assets", "scenes", "prefabs")) {
            try (var paths = Files.walk(source.resolve(name))) {
                for (var path : paths.toList()) {
                    var target = project.resolve(source.relativize(path));
                    if (Files.isDirectory(path)) Files.createDirectories(target);
                    else Files.copy(path, target);
                }
            }
        }
        var actors = project.resolve("src/game/actors.pbs");
        var original = Files.readString(actors);
        var field = "[BehaviourRef(target=\"SpriteRenderer\")] renderer: int;";
        int start = original.indexOf("rom BeaconActorDef");
        assertTrue(start >= 0);
        int index = original.indexOf(field, start);
        assertTrue(index >= 0);
        int end = index + field.length();
        var added =
                original.substring(0, end)
                        + "\n    [BehaviourRef(target=\"SpriteRenderer\")] renderer2: int;"
                        + original.substring(end);
        Files.writeString(actors, added);
        var path = project.resolve("prefabs/c2c2e891-47d7-4926-b46f-7ae5d467d1d1.json");
        var json = new ObjectMapper();
        var data = json.readTree(path.toFile());
        ((ObjectNode) data.at("/gameObjects/0/behaviourProperties/BeaconActor"))
                .put("renderer2", "terminal");
        json.writeValue(path.toFile(), data);
        var serialized = Files.readString(path);
        var provider = ArenaBehaviourProvider.forLanguage("pbs");
        var library = new ProjectPrefabFiles(project, provider);
        var prefab = library.open(library.list().getFirst());
        var scene =
                ProjectSceneFiles.list(project, provider).stream()
                        .filter(s -> s.name().equals("Beacon Workshop"))
                        .findFirst()
                        .orElseThrow();
        var extra = new PropertyKey("BeaconActor", "renderer2");
        assertTrue(prefab.load().getFirst().references().containsKey(extra));
        assertTrue(
                scene.load().stream()
                        .filter(o -> o.id().equals("beacon1"))
                        .findFirst()
                        .orElseThrow()
                        .references()
                        .containsKey(extra));
        Files.writeString(actors, original);
        assertFalse(prefab.load().getFirst().references().containsKey(extra));
        assertFalse(
                scene.load().stream()
                        .filter(o -> o.id().equals("beacon1"))
                        .findFirst()
                        .orElseThrow()
                        .references()
                        .containsKey(extra));
        assertEquals(serialized, Files.readString(path));
        Files.writeString(
                actors, original.substring(0, index) + "renderer: int;" + original.substring(end));
        var sourceObject = prefab.load().getFirst();
        var instance =
                scene.load().stream()
                        .filter(o -> o.id().equals("beacon1"))
                        .findFirst()
                        .orElseThrow();
        var renderer = new PropertyKey("BeaconActor", "renderer");
        assertTrue(sourceObject.issues().stream().anyMatch(i -> i.key().equals(renderer)));
        assertTrue(instance.issues().stream().anyMatch(i -> i.key().equals(renderer)));
        assertEquals(serialized, Files.readString(path));
    }
}
