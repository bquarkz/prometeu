package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** In-memory examples for the gallery's Code workspace. */
final class CodePreviewData {
    private CodePreviewData() {}

    static List<CodeDocuments.Document> documents() {
        var documents = new ArrayList<CodeDocuments.Document>();
        documents.add(
                new CodeDocuments.Document(
                        "player",
                        "src/player/main.pbs",
                        "Firefly",
                        "PBS",
                        """
                        // Advance the player animation on a fixed tick.
                        declare const FRAME_COUNT: int = 6;
                        declare const TICKS_PER_FRAME: int = 4;

                        declare struct Player(pub mut frame: int, mut ticks: int) {
                            fn advance() -> void {
                                this.ticks += 1;
                                if this.ticks == TICKS_PER_FRAME {
                                    this.ticks = 0;
                                    this.frame = (this.frame + 1) % FRAME_COUNT;
                                }
                            }
                        }
                        """
                                + IntStream.rangeClosed(1, 120)
                                        .mapToObj(
                                                line -> "// Player animation frame " + line + "\n")
                                        .collect(Collectors.joining()),
                        false));
        documents.add(
                new CodeDocuments.Document(
                        "map",
                        "src/maps/main.pbs",
                        "Firefly",
                        "PBS",
                        """
                        // Bounds for the first map.
                        declare const WORLD_WIDTH: int = 320;
                        declare const WORLD_HEIGHT: int = 180;

                        fn contains(x: int, y: int) -> bool {
                            return x >= 0 && x < WORLD_WIDTH && y >= 0 && y < WORLD_HEIGHT;
                        }
                        """,
                        false));
        documents.add(
                new CodeDocuments.Document(
                        "console",
                        "core/console.pbs",
                        "PBS SDK",
                        "PBS",
                        """
                        // Console colors exposed to the preview project.
                        declare const CONSOLE_BACKGROUND: int = 0;
                        declare const CONSOLE_TEXT: int = 1;
                        """,
                        true));
        for (String name :
                List.of(
                        "movement",
                        "camera",
                        "input",
                        "enemies",
                        "inventory",
                        "messages",
                        "weather",
                        "lighting",
                        "particles")) {
            documents.add(
                    new CodeDocuments.Document(
                            name,
                            "src/systems/" + name + ".pbs",
                            "Firefly",
                            "PBS",
                            "// Firefly · " + name + "\ndeclare const INITIAL_VALUE: int = 0;\n",
                            false));
        }
        documents.add(
                new CodeDocuments.Document(
                        "support",
                        "test/support/clock_fixture.pbs",
                        "Firefly",
                        "PBS",
                        """
                        declare const TEST_TICKS: int = 12;
                        """,
                        false));
        documents.add(
                new CodeDocuments.Document(
                        "barrel", "src/mod.barrel", "Firefly", "PBS", "player;\n", false));
        documents.add(
                new CodeDocuments.Document(
                        "palette",
                        "src/palette.pbs",
                        "Palette",
                        "PBS",
                        """
                        declare const SUNSET: int = 7;
                        """,
                        true));
        return List.copyOf(documents);
    }

    static List<CodeSources.Item> sources(
            AppearanceContext appearance, List<CodeDocuments.Document> documents) {
        var player = document(documents, "player");
        var project =
                branch(
                        "project",
                        "code.preview.project",
                        List.of(
                                branch(
                                        "player-folder",
                                        "code.preview.playerFolder",
                                        List.of(source(player))),
                                branch(
                                        "maps-folder",
                                        "code.preview.mapsFolder",
                                        List.of(source(document(documents, "map")))),
                                branch(
                                        "systems-folder",
                                        "code.preview.systemsFolder",
                                        documents.stream()
                                                .filter(doc ->
                                                        doc.path().startsWith("src/systems/"))
                                                .map(CodePreviewData::source)
                                                .toList()),
                                source(document(documents, "barrel"))));
        var test =
                branch(
                        "test",
                        "code.preview.test",
                        List.of(
                                new CodeSources.Item(
                                        "player-test",
                                        player.name(),
                                        null,
                                        "test/targets/shared/player/main.pbs",
                                        player.origin(),
                                        false,
                                        null,
                                        player,
                                        List.of()),
                                source(document(documents, "support")),
                                new CodeSources.Item(
                                        "test-bindings",
                                        null,
                                        "code.preview.bindings",
                                        "test/support/generated/fixture_bindings.pbs",
                                        "Firefly",
                                        false,
                                        appearance.text("code.preview.missingBindings"),
                                        null,
                                        List.of())));
        return List.of(
                project,
                test,
                branch(
                        "libraries",
                        "code.dependencies",
                        List.of(source(document(documents, "palette")))),
                branch("sdk", "code.preview.sdk", List.of(source(document(documents, "console")))));
    }

    static List<CodeDependencies.Entry> dependencies(
            AppearanceContext appearance, List<CodeDocuments.Document> documents) {
        return List.of(
                new CodeDependencies.Entry(
                        "lantern",
                        "Lantern FX",
                        CodeDependencies.Kind.DIRECT,
                        "lantern-fx @ 2.4.0",
                        "Projects/Lantern FX",
                        appearance.text("code.preview.generation", "2.4.0", 18),
                        List.of("Firefly"),
                        appearance.text("code.preview.lanternDetail"),
                        null),
                new CodeDependencies.Entry(
                        "palette",
                        "Palette",
                        CodeDependencies.Kind.TRANSITIVE,
                        "palette @ 1.8.2",
                        "Projects/Libraries/Palette",
                        appearance.text("code.preview.generation", "1.8.2", 18),
                        List.of("Firefly → Lantern FX → Palette"),
                        appearance.text("code.preview.paletteDetail"),
                        document(documents, "palette")),
                new CodeDependencies.Entry(
                        "sdk",
                        "PBS SDK",
                        CodeDependencies.Kind.SDK,
                        "PBS SDK @ 1",
                        "",
                        appearance.text("code.preview.generation", "SDK 1", 18),
                        List.of("Firefly", "Firefly → Lantern FX → Palette → PBS SDK"),
                        appearance.text("code.preview.sdkDetail"),
                        null));
    }

    private static CodeSources.Item branch(
            String id, String labelKey, List<CodeSources.Item> children) {
        return new CodeSources.Item(id, null, labelKey, null, null, false, null, null, children);
    }

    private static CodeSources.Item source(CodeDocuments.Document document) {
        return new CodeSources.Item(
                document.id(),
                document.name(),
                null,
                document.path(),
                document.origin(),
                document.readOnly(),
                null,
                document,
                List.of());
    }

    private static CodeDocuments.Document document(
            List<CodeDocuments.Document> documents, String id) {
        return documents.stream()
                .filter(document -> document.id().equals(id))
                .findFirst()
                .orElseThrow();
    }
}
