package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Finds authored bank selections even when a behaviour schema is temporarily unavailable. */
public final class ArenaBankReferences {
    private ArenaBankReferences() {}

    public static List<String> find(Path project, String uuid, Set<String> addresses) {
        var uses = new TreeSet<String>();
        for (String folder : List.of("scenes", "prefabs")) {
            try (var files = Files.newDirectoryStream(project.resolve(folder), "*.json")) {
                for (var file : files) {
                    if (file.getFileName().toString().startsWith(".")
                            || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                    var document = ProjectSceneFiles.readDocument(file);
                    var location = folder + "/" + file.getFileName();
                    for (var bank : document.path("banks")) {
                        if (addresses.contains(bank.path("asset").asText(""))
                                || uuid != null
                                        && uuid.equalsIgnoreCase(
                                                bank.path("bank_uuid").textValue()))
                            uses.add(location + " / slot " + bank.path("slot").asText());
                    }
                    if (uuid != null) objects(document.path("gameObjects"), location, uuid, uses);
                }
            } catch (NoSuchFileException absent) {
                if (Files.exists(project.resolve(folder))) throw new UncheckedIOException(absent);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        return List.copyOf(uses);
    }

    private static void objects(JsonNode objects, String parent, String uuid, Set<String> uses) {
        for (var object : objects) {
            var path = parent + " / " + object.path("name").asText(object.path("id").asText());
            fields(object.path("behaviourProperties"), path, uuid, uses);
            for (var node : object.path("fieldOverrides").properties())
                fields(node.getValue(), path + " / " + node.getKey(), uuid, uses);
            for (var node : object.path("addedBehaviours").properties())
                fields(
                        node.getValue().path("behaviourProperties"),
                        path + " / " + node.getKey(),
                        uuid,
                        uses);
            objects(object.path("children"), path, uuid, uses);
        }
    }

    private static void fields(JsonNode properties, String path, String uuid, Set<String> uses) {
        for (var behaviour : properties.properties()) {
            for (var field : behaviour.getValue().properties()) {
                var value = field.getValue();
                if (value.has("member") && uuid.equalsIgnoreCase(value.path("bank").textValue()))
                    uses.add(path + " / " + behaviour.getKey() + "." + field.getKey());
            }
        }
    }
}
