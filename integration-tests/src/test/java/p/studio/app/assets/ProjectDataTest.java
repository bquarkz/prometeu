package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.assets.DataModel;
import p.packer.messages.AssetReference;
import p.packer.messages.PackerOperationStatus;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.RegisterAssetRequest;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectSession;
import p.studio.app.DataProbeFixture;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.shipper.StudioShipperService;

class ProjectDataTest {
    @TempDir Path temp;

    @Test
    void pongAndDataSceneBuildWithoutAFrameEntrypoint() throws Exception {
        try (var fixture = new SmallAssetProject(temp.resolve("game"))) {
            DataProbeFixture.copyTo(fixture.root);
            try (var workers = Executors.newSingleThreadExecutor()) {
                var shipper =
                        new StudioShipperService(
                                        InstalledCompilerGateway.create(null),
                                        fixture.packer.workspaceService(),
                                        fixture.json,
                                        new ExecutorOperationExecutor(workers))
                                .withPackExecution(
                                        InstalledNativePacker.create(
                                                fixture.packer.workspaceService(), fixture.json))
                                .withManifestExecution(InstalledNativePacker.manifest());
                var project =
                        new ProjectCatalogService(
                                        temp,
                                        fixture.json,
                                        new ProjectLocalStudioSetupStore(fixture.json))
                                .openProject(fixture.root);
                var result =
                        shipper.preparePlay(
                                        project, ProjectLocalStudioSetup.defaults(), ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertTrue(result.success(), result::toString);
            }
        }
    }

    @Test
    void buildsPlayWithDataSelectedInArena() throws Exception {
        try (var fixture = new SmallAssetProject(temp.resolve("game"))) {
            Files.writeString(fixture.root.resolve("src/main.pbs"), "");
            Files.writeString(fixture.root.resolve("src/mod.barrel"), "");
            var dir = Files.createDirectories(fixture.root.resolve("src/enemy"));
            Files.writeString(
                    dir.resolve("mod.barrel"),
                    "pub struct EnemyBehaviour; pub rom EnemyBehaviourDef; pub rom EnemyDef;");
            Files.writeString(
                    dir.resolve("enemy.pbs"),
                    """
                    import { Behaviour } from @core:scene/arena; import { Updatable } from @core:scene;
                    import { GameObject } from @core:scene/arena;
                    [Data] rom EnemyDef { hp: int = 8; }
                    [Behaviour(name="EnemyBehaviour")] rom EnemyBehaviourDef { enemy: EnemyDef; }
                    declare struct EnemyBehaviour with Behaviour(settings: EnemyBehaviourDef) {
                        ctor attach(owner: GameObject, settings: EnemyBehaviourDef) { this.settings = settings; }
                        fn tick() { let hp = this.settings.enemy.hp; }
                    }
                    implements Updatable for EnemyBehaviour using e {
                        fn update() { e.tick(); }
                    }
                    """);
            var uuid = UUID.randomUUID().toString();
            var root = Files.createDirectories(fixture.root.resolve("assets/data/enemy"));
            Files.writeString(
                    root.resolve("asset.json"),
                    "{\"schema_version\":1,\"type\":\"rom\",\"asset_uuid\":\""
                            + uuid
                            + "\",\"name\":\"enemy\",\"model\":\"EnemyDef\",\"values\":{\"hp\":8}}");
            var service = fixture.packer.workspaceService();
            var context = new PackerProjectContext(fixture.project.name(), fixture.root);
            var ref = AssetReference.forRelativeAssetRoot("data/enemy");
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    service.registerAsset(new RegisterAssetRequest(context, ref)).status());
            var arena = ProjectSceneFiles.create(fixture.root, "Lab");
            arena.add(null, "object", "Enemy");
            arena.attach("object", "EnemyBehaviour");
            var object = arena.load().getFirst();
            var key = new PropertyKey("EnemyBehaviour", "enemy");
            arena.edit(
                    object,
                    object.name(),
                    object.transform(),
                    Map.of(),
                    Map.of(
                            key,
                            EditorScene.BehaviourReferenceTarget.member(
                                    UUID.fromString(uuid), "EnemyDef")),
                    Set.of());
            Files.writeString(
                    fixture.root.resolve("scenes/.play.json"),
                    "{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
            try (var workers = Executors.newSingleThreadExecutor()) {
                var shipper =
                        new StudioShipperService(
                                        InstalledCompilerGateway.create(null),
                                        service,
                                        fixture.json,
                                        new ExecutorOperationExecutor(workers))
                                .withPackExecution(
                                        InstalledNativePacker.create(service, fixture.json))
                                .withManifestExecution(InstalledNativePacker.manifest());
                var result =
                        shipper.preparePlay(
                                        fixture.project,
                                        ProjectLocalStudioSetup.defaults(),
                                        ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertTrue(result.success(), result::toString);
                var source = dir.resolve("enemy.pbs");
                Files.writeString(
                        source,
                        Files.readString(source)
                                .replace("struct EnemyBehaviour with", "struct Enemy with")
                                .replace("for EnemyBehaviour using", "for Enemy using"));
                Files.writeString(
                        dir.resolve("mod.barrel"),
                        "pub struct Enemy; pub rom EnemyBehaviourDef; pub rom EnemyDef;");
                var invalid =
                        shipper.preparePlay(
                                        fixture.project,
                                        ProjectLocalStudioSetup.defaults(),
                                        ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertFalse(invalid.success());
                assertTrue(
                        invalid.diagnostics().stream().anyMatch(d -> d.contains("same name")),
                        invalid::toString);
            }
        }
    }

    @Test
    void createsAndEditsRegisteredInstancesFromProjectAndLibraryModels() throws Exception {
        try (var fixture = new SmallAssetProject(temp.resolve("game"))) {
            var session =
                    (ProjectSession)
                            Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[] {ProjectSession.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "projectReference" -> fixture.project;
                                                case "language" ->
                                                        ProjectLanguageService.unavailable();
                                                default ->
                                                        throw new UnsupportedOperationException();
                                            });
            var data =
                    new FileProjectData(
                            session, fixture.packer.workspaceService(), root -> () -> {});
            var source = fixture.root.resolve("src/main.pbs");
            Files.writeString(
                    source,
                    """
                    [Data] rom Enemy { hp: int = 8; name: str }
                    [Behaviour(name="Lamp")] rom LampDef { period: int }
                    rom Internal { hp: int }
                    [Frame] fn frame() -> void { let hp = @@assets.data.enemies.octorok.hp; }
                    """);
            var models = data.catalog().models();
            assertEquals(List.of("Enemy"), models.stream().map(DataModel::name).toList());
            var model = models.getFirst();
            assertEquals(Map.of("hp", 8, "name", ""), model.initialValues());
            var first = data.create("enemies.octorok", model, Map.of("name", "Octorok", "hp", 8));
            var build = fixture.build();
            assertTrue(build.success(), build::toString);
            var pbx = build.manifestPath().resolveSibling("program.pbx");
            byte[] before = Files.readAllBytes(pbx);
            assertEquals("assets.data.enemies.octorok", first.entry().address());
            assertEquals(first, data.open(data.catalog().entries().getFirst()));
            var changed = data.save(first, model, Map.of("name", "Octorok", "hp", 12));
            assertEquals(first.entry(), changed.entry());
            assertEquals(12, changed.values().get("hp"));
            assertThrows(
                    IllegalStateException.class, () -> data.save(first, model, first.values()));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> data.create("enemies.octorok", model, first.values()));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> data.create("enemies", model, first.values()));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> data.create("enemies.octorok.child", model, first.values()));
            var rebuilt = fixture.build();
            assertTrue(rebuilt.success(), rebuilt::toString);
            assertFalse(Arrays.equals(before, Files.readAllBytes(pbx)));
            var lib = Files.createDirectories(temp.resolve("library/src"));
            Files.writeString(
                    lib.getParent().resolve("prometeu.json"),
                    """
                    {"name":"configlib","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                    """);
            var weapons = Files.createDirectory(lib.resolve("weapons"));
            Files.writeString(weapons.resolve("defs.pbs"), "[Data] rom Weapon { power: int = 2 }");
            Files.writeString(
                    Files.createDirectories(fixture.root.resolve(".workspace/repos"))
                            .resolve("registry.json"),
                    "{}");
            var manifest = fixture.root.resolve("prometeu.json");
            var doc = (ObjectNode) fixture.json.readTree(manifest.toFile());
            doc.putArray("dependencies").addObject().put("path", "../library");
            fixture.json.writeValue(manifest.toFile(), doc);
            Files.writeString(weapons.resolve("mod.barrel"), "pub rom Weapon;");
            var all = data.catalog().models();
            assertEquals(List.of("Enemy", "Weapon"), all.stream().map(DataModel::name).toList());
            var weapon = all.getLast();
            data.create("items.sword", weapon, weapon.initialValues());
            Files.writeString(
                    source,
                    "import { Weapon } from @configlib:weapons;\n"
                            + Files.readString(source)
                                    .replace(
                                            "let hp =",
                                            "let power = @@assets.data.items.sword.power; let hp ="));
            var libraryBuild = fixture.build();
            assertTrue(libraryBuild.success(), libraryBuild::toString);
        }
    }
}
