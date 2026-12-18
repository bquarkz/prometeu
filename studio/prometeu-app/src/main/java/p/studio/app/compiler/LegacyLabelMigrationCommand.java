package p.studio.app.compiler;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.LegacyLabelMigration;
import p.studio.api.project.ProjectDependencyRoots;

/** Explicit, two-stage migration of the legacy project label catalogue. */
public final class LegacyLabelMigrationCommand {
    private LegacyLabelMigrationCommand() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3)
            throw new IllegalArgumentException(
                    "Usage: preview <project> | stage <project> <choices.json> | finish <project> <choices.json>");
        var root = Path.of(args[1]).toRealPath();
        var mapper = new ObjectMapper();
        var manifest = mapper.readTree(root.resolve("prometeu.json").toFile());
        String projectName = manifest.path("name").asText();
        if (projectName.isBlank())
            throw new IllegalArgumentException("Project manifest must name the project");
        switch (args[0]) {
            case "preview" -> {
                if (args.length != 2)
                    throw new IllegalArgumentException("Preview does not accept a choices file");
                var provider =
                        ArenaBehaviourProvider.forLanguage(manifest.path("language").asText());
                var schemas =
                        provider.discover(
                                root,
                                manifest.path("stdlib").asInt(1),
                                manifest.path("target").asText("Game"),
                                ProjectDependencyRoots.forProject(root));
                System.out.println(
                        mapper.writerWithDefaultPrettyPrinter()
                                .writeValueAsString(
                                        LegacyLabelMigration.preview(root, projectName, schemas)));
            }
            case "stage", "finish" -> {
                if (args.length != 3)
                    throw new IllegalArgumentException("A reviewed choices JSON file is required");
                var choices =
                        List.of(
                                mapper.readValue(
                                        Path.of(args[2]).toFile(),
                                        LegacyLabelMigration.Choice[].class));
                if (choices.isEmpty()) throw new IllegalArgumentException("No choices supplied");
                if (args[0].equals("stage")) LegacyLabelMigration.stage(root, projectName, choices);
                else LegacyLabelMigration.finish(root, projectName, choices);
                System.out.println(args[0] + ": " + choices.size() + " entries");
            }
            default -> throw new IllegalArgumentException("Unknown migration action " + args[0]);
        }
    }
}
