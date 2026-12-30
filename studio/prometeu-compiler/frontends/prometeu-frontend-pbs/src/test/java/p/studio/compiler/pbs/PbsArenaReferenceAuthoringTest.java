package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.localization.ModuleResources;
import p.studio.api.localization.ModuleResources.ResourceId;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.BehaviourUI;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.GameObjectUI;
import p.studio.api.project.EditorScene.GlyphUI;
import p.studio.api.project.EditorScene.Placement;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.EditorScene.Vector2;
import p.studio.api.project.GameObjectDocument.PositionChange;
import p.studio.api.project.LegacyLabelMigration;
import p.studio.api.project.LegacyLabelMigration.Choice;
import p.studio.api.project.SceneTilemap;
import p.studio.compiler.PbsFrontendProvider;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.ast.PbsAst.FunctionDecl;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.utilities.structures.ReadOnlyList;

class PbsArenaReferenceAuthoringTest {
    private static final PropertyKey PEER = new PropertyKey("Reader", "peerObject");
    private static final PropertyKey OPTIONAL = new PropertyKey("Reader", "optionalPeer");
    private static final String SCHEMAS =
            """
            [Behaviour(name="Reader")]
            rom ReaderDef {
                [Field(name="peerObject")]
                [BehaviourRef(target="Peer")]
                peer: int;
                [BehaviourRef(target="Peer", allowMissing=true)]
                optionalPeer: int;
            }
            [Behaviour(name="Peer")]
            rom PeerDef {}
            """;

    @TempDir Path project;

    @Test
    void authoredTilemapPublishesGlyphAndMapDependencies() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        var scene = ProjectSceneFiles.create(project, "Lab");
        var bankId = UUID.randomUUID();
        var cell = new SceneTilemap.Cell(-1, 2, "wall", "palette", true, false);
        var map =
                new SceneTilemap(
                        UUID.randomUUID(), "Map", bankId, 16, 3, 2, 0, 1, 1, List.of(cell));
        var second =
                new SceneTilemap(
                        UUID.randomUUID(), "Second", bankId, 16, 4, 0, 0, 1, 1, List.of(cell));
        scene.replaceTilemaps(List.of(), List.of(map, second));
        var definition =
                new Addressable(
                        "assets.arenas.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var glyph =
                new Addressable(
                        "assets.glyph.bank",
                        2,
                        null,
                        Map.of("tile_size", "16x16"),
                        Map.of(),
                        "glyph_bank",
                        true,
                        Map.of(),
                        Map.of("tile:wall", 0, "palette:palette", 0));
        var tmap =
                new Addressable(
                        "assets.generated.map",
                        3,
                        null,
                        Map.of(),
                        Map.of(),
                        "scene_bank",
                        true,
                        Map.of(),
                        Map.of());
        var tmap2 =
                new Addressable(
                        "assets.generated.second",
                        4,
                        null,
                        Map.of(),
                        Map.of(),
                        "scene_bank",
                        true,
                        Map.of(),
                        Map.of());
        var glyphTarget =
                new FESurfaceContext.AssetTarget(2, true, null, glyph.address(), "glyph_bank");
        var tmapTarget =
                new FESurfaceContext.AssetTarget(3, true, null, tmap.address(), "scene_bank");
        var tmap2Target =
                new FESurfaceContext.AssetTarget(4, true, null, tmap2.address(), "scene_bank");
        var surface =
                new FESurfaceContext(
                        ReadOnlyList.from(definition, glyph, tmap, tmap2),
                        ReadOnlyList.empty(),
                        Map.of(
                                bankId.toString(),
                                List.of(glyphTarget),
                                map.id().toString(),
                                List.of(tmapTarget),
                                second.id().toString(),
                                List.of(tmap2Target)));
        var assets = new PbsArenaRomAuthoring(surface, List.of(scene)).project().assets().asList();
        var frozen = Files.readString(project.resolve("scenes/Lab.json"));
        scene.replaceTilemaps(List.of(map, second), List.of());
        var capturedAssets =
                new PbsFrontendProvider()
                        .projectAuthoredRom(
                                project, surface, Map.of(Path.of("scenes/Lab.json"), frozen))
                        .assets()
                        .asList();
        assertEquals(
                assets.stream()
                        .filter(a -> "SceneTilemapDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList(),
                capturedAssets.stream()
                        .filter(a -> "SceneTilemapDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
        assertEquals(
                List.of(
                        Map.of("slot", 0, "layer", 3, "x", 16, "y", 32),
                        Map.of("slot", 1, "layer", 4, "x", -16, "y", 32)),
                assets.stream()
                        .filter(a -> "SceneTilemapDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
        assertEquals(
                Set.of("glyph_bank", "scene_bank"),
                assets.stream()
                        .filter(a -> "SceneBankDef".equals(a.romModel()))
                        .map(a -> (String) a.romValues().get("family"))
                        .collect(Collectors.toSet()));
        assertEquals(
                1,
                assets.stream()
                        .filter(a ->
                                "SceneBankDef".equals(a.romModel())
                                        && "glyph_bank".equals(a.romValues().get("family")))
                        .count());
    }

    @Test
    void publishesTilemapBindingsSeparatelyFromBanks() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        var id = UUID.randomUUID();
        Files.writeString(
                Files.createDirectory(project.resolve("scenes")).resolve("Lab.json"),
                "{\"gameObjects\":[],\"banks\":[{\"tilemap_uuid\":\""
                        + id
                        + "\",\"slot\":3}],\"tilemaps\":[{\"slot\":3,\"layer\":7,\"x\":-12,\"y\":17}]}");
        var scene =
                new Addressable(
                        "assets.arenas.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var tilemap =
                new Addressable(
                        "assets.map",
                        12,
                        null,
                        Map.of(),
                        Map.of(),
                        "scene_bank",
                        true,
                        Map.of(),
                        Map.of());
        var target =
                new FESurfaceContext.AssetTarget(12, true, null, tilemap.address(), "scene_bank");
        var surface =
                new FESurfaceContext(
                        ReadOnlyList.from(scene, tilemap),
                        ReadOnlyList.empty(),
                        Map.of(id.toString(), List.of(target)));
        var assets = new PbsArenaRomAuthoring(project, surface).project().assets().asList();
        assertEquals(
                List.of(Map.of("slot", 3, "layer", 7, "x", -12, "y", 17)),
                assets.stream()
                        .filter(a -> "SceneTilemapDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
        assertEquals(
                List.of(Map.of("assetId", 12, "slot", 3, "family", "scene_bank")),
                assets.stream()
                        .filter(a -> "SceneBankDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
    }

    @Test
    void rejectsTilemapBindingWithoutMatchingBankSlot() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("scenes")).resolve("Lab.json"),
                "{\"gameObjects\":[],\"tilemaps\":[{\"slot\":3,\"layer\":7,\"x\":0,\"y\":0}]}");
        var failure = assertThrows(IllegalArgumentException.class, this::projectArena);
        assertTrue(failure.getMessage().contains("requires one tilemap bank at slot 3"));
    }

    @Test
    void prefabChildPositionOverrideIsPublishedIntoTheSceneRom() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        var scene = ProjectSceneFiles.create(project, "Lab");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var instance = scene.createPrefab("root", "Rig").getFirst();
        var child = instance.children().getFirst();
        scene.movePositions(List.of(new PositionChange(child, new Transform(17, -4), false)));
        var assets = projectArena().assets().asList();
        var object =
                assets.stream()
                        .filter(asset -> "GameObjectDef".equals(asset.romModel()))
                        .filter(asset -> child.id().equals(asset.romValues().get("id")))
                        .findFirst()
                        .orElseThrow();
        var position = (FESurfaceContext.AssetTarget) object.romValues().get("localPosition");
        var vector =
                assets.stream()
                        .filter(asset -> asset.assetId() == position.assetId())
                        .findFirst()
                        .orElseThrow();
        assertEquals(Map.of("x", 17, "y", -4), vector.romValues());
    }

    @Test
    void incompatibleSavedBehaviourFieldBlocksPublicationUntilExplicitlyRepaired()
            throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("main.pbs"),
                "[Behaviour(name=\"Motor\")] rom MotorDef { [Field(initial=1)] power: int; }");
        Files.writeString(
                Files.createDirectory(project.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"a","name":"Robot","behaviours":["Motor"],
                  "behaviourProperties":{"Motor":{"power":"old"}}}]}
                """);
        var provider = new PbsArenaBehaviours();
        var scene = ProjectSceneFiles.list(project, provider).getFirst();
        var object = scene.load().getFirst();
        assertEquals(1, object.issues().size());
        var failure = assertThrows(IllegalArgumentException.class, this::projectArena);
        assertTrue(failure.getMessage().contains("Robot"));
        assertTrue(failure.getMessage().contains("Motor.power"));
        scene.repairField(object, object.issues().getFirst(), "4", false);
        assertDoesNotThrow(this::projectArena);
    }

    @Test
    void missingBehaviourDeclarationBlocksPublication() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"a","name":"Robot","behaviours":["Missing"]}]}
                """);
        var failure = assertThrows(IllegalArgumentException.class, this::projectArena);
        assertTrue(failure.getMessage().contains("Robot"));
        assertTrue(failure.getMessage().contains("Missing"));
    }

    @Test
    void uiBehaviourSchemasKeepTheirDomainAndRejectDuplicateNames() throws Exception {
        var src = Files.createDirectory(project.resolve("src"));
        var source = src.resolve("main.pbs");
        Files.writeString(
                source,
                "[BehaviourUI(name=\"Gauge\")] rom GaugeDef { [Field(initial=4)] value: int; }");
        var schemas = new PbsArenaBehaviours().discover(project, 1, "Game");
        assertEquals(ArenaBehaviourProvider.Domain.UI, schemas.get("Gauge").domain());
        assertEquals(4, schemas.get("Gauge").fields().get("value").defaultValue());
        assertEquals(ArenaBehaviourProvider.Domain.UI, schemas.get("GlyphUI").domain());
        Files.writeString(
                source,
                "[BehaviourUI(name=\"Gauge\")] rom GaugeDef {} [Behaviour(name=\"Gauge\")] rom ArenaGaugeDef {}");
        assertThrows(
                IllegalArgumentException.class,
                () -> new PbsArenaBehaviours().discover(project, 1, "Game"));
    }

    @Test
    void docCanDeclareStableCodeWithoutChangingOriginalMarkdown() {
        String source =
                "[Doc(code=\"guide.key\", markdown=\"\"\"Original help\"\"\")] fn help() -> int { return 1; }";
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        var function = (FunctionDecl) ast.topDecls().getFirst();
        assertEquals(
                "guide.key",
                PbsDocumentationTextBlockNormalizer.codeFromAttributes(function.attributes()));
        assertEquals(
                "Original help",
                PbsDocumentationTextBlockNormalizer.fromAttributes(function.attributes()));
        new PbsFrontendCompiler().compileFile(id, source, diagnostics, SourceKind.PROJECT);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.iterator().next().getMessage());
        var invalid = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(id, source.replace("guide.key", "   "), invalid, SourceKind.PROJECT);
        assertTrue(invalid.hasErrors());
    }

    @Test
    void behaviourSchemasKeepTheirDeclaringModule() throws Exception {
        Files.writeString(
                project.resolve("prometeu.json"), "{\"name\":\"example\",\"language\":\"pbs\"}");
        var src = Files.createDirectory(project.resolve("src"));
        Files.writeString(
                src.resolve("root.pbs"),
                """
                [Behaviour(name="Root")] rom RootDef {
                  [Label(code="amount", text="Amount")] amount: int;
                }
                """);
        var nested = Files.createDirectory(src.resolve("nested"));
        Files.writeString(
                nested.resolve("nested.pbs"),
                """
                [Behaviour(name="Nested")] rom NestedDef {
                  [Tip(code="amount.tip", text="Original tip")]
                  [Label(code="amount", text="Amount")] amount: int;
                }
                """);
        Files.writeString(
                Files.createDirectory(src.resolve("i18n")).resolve("pt.properties"),
                "amount=Raiz\n");
        Files.writeString(
                Files.createDirectory(nested.resolve("i18n")).resolve("pt.properties"),
                "amount=Aninhado\namount.tip=Dica base\n");
        Files.writeString(nested.resolve("i18n/pt-PT.properties"), "amount=Produtor\n");
        var complement =
                Files.createDirectories(project.resolve("i18n/complements/example/nested"));
        Files.writeString(
                complement.resolve("pt-BR.properties"),
                "amount=Regional\namount.tip=Dica regional\n");
        Files.writeString(complement.resolve("pt.properties"), "amount=Complemento\n");
        Files.writeString(complement.resolve("pt-PT.properties"), "amount=Consumidor\n");
        var schemas = new PbsArenaBehaviours().discover(project, 1, "Game");
        assertEquals("@example:", schemas.get("Root").module());
        assertEquals("@example:nested", schemas.get("Nested").module());
        assertEquals(
                "Raiz",
                schemas.get("Root")
                        .fields()
                        .get("amount")
                        .label(Locale.forLanguageTag("pt-BR"), "amount"));
        assertEquals(
                "Regional",
                schemas.get("Nested")
                        .fields()
                        .get("amount")
                        .label(Locale.forLanguageTag("pt-BR"), "amount"));
        assertEquals(
                "Aninhado",
                schemas.get("Nested")
                        .fields()
                        .get("amount")
                        .label(Locale.forLanguageTag("pt"), "amount"));
        assertEquals(
                "Produtor",
                schemas.get("Nested")
                        .fields()
                        .get("amount")
                        .label(Locale.forLanguageTag("pt-PT"), "amount"));
        assertEquals(
                "Dica regional",
                schemas.get("Nested").fields().get("amount").tip(Locale.forLanguageTag("pt-BR")));
        assertEquals(
                "Dica base",
                schemas.get("Nested").fields().get("amount").tip(Locale.forLanguageTag("pt-PT")));
        assertEquals(
                "Original tip", schemas.get("Nested").fields().get("amount").tip(Locale.ENGLISH));
    }

    @Test
    void normalizedLocaleCollisionsIdentifyBothCatalogs() throws Exception {
        var src = Files.createDirectory(project.resolve("src"));
        Files.writeString(src.resolve("root.pbs"), "[Behaviour(name=\"Root\")] rom RootDef {}");
        var i18n = Files.createDirectory(src.resolve("i18n"));
        var first = i18n.resolve("pt-BR.properties");
        var second = i18n.resolve("pt_BR.properties");
        Files.writeString(first, "amount=Um\n");
        Files.writeString(second, "amount=Dois\n");
        var failure =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> new PbsArenaBehaviours().discover(project, 1, "Game"));
        assertTrue(failure.getMessage().contains(first.toString()));
        assertTrue(failure.getMessage().contains(second.toString()));
    }

    @Test
    void dependencyModulesKeepSeparateCatalogs() throws Exception {
        var first = Files.createDirectories(project.resolve("first/src"));
        var second = Files.createDirectories(project.resolve("second/src"));
        Files.writeString(first.getParent().resolve("prometeu.json"), "{\"name\":\"first\"}");
        Files.writeString(second.getParent().resolve("prometeu.json"), "{\"name\":\"second\"}");
        Files.writeString(
                first.resolve("main.pbs"),
                "[Behaviour(name=\"First\")] rom FirstDef { [Label(code=\"same\")] value: int; }");
        Files.writeString(
                second.resolve("main.pbs"),
                "[Behaviour(name=\"Second\")] rom SecondDef { [Label(code=\"same\")] value: int; }");
        Files.writeString(
                Files.createDirectory(first.resolve("i18n")).resolve("pt.properties"),
                "same=Primeiro\n");
        Files.writeString(
                Files.createDirectory(second.resolve("i18n")).resolve("pt.properties"),
                "same=Segundo\n");
        var schemas =
                new PbsArenaBehaviours()
                        .discover(
                                project, 1, "Game", List.of(first.getParent(), second.getParent()));
        var pt = Locale.forLanguageTag("pt");
        assertEquals("@first:", schemas.get("First").module());
        assertEquals("Primeiro", schemas.get("First").fields().get("value").label(pt, "value"));
        assertEquals("Segundo", schemas.get("Second").fields().get("value").label(pt, "value"));
    }

    @Test
    void labelCannotConsumeMarkdownInSourceOrPackage() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"name\":\"lib\"}");
        var src = Files.createDirectory(project.resolve("src"));
        Files.writeString(
                src.resolve("main.pbs"),
                "[Behaviour(name=\"Item\")] rom ItemDef { [Label(code=\"label\")] value: int; }");
        var i18n = Files.createDirectory(src.resolve("i18n"));
        Files.writeString(i18n.resolve("pt.properties"), "label=@markdown:label.md\n");
        Files.writeString(i18n.resolve("label.md"), "# Documento\n");
        assertThrows(
                IllegalArgumentException.class,
                () -> new PbsArenaBehaviours().discover(project, 1, "Game"));
        var published = project.resolve("published");
        assertThrows(
                IllegalArgumentException.class,
                () -> PbsProjectPackage.publish(project, published));
        assertFalse(Files.exists(published));
    }

    @Test
    void packagedResourcesAreReadFromVersionedIndex() throws Exception {
        var source = Files.createDirectories(project.resolve("producer/src"));
        Files.writeString(source.getParent().resolve("prometeu.json"), "{\"name\":\"lib\"}");
        Files.writeString(
                source.resolve("main.pbs"),
                "[Behaviour(name=\"Library\")] rom LibraryDef { [Label(code=\"label\")] value: int; }");
        var i18n = Files.createDirectory(source.resolve("i18n"));
        Files.writeString(
                i18n.resolve("pt.properties"),
                "label=Primeira\nhelp=@markdown:help.md\nhelper.guide=@markdown:help.md\n");
        Files.writeString(i18n.resolve("help.md"), "# Ajuda\n");
        Files.writeString(
                Files.createDirectory(i18n.resolve("original")).resolve("guide.md"),
                "# Original guide\n");
        var version1 = project.resolve("version1");
        PbsProjectPackage.publish(source.getParent(), version1);
        var resources = new PbsAuthoringResources(project, List.of(version1), 1);
        var helper = new ResourceId("@lib:", "help", ModuleResources.Format.MARKDOWN);
        Files.writeString(project.resolve("prometeu.json"), "{\"name\":\"consumer\"}");
        assertEquals(
                "# Ajuda\n", resources.resolve(helper, Locale.forLanguageTag("pt"), "Original"));
        var standalone =
                resources.helpers().stream()
                        .filter(item ->
                                item.resource().module().equals("@lib:")
                                        && item.resource().key().equals("helper.guide"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("# Original guide\n", standalone.original());
        assertEquals(
                "# Ajuda\n",
                resources.resolve(
                        standalone.resource(), Locale.forLanguageTag("pt"), standalone.original()));
        assertEquals("Original", resources.resolve(helper, Locale.ENGLISH, "Original"));
        var complement = Files.createDirectories(project.resolve("i18n/complements/lib"));
        Files.writeString(complement.resolve("pt_BR.properties"), "help=@markdown:regional.md\n");
        Files.writeString(complement.resolve("regional.md"), "Ajuda regional");
        Files.writeString(complement.resolve("pt.properties"), "help=@markdown:base.md\n");
        Files.writeString(complement.resolve("base.md"), "Complemento base");
        assertEquals(
                "Ajuda regional",
                resources.resolve(helper, Locale.forLanguageTag("pt-BR"), "Original"));
        assertEquals(
                "# Ajuda\n", resources.resolve(helper, Locale.forLanguageTag("pt"), "Original"));
        var color = new ResourceId("@core:color", "color.rgb", ModuleResources.Format.MARKDOWN);
        assertTrue(
                resources
                        .resolve(color, Locale.forLanguageTag("pt-BR"), "Original")
                        .contains("vermelho"));
        Files.writeString(i18n.resolve("pt.properties"), "label=Segunda\n");
        var version2 = project.resolve("version2");
        PbsProjectPackage.publish(source.getParent(), version2);
        assertFalse(Files.exists(version1.resolve("src/i18n/pt.properties")));
        var provider = new PbsArenaBehaviours();
        var pt = Locale.forLanguageTag("pt");
        assertEquals(
                "Primeira",
                provider.discover(project, 1, "Game", List.of(version1))
                        .get("Library")
                        .fields()
                        .get("value")
                        .label(pt, "value"));
        assertEquals(
                "Segunda",
                provider.discover(project, 1, "Game", List.of(version2))
                        .get("Library")
                        .fields()
                        .get("value")
                        .label(pt, "value"));
        Files.writeString(i18n.resolve("pt.properties"), "help=@markdown:absent.md\n");
        assertThrows(
                IllegalArgumentException.class,
                () -> PbsProjectPackage.publish(source.getParent(), project.resolve("invalid")));
        assertFalse(Files.exists(project.resolve("invalid")));
    }

    @Test
    void publicationCombinesRootsAndKeepsProjectRootLegacySeparate() throws Exception {
        var producer = Files.createDirectory(project.resolve("multi"));
        Files.writeString(producer.resolve("prometeu.json"), "{\"name\":\"lib\"}");
        var first = Files.createDirectories(producer.resolve("one/lights"));
        var second = Files.createDirectories(producer.resolve("two/lights"));
        Files.writeString(
                first.resolve("first.pbs"),
                "[Behaviour(name=\"One\")] rom OneDef { [Label(code=\"one\")] value: int; }");
        Files.writeString(
                second.resolve("second.pbs"),
                "[Behaviour(name=\"Two\")] rom TwoDef { [Label(code=\"two\")] value: int; }");
        Files.writeString(
                Files.createDirectory(first.resolve("i18n")).resolve("pt.properties"), "one=Um\n");
        Files.writeString(
                Files.createDirectory(second.resolve("i18n")).resolve("pt.properties"),
                "two=Dois\n");
        var pkg = project.resolve("multi-package");
        var ambiguous =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                PbsProjectPackage.publish(
                                        producer,
                                        project.resolve("overlap-package"),
                                        List.of(Path.of("."), Path.of("one"))));
        assertTrue(ambiguous.getMessage().contains("Ambiguous source roots"));
        var sourceSchemas =
                new PbsArenaBehaviours()
                        .discover(
                                producer,
                                1,
                                "Game",
                                List.of(),
                                List.of(producer.resolve("one"), producer.resolve("two")));
        var sourceResources =
                new PbsAuthoringResources(
                        producer,
                        List.of(),
                        1,
                        Map.of(
                                producer,
                                List.of(producer.resolve("one"), producer.resolve("two"))));
        var oneResource = new ResourceId("@lib:lights", "one", ModuleResources.Format.TEXT);
        assertEquals(
                "Um",
                sourceResources.resolve(oneResource, Locale.forLanguageTag("pt"), "Original"));
        PbsProjectPackage.publish(producer, pkg, List.of(Path.of("one"), Path.of("two")));
        var schemas = new PbsArenaBehaviours().discover(project, 1, "Game", List.of(pkg));
        assertEquals(
                "Um",
                schemas.get("One")
                        .fields()
                        .get("value")
                        .label(Locale.forLanguageTag("pt"), "value"));
        assertEquals(
                "Dois",
                schemas.get("Two")
                        .fields()
                        .get("value")
                        .label(Locale.forLanguageTag("pt"), "value"));
        assertEquals(
                sourceSchemas.get("One").fields().get("value").labels(),
                schemas.get("One").fields().get("value").labels());
        assertEquals(
                sourceSchemas.get("Two").fields().get("value").labels(),
                schemas.get("Two").fields().get("value").labels());
        Files.writeString(second.resolve("i18n/pt.properties"), "one=Duplicado\n");
        var failure =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                PbsProjectPackage.publish(
                                        producer,
                                        project.resolve("duplicate-package"),
                                        List.of(Path.of("one"), Path.of("two"))));
        assertTrue(failure.getMessage().contains(first.toString()));
        assertTrue(failure.getMessage().contains(second.toString()));
        Files.writeString(second.resolve("i18n/bad!.properties"), "bad=value\n");
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PbsProjectPackage.publish(
                                producer,
                                project.resolve("invalid-locale-package"),
                                List.of(Path.of("two"))));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new PbsArenaBehaviours()
                                .discover(
                                        producer,
                                        1,
                                        "Game",
                                        List.of(),
                                        List.of(producer.resolve("one"), producer.resolve("two"))));

        var rootProject = Files.createDirectory(project.resolve("root-source"));
        Files.writeString(rootProject.resolve("prometeu.json"), "{\"name\":\"root\"}");
        Files.writeString(
                rootProject.resolve("main.pbs"),
                "[Behaviour(name=\"Root\")] rom RootDef { [Label(code=\"same\", text=\"Original\")] value: int; }");
        Files.writeString(
                Files.createDirectories(rootProject.resolve(".workspace/repos/external/src"))
                        .resolve("main.pbs"),
                "[Behaviour(name=\"Leak\")] rom LeakDef {}");
        Files.writeString(
                Files.createDirectory(rootProject.resolve("i18n")).resolve("pt.properties"),
                "same=Legado\n");
        var rootPackage = project.resolve("root-package");
        var rootSource =
                new PbsArenaBehaviours()
                        .discover(rootProject, 1, "Game", List.of(), List.of(rootProject))
                        .get("Root");
        assertFalse(
                new PbsArenaBehaviours()
                        .discover(rootProject, 1, "Game", List.of(), List.of(rootProject))
                        .containsKey("Leak"));
        PbsProjectPackage.publish(rootProject, rootPackage, List.of(Path.of(".")));
        var rootSchema =
                new PbsArenaBehaviours()
                        .discover(project, 1, "Game", List.of(rootPackage))
                        .get("Root");
        assertEquals(
                "Original",
                rootSchema.fields().get("value").label(Locale.forLanguageTag("pt"), "value"));
        assertEquals(
                "Original",
                rootSource.fields().get("value").label(Locale.forLanguageTag("pt"), "value"));
        assertEquals("same=Legado\n", Files.readString(rootProject.resolve("i18n/pt.properties")));
        var choice = new Choice("same", "pt", "@root:", false, "Legado", ".");
        LegacyLabelMigration.stage(rootProject, "root", List.of(choice));
        assertEquals(
                "Original",
                new PbsArenaBehaviours()
                        .discover(rootProject, 1, "Game", List.of(), List.of(rootProject))
                        .get("Root")
                        .fields()
                        .get("value")
                        .label(Locale.forLanguageTag("pt"), "value"));
        LegacyLabelMigration.finish(rootProject, "root", List.of(choice));
        assertEquals(
                "Legado",
                new PbsArenaBehaviours()
                        .discover(rootProject, 1, "Game", List.of(), List.of(rootProject))
                        .get("Root")
                        .fields()
                        .get("value")
                        .label(Locale.forLanguageTag("pt"), "value"));
        var migratedPackage = project.resolve("root-migrated-package");
        PbsProjectPackage.publish(rootProject, migratedPackage, List.of(Path.of(".")));
        assertEquals(
                "Legado",
                new PbsArenaBehaviours()
                        .discover(project, 1, "Game", List.of(migratedPackage))
                        .get("Root")
                        .fields()
                        .get("value")
                        .label(Locale.forLanguageTag("pt"), "value"));
    }

    @Test
    void prefabOccurrencesPreserveAndCompileTypedTargetsAfterReopenAndReorder() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("actors.pbs"), SCHEMAS);
        var arena = ProjectSceneFiles.create(project, "Lab");
        arena.add(null, "rig", "Rig");
        arena.add("rig", "peer", "Light");
        arena.add(null, "external", "Light");
        arena.attach("rig", "Reader");
        arena.attach("peer", "Peer");
        arena.attach("external", "Peer");
        var missing = assertThrows(IllegalArgumentException.class, this::projectArena);
        assertTrue(missing.getMessage().contains("rig.Reader.peerObject"), missing::getMessage);
        var rig = arena.load().getFirst();
        arena.edit(
                rig,
                rig.name(),
                rig.transform(),
                Map.of(),
                Map.of(
                        PEER,
                        new BehaviourReferenceTarget("peer"),
                        OPTIONAL,
                        new BehaviourReferenceTarget("external")),
                Set.of());

        var original = arena.createPrefab("rig", "Rig prefab").getFirst();
        var copy = arena.instantiatePrefab(null, "other", original.prefab().asset()).getLast();
        var copyPeer = copy.children().getFirst().id();
        assertNotEquals("peer", copyPeer);
        assertEquals("peer", target(original, PEER));
        assertEquals("external", target(original, OPTIONAL));
        assertEquals(copyPeer, target(copy, PEER));
        assertNull(target(copy, OPTIONAL));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        arena.edit(
                                copy,
                                copy.name(),
                                copy.transform(),
                                Map.of(),
                                Map.of(PEER, new BehaviourReferenceTarget("rig")),
                                Set.of()));
        var overridden =
                arena.edit(
                                copy,
                                copy.name(),
                                copy.transform(),
                                Map.of(),
                                Map.of(OPTIONAL, new BehaviourReferenceTarget("peer")),
                                Set.of())
                        .getLast();
        assertTrue(overridden.references().get(OPTIONAL).overridden());
        var cleared =
                arena.edit(
                                overridden,
                                copy.name(),
                                copy.transform(),
                                Map.of(),
                                Map.of(OPTIONAL, new BehaviourReferenceTarget(null)),
                                Set.of())
                        .getLast();
        assertTrue(cleared.references().get(OPTIONAL).overridden());
        assertNull(target(cleared, OPTIONAL));
        arena.edit(cleared, copy.name(), copy.transform(), Map.of(), Map.of(), Set.of(OPTIONAL));
        arena.move("other", "rig", Placement.BEFORE);
        var prefab = original.prefab().asset();
        var sourcePeer = arena.loadPrefab(prefab).children().getFirst();
        arena.editPrefab(prefab, sourcePeer, "Renamed Light", sourcePeer.transform(), Map.of());
        var reopened = ProjectSceneFiles.list(project).getFirst();
        var first = reopened.load().getFirst();
        assertEquals("other", first.id());
        assertEquals(copyPeer, target(first, PEER));
        assertEquals("Renamed Light", first.children().getFirst().name());
        assertFalse(first.references().get(OPTIONAL).overridden());

        var projected = projectArena();
        var configs =
                projected.assets().asList().stream()
                        .filter(asset -> "ReaderDef".equals(asset.romModel()))
                        .toList();
        assertEquals(Map.of("peerObject", 1, "optionalPeer", -1), configs.getFirst().romValues());
        assertEquals(Map.of("peerObject", 3, "optionalPeer", 4), configs.getLast().romValues());
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(0);
        var ast = PbsParser.parse(PbsLexer.lex(SCHEMAS, file, diagnostics), file, diagnostics);
        var records = PbsRomWriter.encode(ast, ReadOnlyList.empty(), projected, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.iterator().next().getMessage());
        var config =
                records.asList().stream()
                        .filter(record -> record.assetId() == configs.getFirst().assetId())
                        .findFirst()
                        .orElseThrow();
        var bytes = ByteBuffer.wrap(config.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, bytes.getInt());
        assertEquals(-1, bytes.getInt());

        var target = first.children().getFirst();
        reopened.setInheritedBehaviourRemoved(target, "Peer", true);
        var invalid = assertThrows(IllegalArgumentException.class, this::projectArena);
        assertTrue(invalid.getMessage().contains("other.Reader.peerObject"), invalid::getMessage);
        reopened.setInheritedBehaviourRemoved(target, "Peer", false);
        reopened.remove("external");
        var removed = assertThrows(IllegalArgumentException.class, this::projectArena);
        assertTrue(removed.getMessage().contains("rig.Reader.optionalPeer"), removed::getMessage);
    }

    @Test
    void infersOnlyTheBankUsedByTheEffectivePrefabMember() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("fields.pbs"),
                """
                [Behaviour(name="Reader")]
                rom ReaderDef { [Bank(type=Glyph, route=tile)] tile: TileRef; }
                """);
        String base = "dbbc3fe4-4d43-4dd0-8950-450a673bdb70";
        String replacement = "4724ba5e-2e5b-4dda-809c-b9e02cd7dc45";
        String prefab = "cea18ce7-c7c4-48b4-9bab-270eff038675";
        Files.writeString(
                Files.createDirectory(project.resolve("prefabs")).resolve(prefab + ".json"),
                """
                {"name":"Rig","gameObjects":[{"id":"root","name":"Root","children":[
                  {"id":"child","name":"Child","behaviours":["Reader"],"behaviourProperties":{
                    "Reader":{"tile":{"bank":"%s","member":"base"}}}}]}]}
                """
                        .formatted(base));
        Files.writeString(
                Files.createDirectory(project.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"instance","name":"Rig","prefab":"%s","fieldOverrides":{
                    "child":{"Reader":{"tile":{"bank":"%s","member":"replacement"}}}}}]}
                """
                        .formatted(prefab, replacement));
        var definition =
                new Addressable(
                        "assets.arenas.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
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
                        Map.of("tile:replacement", 5));
        var target =
                new FESurfaceContext.AssetTarget(12, true, null, bank.address(), bank.bankFamily());
        var surface =
                new FESurfaceContext(
                        ReadOnlyList.from(definition, bank),
                        ReadOnlyList.empty(),
                        Map.of(replacement, List.of(target)));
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

    @Test
    void projectsNestedUiGlyphAndItsBankDependency() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        var scene = ProjectSceneFiles.create(project, "Lab");
        var bankId = UUID.randomUUID();
        var glyph = new GlyphUI(bankId, "heart", "red");
        var child =
                new GameObjectUI(
                        "child",
                        "Heart",
                        1,
                        2,
                        8,
                        8,
                        EditorScene.UIPoint.TOP_LEFT,
                        EditorScene.UIPoint.TOP_LEFT,
                        List.of(new BehaviourUI("glyph", "GlyphUI", glyph, Map.of(), Map.of())),
                        List.of());
        var root =
                new GameObjectUI(
                        "root",
                        "Panel",
                        -10,
                        4,
                        20,
                        10,
                        EditorScene.UIPoint.TOP_RIGHT,
                        EditorScene.UIPoint.TOP_RIGHT,
                        List.of(),
                        List.of(child));
        scene.setUI(List.of(root));
        var definition =
                new Addressable(
                        "assets.scenes.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var bank =
                new Addressable(
                        "assets.graphics",
                        12,
                        null,
                        Map.of("tile_size", "8x8"),
                        Map.of(),
                        "glyph_bank",
                        true,
                        Map.of(),
                        Map.of("tile:heart", 5, "palette:red", 2));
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
                List.of(Map.of("bank", 0, "glyph", 5, "palette", 2, "size", 8)),
                assets.stream()
                        .filter(a -> "GlyphUIDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList());
        var components =
                assets.stream()
                        .filter(a -> "GameObjectUIDef".equals(a.romModel()))
                        .map(Addressable::romValues)
                        .toList();
        assertEquals(2, components.size());
        assertEquals("root", components.get(0).get("id"));
        assertEquals(-1, components.get(0).get("parent"));
        assertEquals(0, components.get(1).get("parent"));
        assertEquals(1, components.get(1).get("x"));
        var missing =
                new Addressable(
                        "assets.graphics",
                        12,
                        null,
                        Map.of("tile_size", "8x8"),
                        Map.of(),
                        "glyph_bank",
                        true,
                        Map.of(),
                        Map.of("tile:heart", 5));
        var invalid =
                new FESurfaceContext(
                        ReadOnlyList.from(definition, missing),
                        ReadOnlyList.empty(),
                        Map.of(bankId.toString(), List.of(target)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PbsArenaRomAuthoring(project, invalid).project());
    }

    @Test
    void dataReferenceSurvivesArenaEditsAndProjectsToRom() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        String source =
                "[Data] rom EnemyDef { hp: int } [Behaviour(name=\"Reader\")] rom ReaderDef { enemy: EnemyDef; }";
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("fields.pbs"), source);
        var uuid = UUID.randomUUID();
        var root = Files.createDirectories(project.resolve("assets/data/enemy"));
        Files.writeString(
                root.resolve("asset.json"),
                "{\"type\":\"rom\",\"model\":\"EnemyDef\",\"values\":{\"hp\":8},\"asset_uuid\":\""
                        + uuid
                        + "\"}");
        Files.writeString(
                Files.createDirectories(project.resolve("assets/.prometeu")).resolve("index.json"),
                "{\"assets\":[{\"asset_id\":1,\"asset_uuid\":\""
                        + uuid
                        + "\",\"root\":\"data/enemy\"}]}");
        var arena = ProjectSceneFiles.create(project, "Lab");
        arena.add(null, "object", "Enemy");
        arena.attach("object", "Reader");
        var object = arena.load().getFirst();
        var key = new PropertyKey("Reader", "enemy");
        var target = BehaviourReferenceTarget.member(uuid, "EnemyDef");
        arena.edit(
                object, object.name(), object.transform(), Map.of(), Map.of(key, target), Set.of());
        assertEquals(
                target,
                ProjectSceneFiles.list(project)
                        .getFirst()
                        .load()
                        .getFirst()
                        .references()
                        .get(key)
                        .value());
        var wrong = BehaviourReferenceTarget.member(uuid, "Wrong");
        var current = arena.load().getFirst();
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        arena.edit(
                                current,
                                current.name(),
                                current.transform(),
                                Map.of(),
                                Map.of(key, wrong),
                                Set.of()));
        var address =
                new Addressable(
                        "assets.arenas.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        var enemy = new Addressable("assets.data.enemy", 1, "EnemyDef", Map.of("hp", 8));
        var targetAsset =
                new FESurfaceContext.AssetTarget(1, true, "EnemyDef", "assets.data.enemy", null);
        var surface =
                new FESurfaceContext(
                        ReadOnlyList.from(address, enemy),
                        ReadOnlyList.empty(),
                        Map.of(uuid.toString(), List.of(targetAsset)));
        var projected =
                new PbsArenaRomAuthoring(project, surface.withExperimentalNativeScene()).project();
        assertTrue(projected.experimentalNativeScene());
        var config =
                projected.assets().stream()
                        .filter(a -> "ReaderDef".equals(a.romModel()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(targetAsset, config.romValues().get("enemy"));
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(0);
        var ast = PbsParser.parse(PbsLexer.lex(source, file, diagnostics), file, diagnostics);
        var records = PbsRomWriter.encode(ast, ReadOnlyList.empty(), projected, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.iterator().next().getMessage());
        var encoded =
                records.stream()
                        .filter(r -> r.assetId() == config.assetId())
                        .findFirst()
                        .orElseThrow();
        assertEquals(1, ByteBuffer.wrap(encoded.bytes()).order(ByteOrder.LITTLE_ENDIAN).getInt());
    }

    @Test
    void bankAnnotationChecksFamilyRouteAndFieldType() throws Exception {
        var file = Files.createDirectory(project.resolve("src")).resolve("fields.pbs");
        var source =
                """
                [Behaviour(name="Reader")]
                rom ReaderDef {
                    [Bank(type=Glyph, route=tile)] tile: TileRef;
                    [Bank(type=Glyph, route=palette)] palette: PaletteRef;
                    [Bank(type=Sfx, route=sound)] sound: SfxDef;
                }
                """;
        Files.writeString(file, source);
        var provider = new PbsArenaBehaviours();
        var fields = provider.discover(project, 1, "Game").get("Reader").references();
        assertEquals("tile", fields.get("tile").bankRoute().route);
        assertEquals("palette", fields.get("palette").bankRoute().route);
        assertEquals("sound", fields.get("sound").bankRoute().route);
        for (var invalid :
                List.of(
                        source.replace("route=tile", "route=sound"),
                        source.replace("type=Sfx", "type=Unknown"),
                        source.replace("palette: PaletteRef", "palette: TileRef"))) {
            Files.writeString(file, invalid);
            var failure =
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> provider.discover(project, 1, "Game"));
            assertTrue(failure.getMessage().contains("ReaderDef."), failure::getMessage);
        }
    }

    @Test
    void spriteRendererIsAnArenaBehaviourWithBoundedOrderingAndGlyphReferences() {
        var renderer = new PbsArenaBehaviours().discover(project, 1, "Game").get("SpriteRenderer");
        assertNotNull(renderer);
        assertEquals(ArenaBehaviourProvider.Domain.ARENA, renderer.domain());
        assertEquals("tile", renderer.references().get("tile").bankRoute().route);
        assertEquals("palette", renderer.references().get("palette").bankRoute().route);
        assertEquals(7, renderer.fields().get("layer").maximum());
        assertEquals(255, renderer.fields().get("priority").maximum());
        assertEquals(new Vector2(0, 0), renderer.vectors().get("pivot").defaultValue());
        assertEquals(0, renderer.vectors().get("pivot").minimum());
        assertThrows(
                IllegalArgumentException.class,
                () -> renderer.vectors().get("pivot").checked(new Vector2(-1, 0)));
        assertFalse(renderer.fields().containsKey("pivotX"));
    }

    @Test
    void camera2dIsAnArenaBehaviourWithBoundedPriority() {
        var camera = new PbsArenaBehaviours().discover(project, 1, "Game").get("Camera2D");
        assertNotNull(camera);
        assertEquals(ArenaBehaviourProvider.Domain.ARENA, camera.domain());
        assertEquals(0, camera.fields().get("priority").minimum());
        assertEquals(100, camera.fields().get("priority").maximum());
        assertEquals(0, camera.fields().get("priority").defaultValue());
        assertEquals(EditorScene.IntegerControl.SLIDER, camera.fields().get("priority").control());
    }

    @Test
    void annotatedVectorRoundTripsAndPrefabOverridesRemainAtomic() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("vector.pbs"),
                """
                import { Vec2Def } from @core:math;
                [Behaviour(name="Mover")] rom MoverDef { [Field(label_en="Offset")] [Vec2] offset: Vec2Def; }
                """);
        var arena = ProjectSceneFiles.create(project, "Lab");
        arena.add(null, "object", "Object");
        arena.attach("object", "Mover");
        var key = new PropertyKey("Mover", "offset");
        var object = arena.load().getFirst();
        var vector = new Vector2(12, -9);
        var transform = new Transform(new Vector2(4, 5));
        object =
                arena.edit(
                                object,
                                object.name(),
                                transform,
                                Map.of(),
                                Map.of(),
                                Map.of(key, vector),
                                Set.of())
                        .getFirst();
        assertEquals(vector, object.vectors().get(key).value());
        var raw = Files.readString(project.resolve("scenes/Lab.json"));
        assertTrue(raw.contains("\"offset\""));
        var reopened = ProjectSceneFiles.list(project).getFirst();
        assertEquals(vector, reopened.load().getFirst().vectors().get(key).value());
        assertEquals(transform, reopened.load().getFirst().transform());
        var original = reopened.createPrefab("object", "Prefab").getFirst();
        var copy = reopened.instantiatePrefab(null, "copy", original.prefab().asset()).getLast();
        var override = new Vector2(-2, 31);
        copy =
                reopened.edit(
                                copy,
                                copy.name(),
                                copy.transform(),
                                Map.of(),
                                Map.of(),
                                Map.of(key, override),
                                Set.of())
                        .getLast();
        assertTrue(copy.vectors().get(key).overridden());
        assertEquals(
                override,
                ProjectSceneFiles.list(project)
                        .getFirst()
                        .load()
                        .getLast()
                        .vectors()
                        .get(key)
                        .value());
        copy =
                reopened.edit(
                                copy,
                                copy.name(),
                                copy.transform(),
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                Set.of(key))
                        .getLast();
        assertEquals(vector, copy.vectors().get(key).value());
        assertFalse(copy.vectors().get(key).overridden());
    }

    @Test
    void rejectsVec2AnnotationOnScalarFields() throws Exception {
        Files.writeString(
                Files.createDirectory(project.resolve("src")).resolve("bad.pbs"),
                "[Behaviour(name=\"Bad\")] rom BadDef { [Vec2] coordinate: int; }");
        assertThrows(
                IllegalArgumentException.class,
                () -> new PbsArenaBehaviours().discover(project, 1, "Game"));
    }

    @Test
    void readsLegacySpritePivotAndTransformWithoutRewriting() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        var source =
                """
                {"gameObjects":[{"id":"rack","name":"Rack","transform":{"x":7,"y":9},
                "behaviours":["SpriteRenderer"],"behaviourProperties":{"SpriteRenderer":{"pivotX":12,"pivotY":31}}}]}
                """;
        Files.writeString(path, source);
        var arena = ProjectSceneFiles.list(project).getFirst();
        var object = arena.load().getFirst();
        var key = new PropertyKey("SpriteRenderer", "pivot");
        assertEquals(new Vector2(12, 31), object.vectors().get(key).value());
        assertEquals(new Vector2(7, 9), object.transform().position());
        assertEquals(source, Files.readString(path));
        var value = new Vector2(8, 24);
        arena.edit(
                object,
                object.name(),
                object.transform(),
                Map.of(),
                Map.of(),
                Map.of(key, value),
                Set.of());
        assertEquals(value, arena.load().getFirst().vectors().get(key).value());
        assertFalse(Files.readString(path).contains("pivotX"));
        assertFalse(Files.readString(path).contains("pivotY"));
    }

    @Test
    void readsAndResetsPartialLegacySpritePivotPrefabOverride() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{\"language\":\"pbs\"}");
        String prefab = "cea18ce7-c7c4-48b4-9bab-270eff038675";
        Files.writeString(
                Files.createDirectory(project.resolve("prefabs")).resolve(prefab + ".json"),
                """
                {"name":"Rack prefab","gameObjects":[{"id":"root","name":"Rack",
                "behaviours":["SpriteRenderer"],"behaviourProperties":{"SpriteRenderer":{"pivotX":12,"pivotY":31}}}]}
                """);
        Files.writeString(
                Files.createDirectory(project.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"rack","name":"Rack","prefab":"%s",
                "fieldOverrides":{"root":{"SpriteRenderer":{"pivotX":8}}}}]}
                """
                        .formatted(prefab));
        var arena = ProjectSceneFiles.list(project).getFirst();
        var object = arena.load().getFirst();
        var key = new PropertyKey("SpriteRenderer", "pivot");
        assertTrue(object.vectors().get(key).overridden());
        assertEquals(new Vector2(8, 31), object.vectors().get(key).value());
        object =
                arena.edit(
                                object,
                                object.name(),
                                object.transform(),
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                Set.of(key))
                        .getFirst();
        assertEquals(new Vector2(12, 31), object.vectors().get(key).value());
        assertFalse(object.vectors().get(key).overridden());
    }

    private static String target(GameObject object, PropertyKey key) {
        return object.references().get(key).value().objectId();
    }

    private FESurfaceContext projectArena() {
        var address =
                new Addressable(
                        "assets.arenas.lab", 100, "SceneDef", Map.of(), Map.of("scene", "Lab"));
        return new PbsArenaRomAuthoring(project, new FESurfaceContext(ReadOnlyList.from(address)))
                .project();
    }
}
