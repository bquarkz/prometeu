package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import p.animation.AnimationRevision;
import p.packer.Packer;
import p.studio.api.automation.AutomationException;
import p.studio.api.automation.AutomationOutcome;
import p.studio.api.automation.TaskTools;
import p.studio.api.execution.*;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.*;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.AssetCapacityProfiles;
import p.studio.app.assets.ManagedAssetGuard;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.assets.PongAssetFixture;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.NativePackExecution;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.app.shipper.NativeManifestExecution;
import p.studio.core.project.*;
import p.studio.core.runtime.*;
import p.studio.core.shipper.StudioShipperService;

/** Real-runtime Play scenarios shared by the Spock integration features. */
public class PlayScenarios {
    final Path root;

    public PlayScenarios(Path root) {
        this.root = root;
    }

    final ObjectMapper json = new ObjectMapper();

    private static RuntimeSettingsStore settings() {
        return new RuntimeSettingsStore() {
            public String load() {
                return System.getProperty("prometeu.runtime");
            }

            public void save(String value) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static void copyTree(Path source, Path destination) throws Exception {
        try (var files = Files.walk(source)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                var target = destination.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void copySoundFixture(Path root) throws Exception {
        copyTree(Path.of("../studio/test-projects/pong"), root);
        PongAssetFixture.copyResource("fixtures/sound-bank", root);
        PongAssetFixture.copyResource("fixtures/sound-input", root);
        Files.writeString(root.resolve("src/mod.barrel"), "");
        Files.writeString(root.resolve("src/main.pbs"), "");
    }

    static final String PREFIX =
            """
            import {Mem, MemcardBuffer} from @sdk:mem;
            import {Color} from @core:color;
            import {Gfx} from @sdk:gfx;
            declare global context: long = 0;
            """;
    static final String WRITER =
            PREFIX
                    + """
                    declare global request: long = 0;
                    declare global saved: bool = false;
                    [MemcardBoot] fn restore(c: long) -> int {
                        context = c;
                        let icon = new MemcardBuffer(560);
                        if Mem.presentation(c, "Process persistence", 1 as long, 1, 1, icon, 0, 560) != 0 as long { return 1; }
                        return 0;
                    }
                    [Frame] fn frame() -> void {
                        if saved { Gfx.clear(Color.rgb(0, 255, 0)); return; }
                        Gfx.clear(Color.rgb(255, 0, 0));
                        if request == 0 as long {
                            let bytes = new MemcardBuffer(4);
                            bytes.write(0, 0); bytes.write(1, 127); bytes.write(2, 128); bytes.write(3, 255);
                            let written = Mem.slot_write(context, 0, 0, bytes, 0, 4);
                            if written.status != 0 as long or written.bytes_written != 4 as long { let fail = 1 / 0; }
                            let commit = Mem.slot_commit(context, 0);
                            if commit.status != 0 as long { let fail = 1 / 0; }
                            request = commit.request;
                            return;
                        }
                        let observation = Mem.query(context, request);
                        if observation.status != 0 as long { let fail = 1 / 0; }
                        if observation.state == 0 as long { return; }
                        if observation.state != 1 as long { let fail = 1 / 0; }
                        saved = true;
                    }
                    """;
    static final String READER =
            PREFIX
                    + """
                    [MemcardBoot] fn restore(c: long) -> int {
                        context = c;
                        let stat = Mem.slot_stat(c, 0);
                        if stat.status != 0 as long { return 1; }
                        if stat.used_bytes != 4 as long { return 1; }
                        let bytes = new MemcardBuffer(4);
                        let read = Mem.slot_read(c, 0, 0, bytes, 0, 4);
                        if read.status != 0 as long { return 1; }
                        if read.bytes_read != 4 as long { return 1; }
                        if bytes.read(0) != 0 or bytes.read(1) != 127 or bytes.read(2) != 128 or bytes.read(3) != 255 { return 1; }
                        return 0;
                    }
                    [Frame] fn frame() -> void { Gfx.clear(Color.rgb(0, 127, 255)); }
                    """;

    public void pongPreloadsAndPlaysSoundOnTheSelectedRuntime() throws Exception {
        copySoundFixture(root);
        var probe = Files.createDirectories(root.resolve("src/soundprobe"));
        Files.writeString(
                probe.resolve("mod.barrel"), "pub struct SoundProbe; pub rom SoundProbeDef;");
        Files.writeString(
                probe.resolve("main.pbs"),
                """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Initializable, STAGE_COMPLETE } from @core:scene;
                import { Audio } from @sdk:audio;
                [Behaviour(name="SoundProbe")]
                rom SoundProbeDef {}
                declare struct SoundProbe with Behaviour() {
                    ctor attach(owner: GameObject, settings: SoundProbeDef) {}
                }
                implements Initializable for SoundProbe using probe {
                    fn initialize() -> int {
                        let kick = @@assets.sfx.storm_eagle/sound:kick;
                        let status = Audio.play_sample(kick, 0, 255, 128, 1.0);
                        return STAGE_COMPLETE;
                    }
                }
                """);
        var scenePath = root.resolve("scenes/Pong.json");
        var scene = (ObjectNode) json.readTree(scenePath.toFile());
        var background =
                StreamSupport.stream(scene.withArray("gameObjects").spliterator(), false)
                        .filter(object -> object.path("id").asText().equals("background"))
                        .map(ObjectNode.class::cast)
                        .findFirst()
                        .orElseThrow();
        background.withArray("behaviours").add("SoundProbe");
        json.writeValue(scenePath.toFile(), scene);
        var store = new ProjectLocalStudioSetupStore(json);
        var project = new ProjectCatalogService(root.getParent(), json, store).openProject(root);
        var setup = new ProjectLocalStudioSetup(System.getProperty("prometeu.runtime"), null);
        var logs = new CopyOnWriteArrayList<RuntimeLogEntry>();
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(json, ignored -> {})) {
            var service =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(),
                                    packer.workspaceService(),
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    new NativePackExecution(
                                            settings(), json, packer.workspaceService()))
                            .withManifestExecution(new NativeManifestExecution(settings()))
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            json, packer.workspaceService(), store::load))
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(json)::nativeSceneTarget);
            var build =
                    service.preparePlay(project, setup, ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            var connection =
                    new StudioRuntimeGateway(json)
                            .startCartridge(
                                    build.manifestPath().getParent(),
                                    project,
                                    setup,
                                    logs::add,
                                    PlayOptions.PERSISTENT,
                                    UUID.randomUUID().toString().replace("-", ""),
                                    build.executionSources(),
                                    ignored -> {});
            try {
                connection.startExecution().get(5, TimeUnit.SECONDS);
                awaitColor(connection, 26, 14, 7, logs);
                connection.stopAsync().get(5, TimeUnit.SECONDS);
            } finally {
                connection.close();
            }
        }
    }

    public void generatedScenePlayUsesOnlyAnExplicitlyPairedNativeTarget() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"board","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        var board = ProjectSceneFiles.create(root, "Board");
        board.add(null, "object", "Object");
        board.attach("object", "SpriteRenderer");
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files =
                Files.list(Path.of("../studio/test-projects/beacon-workshop", "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (ObjectNode) json.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        json.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = json.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets")
                .addObject()
                .put("asset_id", 1)
                .put("asset_uuid", metadata.path("asset_uuid").asText())
                .put("root", "room")
                .put("included_in_build", true);
        Files.createDirectories(root.resolve("assets/.prometeu"));
        json.writeValue(root.resolve("assets/.prometeu/index.json").toFile(), index);
        var scenePath = root.resolve("scenes/Board.json");
        var scene = (ObjectNode) json.readTree(scenePath.toFile());
        var object = (ObjectNode) scene.withArray("gameObjects").get(0);
        object.putObject("transform").put("x", 100).put("y", 100);
        var sprite =
                object.withObjectProperty("behaviourProperties")
                        .withObjectProperty("SpriteRenderer");
        sprite.putObject("tile")
                .put("bank", metadata.path("asset_uuid").asText())
                .put("member", "equipment_rack");
        sprite.putObject("palette")
                .put("bank", metadata.path("asset_uuid").asText())
                .put("member", "original:workshop");
        scene.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        json.writeValue(scenePath.toFile(), scene);
        ScenePlayCompositionFiles.save(
                root,
                new ScenePlayComposition(List.of(new ScenePlayComposition.Row("Board", true))));
        var store = new ProjectLocalStudioSetupStore(json);
        var project = new ProjectCatalogService(root.getParent(), json, store).openProject(root);
        var setup = new ProjectLocalStudioSetup(System.getProperty("prometeu.runtime"), null);
        store.save(project, setup);
        var profiles = new AssetCapacityProfiles(json);
        if ("1".equals(System.getenv("PROMETEU_TEST_NATIVE_SCENE_REQUIRED"))) {
            assertTrue(
                    profiles.supportsNativeScene(setup),
                    "test requires the paired native Scene ABI");
        }
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(json, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), json);
            var service =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(layouts),
                                    packer.workspaceService(),
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    new NativePackExecution(
                                            settings(), json, packer.workspaceService()))
                            .withManifestExecution(new NativeManifestExecution(settings()))
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            json, packer.workspaceService(), store::load))
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(json)::nativeSceneTarget);
            var modes =
                    profiles.supportsNativeScene(setup)
                            ? List.of(false, true, false, true)
                            : List.of(false, true);
            for (boolean requested : modes) {
                service.withNativeSceneTarget(candidate ->
                        requested ? profiles.nativeSceneTarget(candidate) : Optional.empty());
                var build =
                        service.preparePlay(project, setup, ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(60, TimeUnit.SECONDS);
                assertTrue(build.success(), build.diagnostics().toString());
                var manifest = json.readTree(build.manifestPath().toFile());
                boolean expected = requested && profiles.supportsNativeScene(setup);
                assertTrue(
                        StreamSupport.stream(manifest.path("capabilities").spliterator(), false)
                                .anyMatch(value -> value.asText().equals("scene")));
                assertTrue(
                        StreamSupport.stream(manifest.path("capabilities").spliterator(), false)
                                .anyMatch(value -> value.asText().equals("composer")));
                var bytes =
                        Files.readAllBytes(build.manifestPath().getParent().resolve("program.pbx"));
                assertTrue(
                        new String(bytes, StandardCharsets.ISO_8859_1).contains("loading_epoch"));
                assertTrue(new String(bytes, StandardCharsets.ISO_8859_1).contains("scene_arena"));
                if (!expected) {
                    assertThrows(
                            AutomationException.class,
                            () ->
                                    new ManagedAssetGuard(json)
                                            .require(
                                                    root, build.manifestPath().getParent(), setup));
                    continue;
                }
                var session =
                        new HeadlessProcessGateway(json, store::load)
                                .boot(project, "native-scene-pair", build);
                try {
                    var outcome = session.advance(80, ignored -> {});
                    assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind());
                    assertNull(
                            session.call(TaskTools.HeadlessAction.FAULT, Map.of())
                                    .values()
                                    .get("fault"));
                    var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
                    boolean visible = false;
                    for (int y = 100; y < 132; y++)
                        for (int x = 100; x < 132; x++)
                            visible |= (image.getRGB(x, y) & 0x00ffffff) != 0;
                    assertTrue(visible, "generated ScenePlay must paint the resident glyph");
                } finally {
                    session.shutdown().toCompletableFuture().get(10, TimeUnit.SECONDS);
                }
            }
            if (profiles.supportsNativeScene(setup)) {
                var existing =
                        Files.readAllBytes(root.resolve(".studio/arena-play/build/manifest.json"));
                var existingProgram =
                        Files.readAllBytes(root.resolve(".studio/arena-play/build/program.pbx"));
                var target = profiles.nativeSceneTarget(setup);
                var calls = new AtomicInteger();
                service.withNativeSceneTarget(
                        candidate -> calls.getAndIncrement() == 0 ? target : Optional.empty());
                var changed =
                        service.preparePlay(project, setup, ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(60, TimeUnit.SECONDS);
                assertFalse(changed.success(), "a changed runtime must reject the staged build");
                assertTrue(calls.get() >= 2);
                assertArrayEquals(
                        existing,
                        Files.readAllBytes(root.resolve(".studio/arena-play/build/manifest.json")));
                assertArrayEquals(
                        existingProgram,
                        Files.readAllBytes(root.resolve(".studio/arena-play/build/program.pbx")));
                var qualification = root.resolve(".studio/arena-play/build/asset-capacity.json");
                var record = (ObjectNode) json.readTree(qualification.toFile());
                var targetRecord = record.remove("nativeSceneTarget");
                assertNotNull(targetRecord);
                json.writeValue(qualification.toFile(), record);
                assertThrows(
                        AutomationException.class,
                        () ->
                                new ManagedAssetGuard(json)
                                        .require(root, qualification.getParent(), setup));
                record.set("nativeSceneTarget", targetRecord);
                ((ObjectNode) record.path("nativeSceneTarget").path("executables"))
                        .put("prometeu-runtime", "0".repeat(64));
                json.writeValue(qualification.toFile(), record);
                assertThrows(
                        AutomationException.class,
                        () ->
                                new ManagedAssetGuard(json)
                                        .require(root, qualification.getParent(), setup));
            }
            try (var files = Files.list(root.resolve("src"))) {
                assertEquals(0, files.count());
            }
        }
    }

    public void uiOnlySceneDrawsPublishedGlyphFromItsCartridge() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"hud","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        var bankId = UUID.fromString("12345678-1234-1234-1234-123456789abc");
        var bank = Files.createDirectories(root.resolve("assets/hero"));
        Files.createDirectories(root.resolve("assets/.prometeu"));
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) image.setRGB(x, y, 0xffff0000);
        var tile = bank.resolve("heart.png");
        ImageIO.write(image, "png", tile.toFile());
        var manifest =
                json.createObjectNode()
                        .put("schema_version", 1)
                        .put("asset_uuid", bankId.toString())
                        .put("name", "hero")
                        .put("type", "glyph_bank");
        manifest.putObject("preload").put("enabled", false);
        var output =
                manifest.putObject("output").put("format", "GLYPH/indexed_v1").put("codec", "NONE");
        output.putObject("metadata").put("tile_size", "8x8").put("specialization", "ui");
        output.putObject("pipeline")
                .putArray("palettes")
                .addObject()
                .put("index", 0)
                .put("palette_id", "red")
                .putObject("palette")
                .putArray("rgba8888")
                .add(0xff0000ff);
        manifest.putArray("artifacts")
                .addObject()
                .put("artifact_id", "heart")
                .put("file", "heart.png")
                .put("index", 0)
                .put("fingerprint", AnimationRevision.of(Files.readAllBytes(tile)));
        json.writeValue(bank.resolve("asset.json").toFile(), manifest);
        var material = json.createObjectNode().put("schema_version", 1);
        material.putArray("palettes");
        var group =
                material.putArray("schemas")
                        .addObject()
                        .put("schema_id", "base")
                        .put("status", "ok")
                        .put("version", 1);
        group.putObject("material_indices").put("0", "#FF0000FF");
        group.putArray("artifact_bindings")
                .addObject()
                .put("artifact_id", "heart")
                .put("fingerprint", AnimationRevision.of(Files.readAllBytes(tile)));
        json.writeValue(bank.resolve("glyph-material.json").toFile(), material);
        var registry = json.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        registry.putArray("assets")
                .addObject()
                .put("asset_id", 1)
                .put("asset_uuid", bankId.toString())
                .put("root", "hero")
                .put("included_in_build", true);
        json.writeValue(root.resolve("assets/.prometeu/index.json").toFile(), registry);
        var scene = ProjectSceneFiles.create(root, "HUD");
        var glyph = new EditorScene.GlyphUI(bankId, "heart", "red");
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "panel",
                                "Panel",
                                4,
                                4,
                                0,
                                0,
                                EditorScene.UIPoint.TOP_LEFT,
                                EditorScene.UIPoint.CENTER,
                                List.of(
                                        new EditorScene.BehaviourUI(
                                                UUID.randomUUID().toString(),
                                                "GlyphUI",
                                                glyph,
                                                Map.of(),
                                                Map.of())),
                                List.of())));
        assertEquals(1, ProjectSceneFiles.list(root).getFirst().composition().ui().size());
        ScenePlayCompositionFiles.save(
                root, new ScenePlayComposition(List.of(new ScenePlayComposition.Row("HUD", true))));
        withLifecyclePlay((connection, logs) -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                try (var frame = connection.acquireLatestFrame()) {
                    if (frame != null) {
                        var pixels = frame.pixels();
                        int red = (pixels.get(2) & 255);
                        if (red == 255) {
                            for (int y = 0; y < 8; y++)
                                for (int x = 0; x < 8; x++) {
                                    int at = (y * 640 + x) * 4;
                                    assertEquals(0, pixels.get(at) & 255);
                                    assertEquals(0, pixels.get(at + 1) & 255);
                                    assertEquals(255, pixels.get(at + 2) & 255);
                                }
                            int outside = (8 * 4);
                            assertEquals(0, pixels.get(outside) & 255);
                            assertEquals(0, pixels.get(outside + 1) & 255);
                            assertEquals(0, pixels.get(outside + 2) & 255);
                            connection.stopAsync().get(5, TimeUnit.SECONDS);
                            return;
                        }
                    }
                }
                Thread.sleep(10);
            }
            fail("HUD glyph did not appear: " + logs);
        });
    }

    public void
            persistentDirtyStopRefusesThenGuestCommitsAndHeadlessReadsWhileDisposableNeverOverwrites()
                    throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"studio-save","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-0000ffffffff","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","memcard_slots":1,"dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        String writer =
                PlayScenarios.WRITER
                        .replace(
                                PlayScenarios.PREFIX,
                                PlayScenarios.PREFIX + "import {Pad, Button} from @sdk:input;\n")
                        .replace(
                                "let commit = Mem.slot_commit(context, 0);",
                                "if Pad.down(Button.A) == false { return; }\nlet commit = Mem.slot_commit(context, 0);");
        Files.writeString(root.resolve("src/main.pbs"), writer);
        var store = new ProjectLocalStudioSetupStore(json);
        var project = new ProjectCatalogService(root, json, store).openProject(root);
        Path image = root.resolve("development-save.pmc");
        var setup =
                new ProjectLocalStudioSetup(
                        System.getProperty("prometeu.runtime"), null, null, image.toString());
        store.save(project, setup);
        var logs = new CopyOnWriteArrayList<RuntimeLogEntry>();
        try (var workers = Executors.newFixedThreadPool(2);
                var packer = Packer.bootstrap(json, e -> {})) {
            var shipper =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(),
                                    packer.workspaceService(),
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    new NativePackExecution(
                                            settings(), json, packer.workspaceService()))
                            .withManifestExecution(new NativeManifestExecution(settings()))
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            json, packer.workspaceService(), store::load))
                            .withProjectSetup(store::load);
            var build =
                    shipper.prepare(project, e -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            var headless = new HeadlessProcessGateway(json, store::load);
            var formatting =
                    (HeadlessProcessSession)
                            headless.boot(
                                    project,
                                    "format-test-media",
                                    build,
                                    Map.of(
                                            "memcard",
                                            Map.of(
                                                    "path",
                                                    image.toString(),
                                                    "action",
                                                    "create",
                                                    "access",
                                                    "read_write"),
                                            "memcardChoice",
                                            "persistent"));
            try {
                formatting.call(
                        TaskTools.HeadlessAction.RESET,
                        Map.of("discardUnsaved", true, "pendingWrites", "cancel"));
            } finally {
                formatting.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
            }
            assertTrue(Files.isRegularFile(image));
            var gateway = new StudioRuntimeGateway(json);
            var persistent =
                    assertDoesNotThrow(
                            () -> gateway.start(project, setup, logs::add, PlayOptions.PERSISTENT),
                            logs::toString);
            try {
                persistent.startExecution().get(5, TimeUnit.SECONDS);
                awaitColor(persistent, 0, 0, 255, logs); // BGRA red
                var refusal =
                        assertThrows(
                                ExecutionException.class,
                                () -> persistent.stopAsync().get(5, TimeUnit.SECONDS));
                assertInstanceOf(RuntimeStopRefusedException.class, refusal.getCause());
                assertFalse(persistent.completion().isDone());
                persistent.resume().get(5, TimeUnit.SECONDS);
                persistent.input(new ExecutionInput(16, 0, 0));
                awaitColor(persistent, 0, 255, 0, logs);
                persistent.input(ExecutionInput.NEUTRAL);
                persistent.stopAsync().get(5, TimeUnit.SECONDS);
                assertEquals(0, persistent.completion().join());
            } finally {
                if (!persistent.completion().isDone()) {
                    persistent.resume().get(5, TimeUnit.SECONDS);
                    persistent.input(new ExecutionInput(16, 0, 0));
                    awaitColor(persistent, 0, 255, 0, logs);
                    persistent.stopAsync().get(5, TimeUnit.SECONDS);
                }
            }
            byte[] saved = Files.readAllBytes(image);
            var disposable = gateway.start(project, setup, logs::add, new PlayOptions(true));
            try {
                disposable.startExecution().get(5, TimeUnit.SECONDS);
                awaitColor(disposable, 0, 0, 255, logs);
                disposable.stopAsync().get(5, TimeUnit.SECONDS);
            } finally {
                disposable.close();
            }
            assertArrayEquals(
                    saved,
                    Files.readAllBytes(image),
                    "Explicit disposable Play must leave selected persistent media intact");
            Files.writeString(root.resolve("src/main.pbs"), PlayScenarios.READER);
            var readBuild =
                    shipper.prepare(project, e -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(readBuild.success(), readBuild.diagnostics().toString());
            var reader =
                    (HeadlessProcessSession)
                            headless.boot(
                                    project,
                                    "read-studio-save",
                                    readBuild,
                                    Map.of(
                                            "memcard",
                                            Map.of(
                                                    "path",
                                                    image.toString(),
                                                    "action",
                                                    "open",
                                                    "access",
                                                    "read_write"),
                                            "memcardChoice",
                                            "persistent"));
            try {
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, reader.advance(1, e -> {}).kind());
            } finally {
                reader.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
            }
            assertArrayEquals(saved, Files.readAllBytes(image), "Headless reader must not resave");
            var missing =
                    new ProjectLocalStudioSetup(
                            setup.prometeuRuntimePath(),
                            null,
                            null,
                            root.resolve("absent.pmc").toString());
            assertThrows(
                    IOException.class,
                    () -> gateway.start(project, missing, logs::add, PlayOptions.PERSISTENT));
            assertFalse(Files.exists(root.resolve("absent.pmc")));
        }
    }

    public void pausedArenaPlayCompletesPendingCleanupBeforeItsProcessExits() throws Exception {
        lifecycleProject(false);
        withLifecyclePlay((connection, logs) -> {
            awaitEvent(logs, "lifecycle.updated");
            connection.pause().get(3, TimeUnit.SECONDS);
            long updatesObservedAtPause = eventsNamed(logs, "lifecycle.updated").size();
            var pause = awaitEvent(logs, "studio.play_control_acknowledged").event();
            assertEquals("pause", pause.properties().get("command").value());
            assertEquals("uint64", pause.properties().get("frame").type());
            var pauseFrame = (BigInteger) pause.properties().get("frame").value();

            connection.stopAsync().get(5, TimeUnit.SECONDS);
            assertEquals(0, connection.completion().get(2, TimeUnit.SECONDS));
            var updates = eventsNamed(logs, "lifecycle.updated");
            var cleanup = eventsNamed(logs, "lifecycle.cleanup_completed");
            var updateFrames =
                    updates.stream().map(entry -> entry.event().nativeContext().frame()).toList();
            var updateSequences =
                    updates.stream()
                            .map(entry -> entry.event().nativeContext().sequence())
                            .toList();
            System.out.printf(
                    "Arena Pause frame=%s receivedBeforePause=%d drainedFrames=%s sequences=%s%n",
                    pauseFrame, updatesObservedAtPause, updateFrames, updateSequences);
            assertEquals(1, cleanup.size(), logs.toString());
            assertFalse(updates.isEmpty());
            assertEquals(
                    updates.size(),
                    new HashSet<>(updateSequences).size(),
                    "Each update must arrive once");
            for (int i = 0; i < updates.size(); i++)
                assertEquals(i + 1, updates.get(i).event().properties().get("ordinal").value());
            assertTrue(
                    updateFrames.stream().allMatch(frame -> frame.compareTo(pauseFrame) < 0),
                    () ->
                            "Update emitted at or beyond acknowledged Pause frame "
                                    + pauseFrame
                                    + ": "
                                    + updateFrames);
            var completed = cleanup.getFirst().event();
            assertEquals(3, completed.properties().get("attempts").value());
            assertEquals(
                    updates.size(),
                    completed.properties().get("updates").value(),
                    "Drain must contain every update observed by guest cleanup");
            assertTrue(
                    updateSequences.stream()
                            .allMatch(sequence ->
                                    sequence.compareTo(completed.nativeContext().sequence()) < 0));
        });
    }

    public void failedFirstArenaReportsItsCauseWithoutAnActiveBehaviour() throws Exception {
        lifecycleProject(true);
        withLifecyclePlay((connection, logs) -> {
            awaitEvent(logs, "scene.prepare_failed");
            connection.stopAsync().get(5, TimeUnit.SECONDS);
            var failures = eventsNamed(logs, "scene.prepare_failed");
            assertEquals(1, failures.size());
            var properties = failures.getFirst().event().properties();
            assertEquals("int32", properties.get("instance").type());
            assertEquals("int32", properties.get("code").type());
            assertEquals("string", properties.get("stage").type());
            assertTrue(
                    properties
                            .keySet()
                            .containsAll(Set.of("scene", "object", "behaviour", "field")));
            assertTrue(eventsNamed(logs, "lifecycle.updated").isEmpty(), logs.toString());
        });
    }

    private void lifecycleProject(boolean failPreparation) throws Exception {
        Files.createDirectories(root.resolve("src/probe"));
        Files.writeString(
                root.resolve("src/main.pbs"), "// Play supplies the lifecycle entrypoints.\n");
        Files.writeString(root.resolve("src/mod.barrel"), "");
        Files.writeString(
                root.resolve("src/probe/mod.barrel"), "pub rom ProbeDef; pub struct Probe;");
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"lifecycle","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        Files.writeString(
                root.resolve("src/probe/main.pbs"),
                """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Updatable, Preparable, Cleanable, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                import { Log } from @sdk:log;
                [Behaviour(name="Probe")]
                rom ProbeDef {}
                declare struct Probe with Behaviour(owner: GameObject, pub mut cleanupTicks: int, pub mut updates: int) {
                    ctor attach(owner: GameObject, settings: ProbeDef) {
                        this.owner = owner;
                        this.cleanupTicks = 0;
                        this.updates = 0;
                    }
                }
                implements Preparable for Probe using probe {
                    fn prepare() -> int { return PREPARATION_RESULT; }
                }
                implements Updatable for Probe using probe {
                    fn update() {
                        probe.updates += 1;
                        Log.event(2, "lifecycle.updated", "test.lifecycle", "Updated {ordinal}", 0,
                            Log.int32_field("ordinal", probe.updates));
                    }
                }
                implements Cleanable for Probe using probe {
                    fn cleanup(reached: int) -> int {
                        probe.cleanupTicks += 1;
                        if probe.cleanupTicks < 3 { return STAGE_PENDING; }
                        let fields = new array<str>(2);
                        fields[0] = Log.int32_field("attempts", probe.cleanupTicks);
                        fields[1] = Log.int32_field("updates", probe.updates);
                        Log.event(2, "lifecycle.cleanup_completed", "test.lifecycle", "Cleanup completed", 0, fields);
                        return STAGE_COMPLETE;
                    }
                }
                """
                        .replace("PREPARATION_RESULT", failPreparation ? "-17" : "STAGE_COMPLETE"));
        var arena = ProjectSceneFiles.create(root, "Probe");
        arena.add(null, "probe", "Probe");
        arena.attach("probe", "Probe");
        ScenePlayCompositionFiles.save(
                root,
                new ScenePlayComposition(List.of(new ScenePlayComposition.Row("Probe", true))));
    }

    private interface LifecycleCheck {
        void run(RuntimeConnection connection, List<RuntimeLogEntry> logs) throws Exception;
    }

    private void withLifecyclePlay(LifecycleCheck check) throws Exception {
        var store = new ProjectLocalStudioSetupStore(json);
        var project = new ProjectCatalogService(root.getParent(), json, store).openProject(root);
        var setup = new ProjectLocalStudioSetup(System.getProperty("prometeu.runtime"), null);
        store.save(project, setup);
        var logs = new CopyOnWriteArrayList<RuntimeLogEntry>();
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(json, ignored -> {})) {
            var service =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(),
                                    packer.workspaceService(),
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    new NativePackExecution(
                                            settings(), json, packer.workspaceService()))
                            .withManifestExecution(new NativeManifestExecution(settings()))
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            json, packer.workspaceService(), store::load))
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(json)::nativeSceneTarget);
            var build =
                    service.preparePlay(project, setup, ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            var connection =
                    new StudioRuntimeGateway(json)
                            .startCartridge(
                                    build.manifestPath().getParent(),
                                    project,
                                    setup,
                                    logs::add,
                                    PlayOptions.PERSISTENT,
                                    UUID.randomUUID().toString().replace("-", ""),
                                    build.executionSources(),
                                    ignored -> {});
            try {
                connection.startExecution().get(3, TimeUnit.SECONDS);
                check.run(connection, logs);
            } finally {
                connection.close();
            }
        }
    }

    private static List<RuntimeLogEntry> eventsNamed(List<RuntimeLogEntry> logs, String name) {
        return logs.stream()
                .filter(entry -> entry.event() != null && name.equals(entry.event().name()))
                .toList();
    }

    private static RuntimeLogEntry awaitEvent(List<RuntimeLogEntry> logs, String name)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var matching = eventsNamed(logs, name);
            if (!matching.isEmpty()) return matching.getFirst();
            Thread.sleep(10);
        }
        throw new AssertionError("Missing structured event " + name + ": " + logs);
    }

    static void awaitColor(
            RuntimeConnection connection, int b, int g, int r, List<RuntimeLogEntry> logs)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try (var frame = connection.acquireLatestFrame()) {
                if (frame != null) {
                    var p = frame.pixels();
                    if ((p.get(0) & 255) == b && (p.get(1) & 255) == g && (p.get(2) & 255) == r)
                        return;
                }
            }
            Thread.sleep(10);
        }
        fail("Native image did not reach expected color: " + logs);
    }
}
