package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.PbsFrontendProvider;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsCapturedArenaBehavioursTest {
    @Test
    void authoredSceneUsesCapturedCoreAndUnsavedProjectDefaults(@TempDir Path root)
            throws Exception {
        Files.writeString(root.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(root.resolve("scenes")).resolve("Lab.json"),
                "{\"gameObjects\":[{\"id\":\"root\",\"name\":\"Root\",\"behaviours\":[\"Core\",\"Local\"]}]}");
        var source = root.resolve("main.pbs");
        Files.writeString(source, behaviour("Local", 1));
        var definition =
                new Addressable(
                        "assets.scenes.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var surface = new FESurfaceContext(ReadOnlyList.from(definition));
        var provider = new PbsFrontendProvider();
        var first =
                provider.projectAuthoredRom(
                        root,
                        surface,
                        List.of(
                                document(
                                        root.resolve("core.pbs"),
                                        behaviour("Core", 2),
                                        "CORE",
                                        "core"),
                                document(source, behaviour("Local", 9), "PROJECT", "game")));
        var second =
                provider.projectAuthoredRom(
                        root,
                        surface,
                        List.of(
                                document(
                                        root.resolve("core.pbs"),
                                        behaviour("Core", 7),
                                        "CORE",
                                        "core"),
                                document(source, behaviour("Local", 9), "PROJECT", "game")));
        assertEquals(
                2,
                first.assets().stream()
                        .filter(a -> "CoreDef".equals(a.romModel()))
                        .findFirst()
                        .orElseThrow()
                        .romValues()
                        .get("value"));
        assertEquals(
                7,
                second.assets().stream()
                        .filter(a -> "CoreDef".equals(a.romModel()))
                        .findFirst()
                        .orElseThrow()
                        .romValues()
                        .get("value"));
        assertEquals(
                9,
                second.assets().stream()
                        .filter(a -> "LocalDef".equals(a.romModel()))
                        .findFirst()
                        .orElseThrow()
                        .romValues()
                        .get("value"));
    }

    @Test
    void coreAndUnsavedProjectSourcesUseCapturedContent(@TempDir Path root) throws Exception {
        var source = root.resolve("main.pbs");
        Files.writeString(source, behaviour("Local", 1));
        var provider = new PbsArenaBehaviours();
        var first =
                provider.discoverCaptured(
                        List.of(
                                document(
                                        root.resolve("core.pbs"),
                                        behaviour("Core", 2),
                                        "CORE",
                                        "core"),
                                document(source, behaviour("Local", 9), "PROJECT", "game")));
        var second =
                provider.discoverCaptured(
                        List.of(
                                document(
                                        root.resolve("core.pbs"),
                                        behaviour("Core", 7),
                                        "CORE",
                                        "core"),
                                document(source, behaviour("Local", 9), "PROJECT", "game")));
        assertEquals(2, first.get("Core").fields().get("value").defaultValue());
        assertEquals(7, second.get("Core").fields().get("value").defaultValue());
        assertEquals(9, second.get("Local").fields().get("value").defaultValue());
    }

    private static String behaviour(String name, int value) {
        return "[Behaviour(name=\""
                + name
                + "\")] rom "
                + name
                + "Def { [Field(initial="
                + value
                + ")] value: int; }";
    }

    private static FrontendSourceDocument document(
            Path path, String text, String origin, String project) {
        return new FrontendSourceDocument(
                path,
                text,
                origin,
                path.getFileName().toString(),
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                project,
                List.of(),
                FrontendSourceRole.SOURCE);
    }
}
