package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.studio.api.automation.AutomationOutcome;
import p.studio.api.automation.TaskTools;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.shipper.StudioShipperService;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Renderer fixture construction and assertions used by lifecycle integration cases. */
final class PbsArenaRendererFixtures {
    private final PbsArenaLifecycleInstalledRuntimeTest owner;
    private final Path root;
    PbsArenaRendererFixtures(PbsArenaLifecycleInstalledRuntimeTest owner, Path root) { this.owner = owner; this.root = root; }
    private void project(String composition) throws Exception { owner.project(composition); }
    private void write(String path, String value) throws Exception { owner.write(path, value); }
    private void play(PbsArenaLifecycleInstalledRuntimeTest.PlayCheck check) throws Exception { owner.play(check); }

    void emptyRendererFixture(boolean nativeScene) throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        ProjectSceneFiles.create(root, "Lab");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", (nativeScene ? "import { NativeScene } from @core:scene/native;\n" : "") + """
                import { LiveScene, ScenePhase } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct VisualState(pub mut live: optional LiveScene) { ctor make() { this.live = none; } }
                declare global visual: VisualState = new VisualState.make();
                [Init] fn init() -> void {
                    visual.live = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true));
                }
                [Frame] fn frame() -> void {
                    if let scene = visual.live {
                        scene.advance();
                        if scene.state() == ScenePhase.Ready || scene.state() == ScenePhase.Active {
                            Gfx.fill_rect(620, 48, 1, 1, Color.rgb(17, 29, 43));
                        }
                    }
                }
                """ + ("1".equals(System.getenv("SPATIAL_FORCE_CALLBACK"))
                ? "\n[BeforePause] fn benchmark_pause() -> void {}\n" : ""));
        play(session -> {
            var outcome = session.advance(80, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind());
            assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            assertEquals(0x111d2b, image.getRGB(620, 48) & 0x00ffffff, "empty scene reached Ready");
        });
    }

    void rendererVisualFixture(boolean nativeScene, boolean reverse, int count) throws Exception {
        rendererVisualFixture(nativeScene, reverse, count, false);
    }

    void rendererVisualFixture(boolean nativeScene, boolean reverse, int count, boolean parented) throws Exception {
        rendererVisualFixture(nativeScene, reverse, count, parented, false);
    }

    void rendererVisualFixture(boolean nativeScene, boolean reverse, int count, boolean parented, boolean withActive) throws Exception {
        rendererVisualFixture(nativeScene, reverse, count, parented, withActive, false);
    }

    void rendererVisualFixture(boolean nativeScene, boolean reverse, int count, boolean parented, boolean withActive, boolean residentFixture) throws Exception {
        project(withActive ? "{\"scenes\":[{\"name\":\"Active\",\"loaded\":true},{\"name\":\"Lab\",\"loaded\":true}]}" : "{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        if (withActive) {
            var active = ProjectSceneFiles.create(root, "Active");
            active.add(null, "active", "Active");
            write("src/active/mod.barrel", "pub struct ActiveProbe; pub rom ActiveProbeDef; pub struct Trace; pub global trace;");
            write("src/active/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena; import { Updatable } from @core:scene;
                declare struct Trace(pub mut calls: int); declare global trace: Trace = new Trace(0);
                [Behaviour(name="ActiveProbe")] rom ActiveProbeDef {}
                declare struct ActiveProbe with Behaviour { ctor attach(owner: GameObject, config: ActiveProbeDef) {} }
                implements Updatable for ActiveProbe using probe { fn update() { trace.calls += 1; } }
                """);
            active.attach("active", "ActiveProbe");
        }
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        scene.attach("object", "SpriteRenderer");
        if (residentFixture) {
            write("src/probe/mod.barrel", "pub struct ResidentProbe; pub rom ResidentProbeDef; pub struct OtherProbe; pub rom OtherProbeDef; pub struct Trace; pub global trace;");
            write("src/probe/main.pbs", """
                    import { Behaviour, GameObject, SpriteRenderer, create_sprite_renderer_explicit } from @core:scene/arena;
                    import { Vec2 } from @core:math;
                    import { SceneRef } from @sdk:scene;
                    import { Updatable, Blitable } from @core:scene;
                    import { Composer } from @sdk:composer;
                    declare struct Trace(pub mut retiredUpdates: int, pub mut otherUpdates: int, pub mut renderer: optional SpriteRenderer) { ctor make() { this.retiredUpdates=0; this.otherUpdates=0; this.renderer=none; } } declare global trace: Trace = new Trace.make();
                    [Behaviour(name="OtherProbe")] rom OtherProbeDef {}
                    declare struct OtherProbe with Behaviour { ctor attach(owner: GameObject, settings: OtherProbeDef) {} }
                    implements Updatable for OtherProbe using actor { fn update() { trace.otherUpdates += 1; } }
                    [Behaviour(name="ResidentProbe")] rom ResidentProbeDef { [BehaviourRef(target="SpriteRenderer")] renderer: int; }
                    declare struct ResidentProbe with Behaviour(pub owner: GameObject, pub mut renderer: optional SpriteRenderer, pub mut sibling: optional SpriteRenderer, pub mut age: int) {
                        ctor attach(owner: GameObject, settings: ResidentProbeDef) { this.owner=owner; this.renderer=none; this.sibling=none; this.age=0; }
                    }
                    implements Updatable for ResidentProbe using actor { fn update() {
                        actor.age += 1;
                        trace.retiredUpdates += 1;
                        if let renderer=actor.renderer {
                            trace.renderer = some(renderer);
                            if actor.age == 1 { let created=create_sprite_renderer_explicit(actor.owner, 0, 0, 0, new Vec2(0.0,0.0), new Vec2(40.0,0.0), 0, 0); actor.sibling=created.renderer; }
                            if actor.age == 3 { let _image=renderer.set_image(1,1,0); }
                            if actor.age == 6 {
                                if let sibling=actor.sibling {
                                    let released=sibling.release();
                                    let replacement=create_sprite_renderer_explicit(actor.owner, 0, 0, 0, new Vec2(0.0,0.0), new Vec2(0.0,0.0), 0, 0);
                                    if released != 0 || sibling.set_image(1,0,0) == 0 { let failure=1/0; }
                                    if let value=replacement.renderer { let _released=value.release(); }
                                }
                            }
                        }
                        if actor.age == 2 { if let parent=actor.owner.parent { parent.transform.position_write(new Vec2(100.0,70.0)); } }
                    } }
                    implements Blitable for ResidentProbe using actor { fn blit() { let _status=Composer.emit_world_sprite(0,0,180,180,1,0,false,false,2); } }
                    """);
            scene.attach("object", "ResidentProbe");
        }
        scene.add(null, "other", "Other");
        scene.attach("other", "SpriteRenderer");
        if (residentFixture) scene.attach("other", "OtherProbe");
        for (int i = 2; i < count; i++) {
            var id = "object" + i;
            scene.add(null, id, id); scene.attach(id, "SpriteRenderer");
        }
        var mapper = new ObjectMapper();
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        if (residentFixture) {
            var palettes = metadata.withObjectProperty("output").withObjectProperty("pipeline").withArray("palettes");
            var second = ((com.fasterxml.jackson.databind.node.ObjectNode) palettes.get(0)).deepCopy();
            second.put("index", 1); second.put("palette_id", "resident:alternate");
            palettes.add(second);
            metadata.withArray("palette_slots").set(1, mapper.getNodeFactory().textNode("resident:alternate"));
        }
        mapper.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets").addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText())
                .put("root", "room").put("included_in_build", true);
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        var path = root.resolve("scenes/Lab.json");
        var definition = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var object = (com.fasterxml.jackson.databind.node.ObjectNode) definition.withArray("gameObjects").get(0);
        if (residentFixture) object.withObjectProperty("behaviourProperties").withObjectProperty("ResidentProbe").put("renderer", "object");
        object.putObject("transform").put("x", 100).put("y", 100);
        var renderer = object.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        renderer.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        renderer.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        renderer.put("priority", 2);
        var other = (com.fasterxml.jackson.databind.node.ObjectNode) definition.withArray("gameObjects").get(1);
        other.putObject("transform").put("x", 100).put("y", 100);
        if (residentFixture) {
            other.putObject("transform").put("x", 80).put("y", 60);
            object.putObject("transform").put("x", 20).put("y", 40);
            definition.withArray("gameObjects").remove(0);
            other.withArray("children").add(object);
        }
        var otherRenderer = other.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        otherRenderer.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "robot_s_idle");
        otherRenderer.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        otherRenderer.put("priority", 2);
        if (parented) {
            var objects = definition.withArray("gameObjects");
            object.withArray("children").add(objects.remove(1));
        }
        if (count > 2) {
            var objects = definition.withArray("gameObjects");
            for (int i = 0; i < count; i++) {
                var item = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(i);
                item.putObject("transform").put("x", 16 + (i % 24) * 24).put("y", 16 + (i / 24) * 20);
                var sprite = item.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
                sprite.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
                sprite.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
                sprite.put("priority", 2);
            }
        }
        if (reverse) { var objects = definition.withArray("gameObjects"); objects.add(objects.remove(0)); }
        definition.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(path.toFile(), definition);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", (nativeScene ? "import { NativeScene } from @core:scene/native;\n" : "") + """
                import { LiveScene } from @core:scene;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { scene_binder } from @core:scene/bindings;
                import { Composer } from @sdk:composer;
                declare struct VisualState(pub mut live: optional LiveScene) { ctor make() { this.live = none; } }
                declare global visual: VisualState = new VisualState.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader();
                    visual.live = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true));
                }
                [Frame] fn frame() -> void { if let scene = visual.live { scene.advance(); } Composer.set_camera(3, 5); }
                """ + ("1".equals(System.getenv("SPATIAL_FORCE_CALLBACK"))
                ? "\n[BeforePause] fn benchmark_pause() -> void {}\n" : ""));
        if (residentFixture) write("src/main.pbs", """
                import { LiveScene, ScenePhase } from @core:scene;
                import { LiveBehaviour, GameObject, ObjectBehaviours } from @core:scene/arena;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { scene_binder } from @core:scene/bindings;
                import { Composer } from @sdk:composer;
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { trace } from @lifecycle:probe;
                declare struct VisualState(pub mut live: optional LiveScene, pub mut age: int, pub mut parentAlias: optional GameObject, pub mut childTicket: long, pub mut parentTicket: long) { ctor make() { this.live=none; this.age=0; this.parentAlias=none; this.childTicket=-1 as long; this.parentTicket=-1 as long; } }
                declare global visual: VisualState = new VisualState.make();
                [Init] fn init() -> void { install_scene_bank_loader(); visual.live=some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true)); }
                [Frame] fn frame() -> void {
                    Composer.set_background(Color.rgb(0 as long,0 as long,0 as long));
                    if let scene=visual.live {
                        scene.advance();
                        if scene.state() == ScenePhase.Unloaded { Gfx.fill_rect(620,72,1,1,Color.rgb(1 as long,0 as long,0 as long)); }
                        if scene.state() == ScenePhase.Active {
                            visual.age += 1;
                            if let slot=scene.arena.find_behaviour("object", "SpriteRenderer") {
                                if visual.age == 3 { slot.set_enabled(false); }
                                if visual.age == 4 { slot.set_enabled(true); }
                            }
                            if visual.age == 5 { if let parent=scene.arena.find_object("other") { parent.set_active(false); } }
                            if visual.age == 6 { if let parent=scene.arena.find_object("other") { parent.set_active(true); } }
                            if let parent=scene.arena.find_object("other") {
                                if visual.age == 7 { parent.set_active(false); }
                                if visual.age == 8 { parent.set_active(true); }
                            }
                            if let object=scene.arena.find_object("object") {
                                let local = object.transform.position_read();
                                if local.x == 20.0 && local.y == 40.0 { Gfx.fill_rect(620,48,1,1,Color.rgb(0 as long,255 as long,0 as long)); }
                                else { Gfx.fill_rect(620,48,1,1,Color.rgb(255 as long,0 as long,0 as long)); }
                            }
                            if visual.age == 9 { if let object=scene.arena.find_object("object") { object.retire(); } }
                            if visual.age == 14 { scene.unload(); }
                        }
                    }
                    Gfx.fill_rect(620,60,1,1,Color.rgb(visual.age as long,trace.otherUpdates as long,trace.retiredUpdates as long));
                    Composer.set_camera(3,5);
                }
                """);
        if (withActive) { write("src/main.pbs", """
            import { NativeScene } from @core:scene/native;
            import { LiveScene, ScenePhase } from @core:scene;
            import { install_scene_bank_loader } from @core:scene/bank_loader;
            import { scene_binder } from @core:scene/bindings;
            import { trace } from @lifecycle:active;
            import { Composer } from @sdk:composer; import { Gfx } from @sdk:gfx; import { Color } from @core:color;
            import { Vec2 } from @core:math;
            declare struct State(pub mut active: optional LiveScene, pub mut loading: optional LiveScene, pub mut started: bool, pub mut age: int, pub mut marker: int) { ctor make() { this.active=none; this.loading=none; this.started=false; this.age=0; this.marker=0; } }
            declare global state: State = new State.make();
            [Init] fn init() -> void { install_scene_bank_loader(); state.active=some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true)); }
            [Frame] fn frame() -> void {
                if let active=state.active { active.advance(); active.update(); active.blit();
                    if active.state() == ScenePhase.Active && !state.started { state.started=true; state.loading=some(new LiveScene.make(assets.generated.scenePlay.initial[1], scene_binder(), true)); }
                }
                if let loading=state.loading {
                    loading.advance();
                    if loading.state() == ScenePhase.Active {
                        state.age += 1;
                        if state.age == 2 {
                            if let object = loading.arena.find_object("object") {
                                object.transform.position_write(new Vec2(120.0, 100.0));
                                if object.transform.position_read().x == 120.0 { state.marker = 1; } else { state.marker = 200; }
                            } else { state.marker = 201; }
                        }
                        if state.age == 45 { loading.unload(); }
                    }
                    if loading.state() == ScenePhase.Unloaded && state.marker == 1 { state.marker = 2; }
                }
                Gfx.fill_rect(620,48,1,1,Color.rgb((trace.calls % 200) as long,0,0));
                Gfx.fill_rect(620,60,1,1,Color.rgb(state.marker as long,0,0)); Composer.set_camera(3,5);
            }
            """); }
        play(session -> {
            if (residentFixture) {
                int retiredUpdates = -1, previousOther = -1, checked = 0;
                boolean unloaded = false;
                for (int i = 0; i < 120 && !unloaded; i++) {
                    var frameOutcome = session.advance(1, ignored -> {});
                    assertEquals(AutomationOutcome.Kind.SUCCEEDED, frameOutcome.kind(), frameOutcome.toString());
                    assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                    var frame = ImageIO.read(new ByteArrayInputStream(frameOutcome.capture().png()));
                    int marker = frame.getRGB(620, 60), age = (marker >> 16) & 255;
                    int otherUpdates = (marker >> 8) & 255, currentRetired = marker & 255;
                    if (age >= 4 && age <= 9) {
                        boolean visible = false;
                        for (int y = 105; y < 137; y++) for (int x = 117; x < 149; x++) visible |= (frame.getRGB(x, y) & 0x00ffffff) != 0;
                        assertEquals(age != 4 && age != 6 && age != 8, visible, "renderer and parent activation at age " + age);
                    }
                    if (age == 9) { retiredUpdates = currentRetired; previousOther = otherUpdates; }
                    if (age >= 10 && age <= 13) {
                        assertEquals(retiredUpdates, currentRetired, "retired behaviour must not update");
                        assertEquals(previousOther + 1, otherUpdates, "other behaviour keeps updating");
                        previousOther = otherUpdates;
                        boolean retiredVisible = false, otherVisible = false;
                        for (int y = 105; y < 137; y++) for (int x = 117; x < 149; x++) retiredVisible |= (frame.getRGB(x, y) & 0x00ffffff) != 0;
                        for (int y = 65; y < 97; y++) for (int x = 97; x < 129; x++) otherVisible |= (frame.getRGB(x, y) & 0x00ffffff) != 0;
                        assertFalse(retiredVisible, "retired sprite must stay absent");
                        assertTrue(otherVisible, "other sprite must keep rendering");
                        checked++;
                    }
                    if (((frame.getRGB(620, 72) >> 16) & 255) == 1 && checked == 4) {
                        for (int y = 65; y < 97; y++) for (int x = 97; x < 129; x++)
                            assertEquals(0, frame.getRGB(x, y) & 0x00ffffff, "unload releases the other sprite");
                        unloaded = true;
                    }
                }
                assertTrue(unloaded, "retirement frames and unload must complete");
                return;
            }
            if (withActive) {
                boolean visible = false, lookupAndMutation = false, activeUpdates = false, unloaded = false;
                for (int i = 0; i < 120 && !unloaded; i++) {
                    var frameOutcome = session.advance(1, ignored -> {});
                    assertEquals(AutomationOutcome.Kind.SUCCEEDED, frameOutcome.kind());
                    assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                    var frame = ImageIO.read(new ByteArrayInputStream(frameOutcome.capture().png()));
                    int marker = (frame.getRGB(620, 60) >> 16) & 255;
                    assertTrue(marker < 200, "Authored lookup or mutation failed: " + marker);
                    activeUpdates |= ((frame.getRGB(620, 48) >> 16) & 255) > 0;
                    if (marker == 1) {
                        lookupAndMutation = true;
                        for (int y = 95; y < 127; y++) for (int x = 97; x < 129; x++)
                            visible |= (frame.getRGB(x, y) & 0x00ffffff) != 0;
                    }
                    unloaded = marker == 2;
                }
                assertTrue(visible, "Native sprites should be visible during loading fixture");
                assertTrue(lookupAndMutation, "Object lookup and transform mutation should succeed");
                assertTrue(activeUpdates, "The active scene Updatable should run during loading");
                assertTrue(unloaded, "The authored scene should unload");
                return;
            }
            var outcome = session.advance(80, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind());
            assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            boolean visible = false;
            int left = residentFixture ? 217 : 97;
            for (int y = 95; y < 127; y++) for (int x = left; x < left + 32; x++)
                visible |= (image.getRGB(x, y) & 0x00ffffff) != 0;
            if (residentFixture) assertFalse(visible, "unloaded scene must release the other sprite");
            else assertTrue(visible, "SpriteRenderer must paint the resident glyph");
            if (residentFixture) {
                boolean retiredVisible = false;
                for (int y = 95; y < 127; y++) for (int x = 97; x < 129; x++)
                    retiredVisible |= (image.getRGB(x, y) & 0x00ffffff) != 0;
                assertFalse(retiredVisible, "retired SpriteRenderer must stay absent");
            }
        });
    }

    void rendererMutationFixture(boolean nativeScene, boolean reverse, int count, boolean parented) throws Exception {
        rendererMutationFixture(nativeScene, reverse, count, parented, false);
    }

    void rendererMutationFixture(boolean nativeScene, boolean reverse, int count, boolean parented, boolean lifecycle) throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        scene.attach("object", "SpriteRenderer");
        write("src/probe/mod.barrel", "pub struct Mutator; pub rom MutatorDef; pub struct Later; pub rom LaterDef; pub struct MutationState; pub global state;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject, Arena, ObjectBehaviours } from @core:scene/arena;
                import { Blitable } from @core:scene;
                [Behaviour(name="Mutator")] rom MutatorDef {}
                [Behaviour(name="Later")] rom LaterDef {}
                declare struct Later with Behaviour(pub owner: GameObject) {
                    ctor attach(owner: GameObject, config: LaterDef) { this.owner = owner; }
                }
                implements Blitable for Later using actor { fn blit() { state.later += 1; } }
                declare struct MutationState(pub mut target: optional Arena, pub mut original: optional ObjectBehaviours, pub mut calls: int, pub mut phase: int, pub mut later: int) {
                    ctor make() { this.target = none; this.original = none; this.calls = 0; this.phase = 0; this.later = 0; }
                }
                declare global state: MutationState = new MutationState.make();
                fn illegal_slots(group: ObjectBehaviours) { let slots = group.slots; }
                declare struct Mutator with Behaviour(pub owner: GameObject) {
                    ctor attach(owner: GameObject, config: MutatorDef) { this.owner = owner; }
                }
                implements Blitable for Mutator using actor {
                    fn blit() {
                        state.calls += 1;
                        if let arena = state.target { if let group = arena.attached[0] { if let slot = group.slots[0] {
                            if slot.name == "SpriteRenderer" {
                                if state.phase == 0 { if let original = arena.attached[1] {
                                    state.original = some(original); group.slots[2] = slot; slot.enable_paint_tracking(); arena.attached[1] = group; state.phase = 1; arena.blit();
                                } }
                                else if state.phase == 1 && state.calls >= 6 { if let original = state.original {
                                    slot.disable_paint_tracking(); arena.attached[1] = original; state.phase = 2;
                                } }
                                else if state.phase == 2 && state.calls >= 8 {
                                    slot.enable_paint_tracking(); arena.attached[1] = group; state.phase = 3;
                                }
                            }
                        } } }
                    }
                }
                """);
        if (lifecycle) {
            var probePath = root.resolve("src/probe/main.pbs");
            var source = Files.readString(probePath);
            source = source.replace("fn illegal_slots(group: ObjectBehaviours) { let slots = group.slots; }", "");
            int begin = source.indexOf("                implements Blitable for Mutator using actor {");
            if (begin < 0) begin = source.indexOf("implements Blitable for Mutator using actor {");
            assertTrue(begin >= 0);
            Files.writeString(probePath, source.substring(0, begin)
                    + "implements Blitable for Mutator using actor { fn blit() { state.calls += 1; } }\n");
        }
        scene.attach("object", "Mutator");
        scene.attach("object", "Later");

        scene.add(null, "other", "Other");
        scene.attach("other", "SpriteRenderer");
        for (int i = 2; i < count; i++) {
            var id = "object" + i;
            scene.add(null, id, id); scene.attach(id, "SpriteRenderer");
        }
        var mapper = new ObjectMapper();
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        mapper.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets").addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText())
                .put("root", "room").put("included_in_build", true);
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        var path = root.resolve("scenes/Lab.json");
        var definition = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var object = (com.fasterxml.jackson.databind.node.ObjectNode) definition.withArray("gameObjects").get(0);
        object.putObject("transform").put("x", 100).put("y", 100);
        var renderer = object.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        renderer.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        renderer.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        renderer.put("priority", 2);
        var other = (com.fasterxml.jackson.databind.node.ObjectNode) definition.withArray("gameObjects").get(1);
        other.putObject("transform").put("x", 100).put("y", 100);
        var otherRenderer = other.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        otherRenderer.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "robot_s_idle");
        otherRenderer.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        otherRenderer.put("priority", 2);
        if (parented) {
            var objects = definition.withArray("gameObjects");
            object.withArray("children").add(objects.remove(1));
        }
        if (count > 2) {
            var objects = definition.withArray("gameObjects");
            for (int i = 0; i < count; i++) {
                var item = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(i);
                item.putObject("transform").put("x", 16 + (i % 24) * 24).put("y", 16 + (i / 24) * 20);
                var sprite = item.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
                sprite.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
                sprite.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
                sprite.put("priority", 2);
            }
        }
        if (reverse) { var objects = definition.withArray("gameObjects"); objects.add(objects.remove(0)); }
        definition.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(path.toFile(), definition);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", (nativeScene ? "import { NativeScene } from @core:scene/native;\n" : "") + """
                import { LiveScene } from @core:scene;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { scene_binder } from @core:scene/bindings;
                import { Composer } from @sdk:composer;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                import { state } from @lifecycle:probe;
                declare struct VisualState(pub mut live: optional LiveScene) { ctor make() { this.live = none; } }
                declare global visual: VisualState = new VisualState.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader();
                    visual.live = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true));
                }
                [Frame] fn frame() -> void {
                    if let scene = visual.live {
                        state.target = some(scene.arena); scene.advance();
                        if let group = scene.arena.group_at(0 as long) { if let slot = group.slot_at(0 as long) {
                            Gfx.fill_rect(620, 48, 1, 1, Color.rgb((state.calls % 100) as long, (slot.paintCalls % 100) as long, (state.phase + state.later * 10) as long));
                        } }
                    }
                    Composer.set_camera(3, 5);
                }
                """);
        if (lifecycle) {
            write("src/main.pbs", """
                    import { NativeScene } from @core:scene/native;
                    import { LiveScene, ScenePhase } from @core:scene;
                    import { install_scene_bank_loader } from @core:scene/bank_loader;
                    import { scene_binder } from @core:scene/bindings;
                    import { Composer } from @sdk:composer;
                    import { Gfx } from @sdk:gfx;
                    import { Color } from @core:color;
                    import { state } from @lifecycle:probe;
                    declare struct VisualState(pub mut live: optional LiveScene, pub mut iteration: int, pub mut age: int) {
                        ctor make() { this.live = none; this.iteration = 0; this.age = 0; }
                    }
                    declare global visual: VisualState = new VisualState.make();
                    [Init] fn init() -> void {
                        install_scene_bank_loader();
                        visual.live = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true));
                    }
                    [Frame] fn frame() -> void {
                        if let scene = visual.live {
                            state.target = some(scene.arena);
                            scene.advance();
                            if scene.state() == ScenePhase.Ready || scene.state() == ScenePhase.Active {
                                visual.age += 1;
                                if visual.iteration < 3 && visual.age == 6 { scene.unload(); }
                            }
                            if scene.state() == ScenePhase.Unloaded {
                                state.target = none; state.original = none; state.phase = 0;
                                state.calls = 0; state.later = 0;
                                visual.iteration += 1; visual.age = 0;
                                visual.live = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true));
                            }
                        }
                        Gfx.fill_rect(620, 48, 1, 1, Color.rgb(visual.iteration as long, visual.age as long, (state.calls % 256) as long));
                        Composer.set_camera(3, 5);
                    }
                    """);
        }
        if (!lifecycle) {
            owner.assertStructuralMutationRejected();
            return;
        }
        play(session -> {
            var outcome = session.advance(80, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind());
            assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            boolean visible = false;
            for (int y = 95; y < 127; y++) for (int x = 97; x < 129; x++)
                visible |= (image.getRGB(x, y) & 0x00ffffff) != 0;
            assertTrue(visible, "SpriteRenderer must paint the resident glyph");
            if (lifecycle) assertEquals(3, (image.getRGB(620, 48) >>> 16) & 0xff, "three reloads completed");
        });
    }

}
