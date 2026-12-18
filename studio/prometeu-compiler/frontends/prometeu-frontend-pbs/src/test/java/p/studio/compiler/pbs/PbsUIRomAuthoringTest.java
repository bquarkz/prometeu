package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.EditorScene;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.utilities.structures.ReadOnlyList;

class PbsUIRomAuthoringTest {
    @TempDir Path project;

    @Test
    void projectsOrderedIndependentAttachmentsAndTypedUiReference() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("ui.pbs"),
                """
                [BehaviourUI(name="Status")] rom StatusDef {
                    [Field(initial=4)] value: int;
                    [BehaviourRef(target="Status", allowMissing=true)] peer: int;
                }
                """);
        var scene = ProjectSceneFiles.create(project, "Lab");
        var point = EditorScene.UIPoint.TOP_LEFT;
        var first =
                new EditorScene.BehaviourUI(
                        "first",
                        "Status",
                        null,
                        Map.of("value", 7),
                        Map.of("peer", new EditorScene.BehaviourReferenceTarget("child")));
        var second =
                new EditorScene.BehaviourUI("second", "Status", null, Map.of("value", 9), Map.of());
        var child =
                new EditorScene.GameObjectUI(
                        "child",
                        "Child",
                        0,
                        0,
                        4,
                        4,
                        point,
                        point,
                        List.of(
                                new EditorScene.BehaviourUI(
                                        "third", "Status", null, Map.of(), Map.of())),
                        List.of());
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "root",
                                "Root",
                                0,
                                0,
                                8,
                                8,
                                point,
                                point,
                                List.of(first, second),
                                List.of(child))));
        var definition =
                new Addressable(
                        "assets.scenes.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var surface =
                new FESurfaceContext(ReadOnlyList.from(definition), ReadOnlyList.empty(), Map.of());
        var assets = new PbsArenaRomAuthoring(project, surface).project().assets().asList();
        var configs =
                assets.stream()
                        .filter(a -> "StatusDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList();
        assertEquals(
                List.of(
                        Map.of("value", 7, "peer", 1),
                        Map.of("value", 9, "peer", -1),
                        Map.of("value", 4, "peer", -1)),
                configs);
        var attachments =
                assets.stream()
                        .filter(a -> "BehaviourUIDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList();
        assertEquals(
                List.of("first", "second", "third"),
                attachments.stream().map(a -> a.get("id")).toList());
        assertTrue(attachments.stream().allMatch(a -> "Status".equals(a.get("kind"))));
        assertEquals(1, ((Map<?, ?>) attachments.getFirst().get("configs")).size());
        var components =
                assets.stream()
                        .filter(a -> "GameObjectUIDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList();
        assertEquals(2, ((List<?>) components.getFirst().get("behaviours")).size());
        assertEquals(0, components.get(1).get("parent"));
        var invalid =
                new EditorScene.BehaviourUI(
                        "first",
                        "Status",
                        null,
                        Map.of(),
                        Map.of("peer", new EditorScene.BehaviourReferenceTarget("missing")));
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "root",
                                "Root",
                                0,
                                0,
                                8,
                                8,
                                point,
                                point,
                                List.of(invalid),
                                List.of(child))));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PbsArenaRomAuthoring(project, surface).project());
        var ambiguousChild =
                new EditorScene.GameObjectUI(
                        "child",
                        "Child",
                        0,
                        0,
                        4,
                        4,
                        point,
                        point,
                        List.of(
                                new EditorScene.BehaviourUI(
                                        "third", "Status", null, Map.of(), Map.of()),
                                new EditorScene.BehaviourUI(
                                        "fourth", "Status", null, Map.of(), Map.of())),
                        List.of());
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "root",
                                "Root",
                                0,
                                0,
                                8,
                                8,
                                point,
                                point,
                                List.of(first),
                                List.of(ambiguousChild))));
        assertTrue(
                assertThrows(
                                IllegalArgumentException.class,
                                () -> new PbsArenaRomAuthoring(project, surface).project())
                        .getMessage()
                        .contains("Ambiguous behaviour reference"));
    }

    @Test
    void uiReferencesUseTheTargetDomainForPrefabOccurrences() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("actors.pbs"),
                """
                [Behaviour(name="Beacon")] rom BeaconDef {}
                [BehaviourUI(name="Indicator")] rom IndicatorDef {
                    [BehaviourRef(target="Beacon")] beacon: int;
                    [BehaviourRef(target="Indicator")] peer: int;
                    [BehaviourRef(target="Beacon", allowMissing=true)] optionalBeacon: int;
                }
                """);
        var scene = ProjectSceneFiles.create(project, "Lab");
        scene.add(null, "unrelated", "Unrelated");
        scene.add(null, "base", "Base");
        scene.attach("base", "Beacon");
        var prefab = scene.createPrefab("base", "Beacon prefab").getLast().prefab().asset();
        var copy = scene.instantiatePrefab(null, "copy", prefab).getLast();
        var point = EditorScene.UIPoint.TOP_LEFT;
        var attachment =
                new EditorScene.BehaviourUI(
                        "indicator",
                        "Indicator",
                        null,
                        Map.of(),
                        Map.of(
                                "beacon", new EditorScene.BehaviourReferenceTarget("copy"),
                                "peer", new EditorScene.BehaviourReferenceTarget("copy")));
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "copy",
                                "UI",
                                0,
                                0,
                                8,
                                8,
                                point,
                                point,
                                List.of(attachment),
                                List.of())));
        var definition =
                new Addressable(
                        "assets.scenes.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var surface =
                new FESurfaceContext(ReadOnlyList.from(definition), ReadOnlyList.empty(), Map.of());
        var assets = new PbsArenaRomAuthoring(project, surface).project().assets().asList();
        var config =
                assets.stream()
                        .filter(asset -> "IndicatorDef".equals(asset.romModel()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(Map.of("beacon", 2, "peer", 0, "optionalBeacon", -1), config.romValues());

        scene.setInheritedBehaviourRemoved(copy, "Beacon", true);
        var failure =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> new PbsArenaRomAuthoring(project, surface).project());
        assertTrue(failure.getMessage().contains("copy.Indicator.beacon"), failure::getMessage);
    }

    @Test
    void customUiBankReferenceLoadsAndResolvesItsMember() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("ui.pbs"),
                """
                [BehaviourUI(name="Status")] rom StatusDef { [Bank(type=Glyph, route=tile)] tile: TileRef; }
                """);
        var scene = ProjectSceneFiles.create(project, "Lab");
        var bankId = UUID.randomUUID();
        var attachment =
                new EditorScene.BehaviourUI(
                        "status",
                        "Status",
                        null,
                        Map.of(),
                        Map.of(
                                "tile",
                                EditorScene.BehaviourReferenceTarget.member(bankId, "heart")));
        var point = EditorScene.UIPoint.TOP_LEFT;
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "root",
                                "Root",
                                0,
                                0,
                                8,
                                8,
                                point,
                                point,
                                List.of(attachment),
                                List.of())));
        var definition =
                new Addressable(
                        "assets.scenes.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var bank =
                new Addressable(
                        "assets.graphics",
                        12,
                        null,
                        Map.of(),
                        Map.of(),
                        "glyph_bank",
                        true,
                        Map.of(),
                        Map.of("tile:heart", 5));
        var target =
                new FESurfaceContext.AssetTarget(12, true, null, bank.address(), bank.bankFamily());
        var surface =
                new FESurfaceContext(
                        ReadOnlyList.from(definition, bank),
                        ReadOnlyList.empty(),
                        Map.of(bankId.toString(), List.of(target)));
        var assets = new PbsArenaRomAuthoring(project, surface).project().assets().asList();
        assertEquals(
                List.of(Map.of("assetId", 12, "slot", 0, "family", "glyph_bank")),
                assets.stream()
                        .filter(a -> "SceneBankDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
        assertEquals(
                List.of(Map.of("slot", 0, "index", 5)),
                assets.stream()
                        .filter(a -> "TileRef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
    }
}
