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

@Tag("integration")
class PbsArenaLifecycleInstalledRuntimeTest {
    @TempDir Path root;

    @Test void preparedUpdatablesRespectOrderActivationRetirementAndCleanup() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        write("src/probe/mod.barrel", "pub struct UpdateProbe; pub rom UpdateProbeDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Updatable } from @core:scene;
                [Behaviour(name="UpdateProbe")] rom UpdateProbeDef { [Field(initial=1)] role: int; }
                declare struct Trace(pub mut calls: int, pub mut disableFirst: bool); declare global trace: Trace = new Trace(0, false);
                declare struct UpdateProbe with Behaviour(pub owner: GameObject, pub role: int) {
                    ctor attach(owner: GameObject, config: UpdateProbeDef) { this.owner = owner; this.role = config.role; }
                }
                implements Updatable for UpdateProbe using probe { fn update() {
                    trace.calls = trace.calls * 10 + probe.role;
                    if probe.role == 1 && trace.disableFirst { probe.owner.set_active(false); }
                } }
                """);
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "first", "First");
        scene.attach("first", "UpdateProbe");
        scene.add(null, "empty", "Empty");
        scene.add(null, "second", "Second");
        scene.attach("second", "UpdateProbe");
        var mapper = new ObjectMapper();
        var path = root.resolve("scenes/Lab.json");
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var objects = doc.withArray("gameObjects");
        ((com.fasterxml.jackson.databind.node.ObjectNode) objects.get(0)).withObjectProperty("behaviourProperties").withObjectProperty("UpdateProbe").put("role", 1);
        ((com.fasterxml.jackson.databind.node.ObjectNode) objects.get(2)).withObjectProperty("behaviourProperties").withObjectProperty("UpdateProbe").put("role", 2);
        mapper.writeValue(path.toFile(), doc);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase } from @core:scene;
                import { Arena } from @core:scene/arena;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct TestScenes(pub mut a: optional LiveScene, pub mut b: optional LiveScene) { ctor make() { this.a = none; this.b = none; } }
                declare global testScenes: TestScenes = new TestScenes.make();
                declare global done: bool = false;
                declare global resultMarker: int = 0;
                [Init] fn init() -> void {
                    let definition = assets.generated.scenePlay.initial[0];
                    testScenes.a = some(new LiveScene.make(definition, scene_binder(), true));
                    testScenes.b = some(new LiveScene.make(definition, scene_binder(), true));
                }
                [Frame] fn frame() -> void {
                    if done { Gfx.fill_rect(100, 16, 8, 8, Color.rgb(resultMarker as long, 0, 0)); return; }
                    if let live = testScenes.a { if let secondary = testScenes.b {
                    live.advance(); secondary.advance();
                    if live.state() != ScenePhase.Active || secondary.state() != ScenePhase.Active { return; }
                    done = true;
                    let arena = live.arena;
                    let bindings = scene_binder().assemblies(3 as long, 0 as long, 0 as long);
                    let passed = !arena.failure.hasSome();
                    live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                    if let group = arena.group_at(0 as long) { if let added = bindings.arena.attach_to(group.owner, 0 as long) {
                        if let slot = added.slot_at(0 as long) { slot.set_enabled(false); } else { passed = false; }
                        let foreign = secondary.arena;
                        passed = passed && foreign.register_update_group(added) == (-1 as long);
                        let _foreignCleaned = foreign.cleanup();
                        let registration = arena.register_update_group(added);
                        live.advance(); trace.calls = 0; arena.update();
                        passed = passed && registration >= (0 as long) && trace.calls == 12;
                        if let slot = added.slot_at(0 as long) { slot.set_enabled(true); } else { passed = false; }
                        live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 121;
                        passed = passed && arena.register_update_group(added) == (-1 as long);
                        passed = passed && arena.unregister_update_group(registration);
                        let reused = arena.register_update_group(added);
                        passed = passed && reused >= (0 as long) && reused != registration;
                        passed = passed && !arena.unregister_update_group(registration);
                        passed = passed && arena.unregister_update_group(reused);
                        trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                    } else { passed = false; } } else { passed = false; }
                    trace.disableFirst = true; trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                    trace.disableFirst = false; trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                    live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 2;
                    if let owner = arena.find_object("first") { owner.set_active(true); } else { passed = false; }
                    live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                    if let first = arena.find_behaviour("first", "UpdateProbe") { if let second = arena.find_object("second") {
                        for i: int from 0 until 16 {
                            first.set_enabled(false); second.set_active(false); live.advance();
                            trace.calls = 0; arena.update(); passed = passed && trace.calls == 0;
                            first.set_enabled(true); second.set_active(true); live.advance();
                            trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                        }
                        // Repeated boundaries preserve coalesced requests.
                        live.advance(); live.advance();
                        first.set_enabled(false);
                        second.set_active(false);
                        live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 0;
                        first.set_enabled(true); second.set_active(true); live.advance();
                        live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                        first.set_enabled(false); second.set_active(false);
                        trace.calls = 0; arena.update(); passed = passed && trace.calls == 12;
                        live.advance(); trace.calls = 0; arena.update(); passed = passed && trace.calls == 0;
                        first.set_enabled(true); second.set_active(true); live.advance();
                        if let owner = arena.find_object("first") { owner.retire(); } else { passed = false; }
                        trace.calls = 0; arena.update(); passed = passed && trace.calls == 2;
                        for i: int from 0 until 3 {
                            live.advance(); trace.calls = 0; arena.update();
                            passed = passed && trace.calls == 2;
                        }
                    } else { passed = false; } } else { passed = false; }
                    let cleaned = arena.cleanup(); trace.calls = 0; arena.update();
                    passed = passed && cleaned == 0 && trace.calls == 0;
                    let marker = 0; if passed { marker = 1; } resultMarker = marker;
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(marker as long, 0, 0));
                    } }
                }
                """);
        play(session -> {
            var outcome = session.advance(60, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
            assertEquals(1, ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255);
        });
    }

    @Test void preparedPaintersRespectOrderActivationRetirementAndCleanup() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        write("src/probe/mod.barrel", "pub struct UpdateProbe; pub rom UpdateProbeDef; pub struct Trace; pub global trace; pub struct Sibling; pub rom SiblingDef;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject, Arena } from @core:scene/arena;
                import { Blitable } from @core:scene;
                [Behaviour(name="UpdateProbe")] rom UpdateProbeDef { [Field(initial=1)] role: int; }
                declare struct Trace(pub mut calls: int, pub mut disableFirst: bool, pub mut retireFirst: bool, pub mut cleanupArena: optional Arena) {
                    ctor make() { this.calls = 0; this.disableFirst = false; this.retireFirst = false; this.cleanupArena = none; }
                } declare global trace: Trace = new Trace.make();
                declare struct UpdateProbe with Behaviour(pub owner: GameObject, pub role: int) {
                    ctor attach(owner: GameObject, config: UpdateProbeDef) { this.owner = owner; this.role = config.role; }
                }
                implements Blitable for UpdateProbe using probe { fn blit() {
                    trace.calls = trace.calls * 10 + probe.role;
                    if probe.role == 1 && trace.disableFirst { probe.owner.set_active(false); }
                    if probe.role == 1 && trace.retireFirst { probe.owner.retire(); }
                    if probe.role == 1 { if let arena = trace.cleanupArena { trace.cleanupArena = none; let _status = arena.cleanup(); } }
                } }
                [Behaviour(name="Sibling")] rom SiblingDef {}
                declare struct Sibling with Behaviour(pub owner: GameObject) {
                    ctor attach(owner: GameObject, config: SiblingDef) { this.owner = owner; }
                }
                implements Blitable for Sibling using probe { fn blit() { trace.calls = trace.calls * 10 + 3; } }
                """);
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "first", "First");
        scene.attach("first", "UpdateProbe");
        scene.attach("first", "Sibling");
        scene.add(null, "empty", "Empty");
        scene.add(null, "second", "Second");
        scene.attach("second", "UpdateProbe");
        var mapper = new ObjectMapper();
        var path = root.resolve("scenes/Lab.json");
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var objects = doc.withArray("gameObjects");
        ((com.fasterxml.jackson.databind.node.ObjectNode) objects.get(0)).withObjectProperty("behaviourProperties").withObjectProperty("UpdateProbe").put("role", 1);
        ((com.fasterxml.jackson.databind.node.ObjectNode) objects.get(2)).withObjectProperty("behaviourProperties").withObjectProperty("UpdateProbe").put("role", 2);
        mapper.writeValue(path.toFile(), doc);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase } from @core:scene;
                import { Arena } from @core:scene/arena;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct TestScenes(pub mut a: optional LiveScene, pub mut b: optional LiveScene) { ctor make() { this.a = none; this.b = none; } }
                declare global testScenes: TestScenes = new TestScenes.make();
                declare global done: bool = false;
                declare global resultMarker: int = 0;
                [Init] fn init() -> void {
                    let definition = assets.generated.scenePlay.initial[0];
                    testScenes.a = some(new LiveScene.make(definition, scene_binder(), true));
                    testScenes.b = some(new LiveScene.make(definition, scene_binder(), true));
                }
                [Frame] fn frame() -> void {
                    if done { Gfx.fill_rect(100, 16, 8, 8, Color.rgb(resultMarker as long, 0, 0)); return; }
                    if let live = testScenes.a { if let secondary = testScenes.b {
                    live.advance(); secondary.advance();
                    if live.state() != ScenePhase.Active || secondary.state() != ScenePhase.Active { return; }
                    done = true;
                    let arena = live.arena;
                    let bindings = scene_binder().assemblies(3 as long, 0 as long, 0 as long);
                    let passed = !arena.failure.hasSome();
                    live.advance(); trace.calls = 0; arena.blit(); passed = passed && trace.calls == 132;
                    if let first = arena.find_behaviour("first", "UpdateProbe") {
                        first.enable_paint_tracking(); trace.calls = 0; arena.blit();
                        passed = passed && trace.calls == 132 && first.paintCalls == 1;
                        first.disable_paint_tracking();
                    } else { passed = false; }
                    trace.disableFirst = true; trace.calls = 0; arena.blit(); passed = passed && trace.calls == 132;
                    trace.disableFirst = false; trace.calls = 0; arena.blit(); passed = passed && trace.calls == 132;
                    live.advance(); trace.calls = 0; arena.blit(); passed = passed && trace.calls == 2;
                    if let owner = arena.find_object("first") { owner.set_active(true); } else { passed = false; }
                    live.advance(); trace.calls = 0; arena.blit(); passed = passed && trace.calls == 132;
                    if let first = arena.find_behaviour("first", "UpdateProbe") { if let second = arena.find_object("second") {
                        first.set_enabled(false); second.set_active(false);
                        trace.calls = 0; arena.blit(); passed = passed && trace.calls == 132;
                        live.advance(); trace.calls = 0; arena.blit(); passed = passed && trace.calls == 3;
                        first.set_enabled(true); second.set_active(true); live.advance();
                        trace.retireFirst = true; trace.calls = 0; arena.blit(); passed = passed && trace.calls == 132;
                        trace.retireFirst = false; trace.calls = 0; arena.blit(); passed = passed && trace.calls == 2;
                        for i: int from 0 until 3 {
                            live.advance(); trace.calls = 0; arena.blit();
                            passed = passed && trace.calls == 2;
                        }
                    } else { passed = false; } } else { passed = false; }
                    let cleaned = arena.cleanup(); trace.calls = 0; arena.blit();
                    passed = passed && cleaned == 0 && trace.calls == 0;
                    let fresh = secondary.arena; secondary.advance();
                    trace.cleanupArena = some(fresh); trace.calls = 0; fresh.blit();
                    passed = passed && trace.calls == 13;
                    let marker = 0; if passed { marker = 1; } resultMarker = marker;
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(marker as long, 0, 0));
                    } }
                }
                """);
        play(session -> {
            var outcome = session.advance(60, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
            assertEquals(1, ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255);
        });
    }

    @Test void dynamicPaintReentryKeepsTicketIndicesAfterPruning() throws Exception { dynamicPaintOrder(false); }
    @Test void dynamicPaintUsesRequestOrderWhenPreparationFinishesOutOfOrder() throws Exception { dynamicPaintOrder(true); }

    private void dynamicPaintOrder(boolean reversePreparation) throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace; pub fn factory(role: int) -> DynamicFactory;");
        write("src/probe/main.pbs", """
                import { Behaviour, BehaviourRef, GameObject, GameObjectDef, DynamicFactory, BindingIssue, ObjectBehaviours, LiveBehaviour, ArenaAssembly } from @core:scene/arena;
                import { Blitable, Preparable, LiveScene, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                [Behaviour(name="Probe")] rom ProbeDef { [Field(initial=1)] role: int; }
                declare struct Trace(pub mut scene: optional LiveScene, pub mut trigger: bool, pub mut fail: bool, pub mut pending: bool, pub mut calls: int) {
                    ctor make() { this.scene = none; this.trigger = false; this.fail = false; this.pending = false; this.calls = 0; }
                }
                declare global trace: Trace = new Trace.make();
                declare struct Probe with Behaviour(pub owner: GameObject, pub role: int) {
                    ctor attach(owner: GameObject, config: ProbeDef) { this.owner = owner; this.role = config.role; }
                }
                implements Preparable for Probe using actor { fn prepare() -> int {
                    if actor.role == 3 && trace.pending { if trace.fail { return -1; } return STAGE_PENDING; }
                    return STAGE_COMPLETE;
                } }
                implements Blitable for Probe using actor { fn blit() {
                    trace.calls = trace.calls * 10 + actor.role;
                    if actor.role == 1 && trace.trigger {
                        trace.trigger = false; trace.fail = true;
                        if let scene = trace.scene { scene.advance(); scene.advance(); }
                    }
                } }
                declare struct Factory(pub role: int, pub assembly: ArenaAssembly) {}
                implements DynamicFactory for Factory using f {
                    fn claim() -> bool { return true; }
                    fn validate(record: GameObjectDef) -> optional BindingIssue { return none; }
                    fn attach(owner: GameObject) -> optional ObjectBehaviours { return f.assembly.attach_to(owner, (f.role - 1) as long); }
                    fn link(record: GameObjectDef) -> optional BindingIssue { return none; }
                    fn unlink() {}
                }
                fn factory(role: int) -> DynamicFactory {
                    let bindings = scene_binder().assemblies(3 as long, 0 as long, 0 as long);
                    let value: DynamicFactory = new Factory(role, bindings.arena); return value;
                }
                """);
        var scene = ProjectSceneFiles.create(root, "Lab");
        for (int i = 1; i <= 3; i++) { scene.add(null, "object" + i, "Object" + i); scene.attach("object" + i, "Probe"); }
        var mapper = new ObjectMapper(); var path = root.resolve("scenes/Lab.json");
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        for (int i = 0; i < 3; i++) ((com.fasterxml.jackson.databind.node.ObjectNode) doc.withArray("gameObjects").get(i)).withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", i + 1);
        mapper.writeValue(path.toFile(), doc);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { LiveScene, ScenePhase } from @core:scene;
                import { DynamicTicket, DYNAMIC_ACTIVE } from @core:scene/arena;
                import { scene_binder } from @core:scene/bindings;
                import { trace, factory } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                declare struct State(pub mut phase: int, pub mut a: optional DynamicTicket, pub mut b: optional DynamicTicket) {
                    ctor make() { this.phase = 0; this.a = none; this.b = none; }
                }
                declare global state: State = new State.make();
                [Init] fn init() -> void { trace.scene = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true)); }
                [Frame] fn frame() -> void {
                    if let scene = trace.scene {
                        if state.phase < 3 { scene.advance(); }
                        if state.phase == 0 && scene.state() == ScenePhase.Active {
                            if let a = scene.arena.find_object("object1") { a.set_active(false); }
                            if let b = scene.arena.find_object("object2") { b.set_active(false); }
                            if let c = scene.arena.find_object("object3") { c.set_active(false); }
                            state.phase = 1;
                        } else if state.phase == 1 {
                            trace.pending = true;
                            let _pending = scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[2], none, factory(3));
                            state.a = some(scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[0], none, factory(1)));
                            state.b = some(scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[1], none, factory(2)));
                            state.phase = 2;
                        } else if state.phase == 2 {
                            if let a = state.a { if let b = state.b { if a.state() == DYNAMIC_ACTIVE && b.state() == DYNAMIC_ACTIVE {
                                SCENARIO
                            } } }
                        }
                    }
                    let status = 0; let issue = 0; if let a = state.a { status = a.state(); if let problem = a.failure() { if problem.field == "entity" { issue = 1; } else if problem.field == "factory or arena" { issue = 2; } else if problem.field == "construct" { issue = 3; } else if problem.field == "prepare" { issue = 4; } else if problem.field == "update registration" { issue = 5; } else if problem.field == "parent" { issue = 6; } else if problem.field == "initialize" { issue = 7; } else { issue = 8; } } }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(state.phase as long, status as long, issue as long));
                }
                """.replace("SCENARIO", reversePreparation
                ? "state.phase = 3; trace.pending = false; scene.advance(); trace.calls = 0; scene.arena.blit(); if trace.calls == 312 { state.phase = 4; } else { state.phase = 200; }"
                : "state.phase = 3; trace.calls = 0; trace.trigger = true; scene.arena.blit(); if trace.calls == 11212 { state.phase = 4; } else { state.phase = 200; }"));
        play(session -> {
            int phase = 0, status = 0, issue = 0;
            for (int i = 0; i < 120 && phase < 4; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                int pixel = ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16); phase = pixel >> 16 & 255; status = pixel >> 8 & 255; issue = pixel & 255;
            }
            assertEquals(4, phase, "ticket status " + status + " issue " + issue);
        });
    }

    @Test void dynamicGameObjectCreationDestructionAndUnload() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject, DynamicTicket, DYNAMIC_ACTIVE, DYNAMIC_DESTROYED } from @core:scene/arena;
                import { Updatable, Blitable, Cleanable, STAGE_COMPLETE, LiveScene } from @core:scene;
                import { dynamic_factory } from @core:scene/bindings;
                [Behaviour(name="Probe")] rom ProbeDef { [Field(initial=1)] role: int; }
                declare struct Trace(pub mut scene: optional LiveScene, pub mut ready: bool, pub mut phase: int,
                    pub mut hits: int, pub mut draws: int, pub mut cleanups: int, pub mut first: optional DynamicTicket, pub mut current: optional DynamicTicket) {
                    ctor make() { this.scene = none; this.ready = false; this.phase = 0; this.hits = 0; this.draws = 0; this.cleanups = 0; this.first = none; this.current = none; }
                }
                declare global trace: Trace = new Trace.make();
                declare struct Probe with Behaviour(pub owner: GameObject, pub role: int) {
                    ctor attach(owner: GameObject, config: ProbeDef) { this.owner = owner; this.role = config.role; }
                }
                implements Cleanable for Probe using actor { fn cleanup(reached: int) -> int {
                    if actor.role == 1 { trace.cleanups += 1; } return STAGE_COMPLETE;
                } }
                implements Blitable for Probe using actor { fn blit() { if actor.role == 1 { trace.draws += 1; } } }
                implements Updatable for Probe using actor { fn update() {
                    if actor.role == 1 { trace.hits += 1; return; }
                    if !trace.ready { return; }
                    if let scene = trace.scene {
                        if trace.phase == 0 {
                            // Ensure the next boundary must seal a ticket even on a clean arena.
                            scene.advance(); scene.advance();
                            let ticket = scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[1], some(actor.owner), dynamic_factory());
                            trace.first = some(ticket); trace.current = some(ticket); trace.phase = 1;
                        } else if trace.phase == 1 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_ACTIVE && trace.hits >= 3 && trace.draws >= 3 {
                                let _status = scene.arena.destroy_dynamic(ticket); trace.phase = 2;
                            } }
                        } else if trace.phase == 2 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_DESTROYED {
                                if ticket.object().hasSome() || trace.cleanups != 1 { trace.phase = 200; return; }
                                let next = scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[1], some(actor.owner), dynamic_factory());
                                trace.current = some(next); trace.phase = 3;
                            } }
                        } else if trace.phase == 3 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_ACTIVE && trace.hits >= 5 && trace.draws >= 5 {
                                if let old = trace.first { if old.object().hasSome() { trace.phase = 201; return; } }
                                scene.unload(); trace.phase = 4;
                            } }
                        }
                    }
                } }
                """);
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "controller", "Controller"); scene.attach("controller", "Probe");
        scene.add(null, "template", "Template"); scene.attach("template", "SpriteRenderer"); scene.attach("template", "Probe");
        var mapper = new ObjectMapper();
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        mapper.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets").addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText()).put("root", "room").put("included_in_build", true);
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        var path = root.resolve("scenes/Lab.json");
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var objects = doc.withArray("gameObjects");
        var controller = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(0);
        controller.withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", 0);
        var template = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(1);
        template.withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", 1);
        template.putObject("transform").put("x", 100).put("y", 100);
        var sprite = template.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        sprite.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        sprite.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        sprite.put("priority", 2);
        doc.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(path.toFile(), doc);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase } from @core:scene;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Composer } from @sdk:composer; import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                [Init] fn init() -> void { install_scene_bank_loader(); trace.scene = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true)); }
                [Frame] fn frame() -> void {
                    Composer.set_background(Color.rgb(0, 0, 0));
                    if let scene = trace.scene {
                        scene.advance();
                        if scene.state() == ScenePhase.Active && !trace.ready {
                            if let template = scene.arena.find_object("template") { template.set_active(false); trace.ready = true; }
                        }
                        if scene.state() == ScenePhase.Unloaded && trace.phase == 4 {
                            if trace.cleanups == 3 { trace.phase = 5; } else { trace.phase = 202; }
                        }
                    }
                    Gfx.fill_rect(620, 16, 8, 8, Color.rgb(trace.phase as long, 0, 0));
                    if let ticket = trace.current { Gfx.fill_rect(630, 16, 8, 8, Color.rgb(ticket.state() as long, trace.hits as long, trace.cleanups as long)); }
                }
                """);
        play(session -> {
            int phase = 0;
            int ticketState = 0, hits = 0, cleanups = 0;
            boolean sawSprite = false;
            for (int i = 0; i < 180 && phase != 5; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                var frame = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
                phase = (frame.getRGB(620, 16) >> 16) & 255;
                int diagnostic = frame.getRGB(630, 16);
                ticketState = (diagnostic >> 16) & 255; hits = (diagnostic >> 8) & 255; cleanups = diagnostic & 255;
                assertTrue(phase < 200, "Dynamic lifecycle failure at phase " + phase);
                if (phase == 1 || phase == 3) {
                    for (int y = 95; y < 130; y++) for (int x = 95; x < 130; x++)
                        if ((frame.getRGB(x, y) & 0x00ffffff) != 0) sawSprite = true;
                }
            }
            assertEquals(5, phase, "dynamic object should be cleaned during unload; ticket=" + ticketState + ", hits=" + hits + ", cleanups=" + cleanups);
            assertTrue(sawSprite, "a dynamic native sprite should be rendered");
        });
    }

    @Test void dynamicInitializationFailureCleansUpWithoutPublishing() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject, DynamicTicket, DYNAMIC_FAILED } from @core:scene/arena;
                import { Updatable, Initializable, Cleanable, STAGE_COMPLETE, LiveScene } from @core:scene;
                import { dynamic_factory } from @core:scene/bindings;
                [Behaviour(name="Probe")] rom ProbeDef { [Field(initial=1)] role: int; }
                declare struct Trace(pub mut scene: optional LiveScene, pub mut ready: bool, pub mut phase: int,
                    pub mut hits: int, pub mut hitsAtSpawn: int, pub mut cleanups: int, pub mut first: optional DynamicTicket, pub mut current: optional DynamicTicket) {
                    ctor make() { this.scene = none; this.ready = false; this.phase = 0; this.hits = 0; this.hitsAtSpawn = 0; this.cleanups = 0; this.first = none; this.current = none; }
                }
                declare global trace: Trace = new Trace.make();
                declare struct Probe with Behaviour(pub owner: GameObject, pub role: int) {
                    ctor attach(owner: GameObject, config: ProbeDef) { this.owner = owner; this.role = config.role; }
                }
                implements Initializable for Probe using actor { fn initialize() -> int { if actor.role == 1 && trace.ready { return -7; } return STAGE_COMPLETE; } }
                implements Cleanable for Probe using actor { fn cleanup(reached: int) -> int {
                    if actor.role == 1 { trace.cleanups += 1; } return STAGE_COMPLETE;
                } }
                implements Updatable for Probe using actor { fn update() {
                    if actor.role == 1 { trace.hits += 1; return; }
                    if !trace.ready { return; }
                    if let scene = trace.scene {
                        if trace.phase == 0 {
                            let ticket = scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[1], some(actor.owner), dynamic_factory());
                            trace.first = some(ticket); trace.current = some(ticket); trace.hitsAtSpawn = trace.hits; trace.phase = 1;
                        } else if trace.phase == 1 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_FAILED {
                                if ticket.object().hasSome() || trace.cleanups != 1 || trace.hits != trace.hitsAtSpawn { trace.phase = 200; return; }
                                if let issue = ticket.failure() { if issue.code != -7 || issue.field != "initialize" { trace.phase = 201; return; } }
                                else { trace.phase = 202; return; }
                                scene.unload(); trace.phase = 4;
                            } }
                        }
                    }
                } }
                """);
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "controller", "Controller"); scene.attach("controller", "Probe");
        scene.add(null, "template", "Template"); scene.attach("template", "SpriteRenderer"); scene.attach("template", "Probe");
        var mapper = new ObjectMapper();
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        mapper.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets").addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText()).put("root", "room").put("included_in_build", true);
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        var path = root.resolve("scenes/Lab.json");
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var objects = doc.withArray("gameObjects");
        var controller = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(0);
        controller.withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", 0);
        var template = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(1);
        template.withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", 1);
        template.putObject("transform").put("x", 100).put("y", 100);
        var sprite = template.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        sprite.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        sprite.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        sprite.put("priority", 2);
        doc.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(path.toFile(), doc);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase } from @core:scene;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Composer } from @sdk:composer; import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                [Init] fn init() -> void { install_scene_bank_loader(); trace.scene = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true)); }
                [Frame] fn frame() -> void {
                    Composer.set_background(Color.rgb(0, 0, 0));
                    if let scene = trace.scene {
                        scene.advance();
                        if scene.state() == ScenePhase.Active && !trace.ready {
                            if let template = scene.arena.find_object("template") { template.set_active(false); trace.ready = true; }
                        }
                        if scene.state() == ScenePhase.Unloaded && trace.phase == 4 {
                            if trace.cleanups == 2 { trace.phase = 5; } else { trace.phase = 202; }
                        }
                    }
                    Gfx.fill_rect(620, 16, 8, 8, Color.rgb(trace.phase as long, 0, 0));
                    if let ticket = trace.current { Gfx.fill_rect(630, 16, 8, 8, Color.rgb(ticket.state() as long, trace.hits as long, trace.cleanups as long)); }
                }
                """);
        play(session -> {
            int phase = 0;
            int ticketState = 0, hits = 0, cleanups = 0;
            boolean sawSprite = false;
            for (int i = 0; i < 180 && phase != 5; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                var frame = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
                phase = (frame.getRGB(620, 16) >> 16) & 255;
                int diagnostic = frame.getRGB(630, 16);
                ticketState = (diagnostic >> 16) & 255; hits = (diagnostic >> 8) & 255; cleanups = diagnostic & 255;
                assertTrue(phase < 200, "Dynamic lifecycle failure at phase " + phase);
                if (phase == 1 || phase == 3) {
                    for (int y = 95; y < 130; y++) for (int x = 95; x < 130; x++)
                        if ((frame.getRGB(x, y) & 0x00ffffff) != 0) sawSprite = true;
                }
            }
            assertEquals(5, phase, "dynamic object should be cleaned during unload; ticket=" + ticketState + ", hits=" + hits + ", cleanups=" + cleanups);
            assertFalse(sawSprite, "failed dynamic initialization must not publish the sprite");
        });
    }

    @Test void dynamicCleanupWaitsForPendingHooks() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject, DynamicTicket, DYNAMIC_ACTIVE, DYNAMIC_DESTROYED } from @core:scene/arena;
                import { Updatable, Cleanable, STAGE_COMPLETE, STAGE_PENDING, LiveScene } from @core:scene;
                import { dynamic_factory } from @core:scene/bindings;
                [Behaviour(name="Probe")] rom ProbeDef { [Field(initial=1)] role: int; }
                declare struct Trace(pub mut scene: optional LiveScene, pub mut ready: bool, pub mut phase: int,
                    pub mut hits: int, pub mut cleanups: int, pub mut pendingCleanups: int, pub mut first: optional DynamicTicket, pub mut current: optional DynamicTicket) {
                    ctor make() { this.scene = none; this.ready = false; this.phase = 0; this.hits = 0; this.cleanups = 0; this.pendingCleanups = 0; this.first = none; this.current = none; }
                }
                declare global trace: Trace = new Trace.make();
                declare struct Probe with Behaviour(pub owner: GameObject, pub role: int, pub mut cleanupAttempts: int) {
                    ctor attach(owner: GameObject, config: ProbeDef) { this.owner = owner; this.role = config.role; this.cleanupAttempts = 0; }
                }
                implements Cleanable for Probe using actor { fn cleanup(reached: int) -> int {
                    if actor.role == 1 { actor.cleanupAttempts += 1; if actor.cleanupAttempts == 1 { trace.pendingCleanups += 1; return STAGE_PENDING; } trace.cleanups += 1; } return STAGE_COMPLETE;
                } }
                implements Updatable for Probe using actor { fn update() {
                    if actor.role == 1 { trace.hits += 1; return; }
                    if !trace.ready { return; }
                    if let scene = trace.scene {
                        if trace.phase == 0 {
                            let ticket = scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[1], some(actor.owner), dynamic_factory());
                            trace.first = some(ticket); trace.current = some(ticket); trace.phase = 1;
                        } else if trace.phase == 1 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_ACTIVE && trace.hits >= 3 {
                                let _status = scene.arena.destroy_dynamic(ticket); trace.phase = 2;
                            } }
                        } else if trace.phase == 2 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_DESTROYED {
                                if ticket.object().hasSome() || trace.cleanups != 1 || trace.pendingCleanups != 1 { trace.phase = 200; return; }
                                let next = scene.arena.create_dynamic(assets.generated.scenePlay.initial[0].objects[1], some(actor.owner), dynamic_factory());
                                trace.current = some(next); trace.phase = 3;
                            } }
                        } else if trace.phase == 3 {
                            if let ticket = trace.current { if ticket.state() == DYNAMIC_ACTIVE && trace.hits >= 5 {
                                if let old = trace.first { if old.object().hasSome() { trace.phase = 201; return; } }
                                scene.unload(); trace.phase = 4;
                            } }
                        }
                    }
                } }
                """);
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "controller", "Controller"); scene.attach("controller", "Probe");
        scene.add(null, "template", "Template"); scene.attach("template", "SpriteRenderer"); scene.attach("template", "Probe");
        var mapper = new ObjectMapper();
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        mapper.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets").addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText()).put("root", "room").put("included_in_build", true);
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        var path = root.resolve("scenes/Lab.json");
        var doc = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var objects = doc.withArray("gameObjects");
        var controller = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(0);
        controller.withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", 0);
        var template = (com.fasterxml.jackson.databind.node.ObjectNode) objects.get(1);
        template.withObjectProperty("behaviourProperties").withObjectProperty("Probe").put("role", 1);
        template.putObject("transform").put("x", 100).put("y", 100);
        var sprite = template.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        sprite.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        sprite.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        sprite.put("priority", 2);
        doc.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(path.toFile(), doc);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase } from @core:scene;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Composer } from @sdk:composer; import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                [Init] fn init() -> void { install_scene_bank_loader(); trace.scene = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), true)); }
                [Frame] fn frame() -> void {
                    Composer.set_background(Color.rgb(0, 0, 0));
                    if let scene = trace.scene {
                        scene.advance();
                        if scene.state() == ScenePhase.Active && !trace.ready {
                            if let template = scene.arena.find_object("template") { template.set_active(false); trace.ready = true; }
                        }
                        if scene.state() == ScenePhase.Unloaded && trace.phase == 4 {
                            if trace.cleanups == 3 && trace.pendingCleanups == 3 { trace.phase = 5; } else { trace.phase = 202; }
                        }
                    }
                    Gfx.fill_rect(620, 16, 8, 8, Color.rgb(trace.phase as long, 0, 0));
                    if let ticket = trace.current { Gfx.fill_rect(630, 16, 8, 8, Color.rgb(ticket.state() as long, trace.hits as long, trace.cleanups as long)); }
                }
                """);
        play(session -> {
            int phase = 0;
            int ticketState = 0, hits = 0, cleanups = 0;
            boolean sawSprite = false;
            for (int i = 0; i < 180 && phase != 5; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                var frame = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
                phase = (frame.getRGB(620, 16) >> 16) & 255;
                int diagnostic = frame.getRGB(630, 16);
                ticketState = (diagnostic >> 16) & 255; hits = (diagnostic >> 8) & 255; cleanups = diagnostic & 255;
                assertTrue(phase < 200, "Dynamic lifecycle failure at phase " + phase);
                if (phase == 1 || phase == 3) {
                    for (int y = 95; y < 130; y++) for (int x = 95; x < 130; x++)
                        if ((frame.getRGB(x, y) & 0x00ffffff) != 0) sawSprite = true;
                }
            }
            assertEquals(5, phase, "dynamic object should be cleaned during unload; ticket=" + ticketState + ", hits=" + hits + ", cleanups=" + cleanups);
            assertTrue(sawSprite, "a dynamic native sprite should be rendered");
        });
    }

    @Test void constructionLookupKeepsPublicArenasIsolatedDuringReentry() throws Exception {
        project("{\"scenes\":[{\"name\":\"A\",\"loaded\":true},{\"name\":\"B\",\"loaded\":true}]}");
        var firstScene = ProjectSceneFiles.create(root, "A");
        firstScene.add(null, "a", "A");
        ProjectSceneFiles.create(root, "B").add(null, "b", "B");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct State; pub global state;");
        write("src/probe/main.pbs", """
                import { LiveScene, Initializable, STAGE_COMPLETE } from @core:scene;
                import { ArenaLow, Behaviour, GameObject } from @core:scene/arena;
                declare struct State(pub mut first: optional LiveScene, pub mut second: optional LiveScene,
                    pub mut seen: optional GameObject, pub mut passed: bool, pub mut initialized: bool, pub mut frame: int) {
                    ctor make() { this.first = none; this.second = none; this.seen = none; this.passed = false; this.initialized = false; this.frame = 0; }
                }
                declare global state: State = new State.make();
                [Behaviour(name="Probe")] rom ProbeDef {}
                declare struct Probe with Behaviour(pub owner: GameObject) {
                    ctor attach(owner: GameObject, settings: ProbeDef) { this.owner = owner; }
                }
                implements Initializable for Probe using probe {
                    fn initialize() -> int {
                        if let first = state.first { if let object = ArenaLow.find_object(first.arena, "a") {
                            state.initialized = object == probe.owner && ArenaLow.find_behaviour(first.arena, "a", "Probe").hasSome();
                        } }
                        return STAGE_COMPLETE;
                    }
                }
                """);
        write("src/main.pbs", """
                import { LiveScene, SceneBinder, ScenePhase, Initializable, STAGE_COMPLETE } from @core:scene;
                import { ArenaAssembly, ArenaLow, Behaviour, BindingIssue, GameObject, GameObjectDef, ObjectBehaviours } from @core:scene/arena;
                import { UIAssembly } from @core:scene/ui;
                import { scene_binder } from @core:scene/bindings;
                import { state } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                declare struct Wrapper(pub inner: ArenaAssembly);
                implements ArenaAssembly for Wrapper using wrapper {
                    fn validate(record: GameObjectDef) -> optional BindingIssue { return wrapper.inner.validate(record); }
                    fn attach_to(owner: GameObject, index: long) -> optional ObjectBehaviours { return wrapper.inner.attach_to(owner, index); }
                    fn link(record: GameObjectDef, index: long) -> optional BindingIssue {
                        if let first = state.first { if let second = state.second {
                            if let object = ArenaLow.find_object(first.arena, "a") {
                                state.seen = some(object);
                                state.passed = !first.arena.find_object("a").hasSome()
                                    && ArenaLow.find_object(second.arena, "b").hasSome()
                                    && !second.arena.find_object("b").hasSome();
                                second.boundary();
                                state.passed = state.passed && !second.arena.find_object("b").hasSome();
                            }
                        } }
                        return wrapper.inner.link(record, index);
                    }
                    fn unlink(index: long) { wrapper.inner.unlink(index); }
                }
                declare struct Binder(pub inner: SceneBinder);
                implements SceneBinder for Binder using binder {
                    fn assemblies(arenaCount: long, uiCount: long, uiSlots: long) -> (arena: ArenaAssembly, ui: UIAssembly) {
                        let base = binder.inner.assemblies(arenaCount, uiCount, uiSlots);
                        let arena: ArenaAssembly = new Wrapper(base.arena);
                        return (arena: arena, ui: base.ui);
                    }
                }
                [Init] fn init() -> void {
                    let binder: SceneBinder = new Binder(scene_binder());
                    state.first = some(new LiveScene.make(assets.generated.scenePlay.initial[0], binder, false));
                    state.second = some(new LiveScene.make(assets.generated.scenePlay.initial[1], scene_binder(), false));
                }
                [Frame] fn frame() -> void {
                    if let second = state.second { if state.frame < 3 { second.advance(); } }
                    if let first = state.first {
                        first.advance();
                        if first.state() == ScenePhase.Ready { if let old = state.seen { if let current = first.arena.find_object("a") {
                            if state.passed && state.initialized && old == current { Gfx.fill_rect(16, 16, 8, 8, Color.rgb(9, 0, 0)); }
                        } } }
                    }
                    state.frame += 1;
                }
                """);
        firstScene.attach("a", "Probe");
        play(session -> assertFrameEventually(session, 9));
    }

    @Test void nativeLiveSceneKeepsCloseRequestDuringReentrantValidation() throws Exception {
        exerciseNativeSceneReentry(false, false);
    }

    @Test void nativeLiveSceneKeepsFailureDuringReentrantValidation() throws Exception {
        exerciseNativeSceneReentry(true, false);
    }

    @Test void nativeLiveSceneDefersWhileDirectArenaAssemblyIsBusy() throws Exception {
        exerciseNativeSceneReentry(false, true);
    }

    private void exerciseNativeSceneReentry(boolean fail, boolean directArena) throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab"); scene.add(null, "object", "Object");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, SceneBinder, ScenePhase, LifecycleStage } from @core:scene;
                import { ArenaAssembly, BindingIssue, GameObject, GameObjectDef, ObjectBehaviours } from @core:scene/arena;
                import { UIAssembly } from @core:scene/ui;
                import { scene_binder } from @core:scene/bindings;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare global premature: bool = false;
                declare struct ReentrantAssembly(pub inner: ArenaAssembly, pub scene: LiveScene, pub mut fired: bool);
                implements ArenaAssembly for ReentrantAssembly using wrapper {
                    fn validate(record: GameObjectDef) -> optional BindingIssue {
                        if !wrapper.fired {
                            wrapper.fired = true;
                            wrapper.scene.unload();
                            wrapper.scene.advance();
                            wrapper.scene.boundary();
                        }
                        return wrapper.inner.validate(record);
                    }
                    fn attach_to(owner: GameObject, index: long) -> optional ObjectBehaviours { return wrapper.inner.attach_to(owner, index); }
                    fn link(record: GameObjectDef, index: long) -> optional BindingIssue { return wrapper.inner.link(record, index); }
                    fn unlink(index: long) { wrapper.inner.unlink(index); }
                }
                declare struct ReentrantBinder(pub inner: SceneBinder, pub mut scene: optional LiveScene);
                implements SceneBinder for ReentrantBinder using binder {
                    fn assemblies(arenaCount: long, uiCount: long, uiSlots: long) -> (arena: ArenaAssembly, ui: UIAssembly) {
                        let base = binder.inner.assemblies(arenaCount, uiCount, uiSlots);
                        if let scene = binder.scene {
                            let wrapper = new ReentrantAssembly(base.arena, scene, false);
                            let arena: ArenaAssembly = wrapper;
                            return (arena: arena, ui: base.ui);
                        }
                        return (arena: base.arena, ui: base.ui);
                    }
                }
                [Init] fn init() -> void {}
                [Frame] fn frame() -> void {
                    let binder = new ReentrantBinder(scene_binder(), none);
                    let binderContract: SceneBinder = binder;
                    let live = new LiveScene.make(assets.generated.scenePlay.initial[0], binderContract, false);
                    binder.scene = some(live);
                    for i: long from (0 as long) until (4 as long) { live.advance(); }
                    let marker = 0;
                    if live.state() == ScenePhase.Unloaded { marker = 2; }
                    Gfx.fill_rect(16, 16, 8, 8, Color.rgb(marker as long, 0, 0));
                }
                """.replace("wrapper.scene.unload();", fail
                        ? "wrapper.scene.fail(LifecycleStage.Prepare, 17, \"object\", \"probe\", \"field\");"
                        : "wrapper.scene.unload();")
                    .replace("wrapper.scene.boundary();", directArena
                        ? "wrapper.scene.boundary(); wrapper.scene.publish_state(); if wrapper.scene.state() != ScenePhase.Idle { premature = true; }"
                        : "wrapper.scene.boundary();")
                    .replace("for i: long from (0 as long) until (4 as long) { live.advance(); }", directArena
                        ? "let direct = binderContract.assemblies(1 as long, 0 as long, 0 as long); live.arena.assemble(direct.arena); for i: long from (0 as long) until (4 as long) { live.advance(); }"
                        : fail ? "live.advance(); let early = (live.state() == ScenePhase.Closing || live.state() == ScenePhase.PrepareFailed) && live.failure_code() == 17; for i: long from (0 as long) until (3 as long) { live.advance(); }"
                        : "for i: long from (0 as long) until (4 as long) { live.advance(); }")
                    .replace("if live.state() == ScenePhase.Unloaded { marker = 2; }", fail
                        ? "if early { marker = 1; } if live.state() == ScenePhase.PrepareFailed && live.failure_code() == 17 { marker += 2; }"
                        : "if live.state() == ScenePhase.Unloaded && !premature { marker = 2; }"));
        play(session -> {
            for (int i = 0; i < 10; i++) session.advance(1, ignored -> {});
            assertFrame(session, fail ? 3 : 2);
        });
    }

    @Test void nativeLiveSceneDoesNotPrepareAfterInitializeFailure() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        write("src/probe/mod.barrel", "pub struct FailInit; pub rom FailInitDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { LiveScene, LifecycleStage, Initializable, Preparable, STAGE_COMPLETE } from @core:scene;
                [Behaviour(name="FailInit")] rom FailInitDef {}
                declare struct Trace(pub mut scene: optional LiveScene, pub mut prepared: int) {
                    ctor make() { this.scene = none; this.prepared = 0; }
                }
                declare global trace: Trace = new Trace.make();
                declare struct FailInit with Behaviour(pub owner: GameObject) {
                    ctor attach(owner: GameObject, config: FailInitDef) { this.owner = owner; }
                }
                implements Initializable for FailInit using actor {
                    fn initialize() -> int {
                        if let live = trace.scene { live.fail(LifecycleStage.Initialize, 19, "object", "FailInit", "initialize"); }
                        return STAGE_COMPLETE;
                    }
                }
                implements Preparable for FailInit using actor {
                    fn prepare() -> int { trace.prepared += 1; return STAGE_COMPLETE; }
                }
                """);
        scene.attach("object", "FailInit");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                [Init] fn init() -> void { trace.scene = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), false)); }
                [Frame] fn frame() -> void {
                    if let live = trace.scene {
                    live.advance();
                    let marker = 0;
                    if (live.state() == ScenePhase.Closing || live.state() == ScenePhase.PrepareFailed)
                            && live.failure_code() == 19 && trace.prepared == 0 { marker = 4; }
                    Gfx.fill_rect(16, 16, 8, 8, Color.rgb(marker as long, 0, 0));
                    }
                }
                """);
        play(session -> assertFrameEventually(session, 4));
    }

    @Test void rawStepContinuationFixture() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        ProjectSceneFiles.create(root, "Lab");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                declare struct Counter(pub mut entries:int, pub mut effects:int);
                declare global counter:Counter=new Counter(0,0);
                fn helper() {counter.effects+=1;}
                [Init] fn init()->void {}
                [Frame] fn frame()->void {counter.entries+=1;helper();Gfx.fill_rect(620,48,1,1,Color.rgb(counter.entries as long,counter.effects as long,0));}
                """);
        play(session -> {
            var outcome=session.advance(2, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED,outcome.kind());
            var image=ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            assertEquals(0x020200,image.getRGB(620,48)&0x00ffffff);
        });
    }

    @Test void nativeLoadingStopsAndCleansConstructedGroupWhenAttachRequestsUnload() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "first", "First"); scene.add(null, "last", "Last");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Cleanable, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                declare struct Trace(pub mut constructors: int, pub mut attaches: int, pub mut links: int, pub mut cleanup: int, pub mut unlinkOrder: int);
                declare global trace: Trace = new Trace(0,0,0,0,0);
                [Behaviour(name="Probe")] rom ProbeDef {}
                declare struct Probe with Behaviour(pub mut attempts: int) { ctor attach(owner:GameObject, config:ProbeDef) { trace.constructors+=1; this.attempts=0; } }
                implements Cleanable for Probe using p { fn cleanup(reached:int)->int { trace.cleanup+=1; p.attempts+=1; if p.attempts==1 {return STAGE_PENDING;} return STAGE_COMPLETE; } }
                """);
        scene.attach("first", "Probe"); scene.attach("last", "Probe");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase, SceneBinder } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { UIAssembly } from @core:scene/ui;
                import { ArenaAssembly, BindingIssue, GameObjectDef, GameObject, ObjectBehaviours } from @core:scene/arena;
                import { trace } from @lifecycle:probe; import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                declare struct Counting(pub inner: ArenaAssembly);
                implements ArenaAssembly for Counting using b {
                    fn validate(record:GameObjectDef)->optional BindingIssue {return b.inner.validate(record);}
                    fn attach_to(owner:GameObject,index:long)->optional ObjectBehaviours { trace.attaches+=1; let group=b.inner.attach_to(owner,index); if trace.attaches==1 {if let scene=state.live {scene.advance(); scene.advance(); scene.unload();}} return group; }
                    fn link(record:GameObjectDef,index:long)->optional BindingIssue {trace.links+=1;return b.inner.link(record,index);}
                    fn unlink(index:long) {trace.unlinkOrder=trace.unlinkOrder*10+(index as int)+1;b.inner.unlink(index);}
                }
                declare struct Binder(); implements SceneBinder for Binder using b {
                    fn assemblies(a:long,u:long,s:long)->(arena:ArenaAssembly,ui:UIAssembly) {let base=scene_binder().assemblies(a,u,s);let arena:ArenaAssembly=new Counting(base.arena);return (arena:arena,ui:base.ui);}
                }
                declare struct State(pub mut live:optional LiveScene) {ctor make(){this.live=none;}} declare global state:State=new State.make();
                [Init] fn init()->void {let binder:SceneBinder=new Binder();state.live=some(new LiveScene.make(assets.generated.scenePlay.initial[0],binder,true));}
                [Frame] fn frame()->void {let status=0;if let scene=state.live {scene.advance();if scene.state()==ScenePhase.Unloaded {status=1;}} Gfx.fill_rect(620,48,1,1,Color.rgb(trace.constructors as long,trace.attaches as long,trace.links as long)); Gfx.fill_rect(621,48,1,1,Color.rgb(trace.cleanup as long,trace.unlinkOrder as long,status as long));}
                """);
        play(session -> {
            var outcome = session.advance(20, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind());
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            assertEquals(0x010100, image.getRGB(620, 48) & 0x00ffffff);
            assertEquals(0x021501, image.getRGB(621, 48) & 0x00ffffff);
        });
    }

    @Test void stagedAttachmentAfterReentrantSnapshotPublishesActivation() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "first", "First"); scene.add(null, "last", "Last");
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Cleanable, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                declare struct Trace(pub mut constructors: int, pub mut attaches: int, pub mut links: int, pub mut cleanup: int, pub mut unlinkOrder: int);
                declare global trace: Trace = new Trace(0,0,0,0,0);
                [Behaviour(name="Probe")] rom ProbeDef {}
                declare struct Probe with Behaviour(pub mut attempts: int) { ctor attach(owner:GameObject, config:ProbeDef) { trace.constructors+=1; this.attempts=0; } }
                implements Cleanable for Probe using p { fn cleanup(reached:int)->int { trace.cleanup+=1; p.attempts+=1; if p.attempts==1 {return STAGE_PENDING;} return STAGE_COMPLETE; } }
                """);
        scene.attach("first", "Probe"); scene.attach("last", "Probe");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase, SceneBinder } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { UIAssembly } from @core:scene/ui;
                import { ArenaAssembly, BindingIssue, GameObjectDef, GameObject, ObjectBehaviours } from @core:scene/arena;
                import { trace } from @lifecycle:probe; import { Gfx } from @sdk:gfx; import { Color } from @core:color;
                declare struct Counting(pub inner: ArenaAssembly);
                implements ArenaAssembly for Counting using b {
                    fn validate(record:GameObjectDef)->optional BindingIssue {return b.inner.validate(record);}
                    fn attach_to(owner:GameObject,index:long)->optional ObjectBehaviours { trace.attaches+=1; let group=b.inner.attach_to(owner,index); if trace.attaches==1 { if let item=group { if let slot=item.slot_at(0 as long) { slot.set_enabled(false); } } if let scene=state.live {scene.advance(); scene.advance();} } return group; }
                    fn link(record:GameObjectDef,index:long)->optional BindingIssue {trace.links+=1;return b.inner.link(record,index);}
                    fn unlink(index:long) {trace.unlinkOrder=trace.unlinkOrder*10+(index as int)+1;b.inner.unlink(index);}
                }
                declare struct Binder(); implements SceneBinder for Binder using b {
                    fn assemblies(a:long,u:long,s:long)->(arena:ArenaAssembly,ui:UIAssembly) {let base=scene_binder().assemblies(a,u,s);let arena:ArenaAssembly=new Counting(base.arena);return (arena:arena,ui:base.ui);}
                }
                declare struct State(pub mut live:optional LiveScene) {ctor make(){this.live=none;}} declare global state:State=new State.make();
                [Init] fn init()->void {let binder:SceneBinder=new Binder();state.live=some(new LiveScene.make(assets.generated.scenePlay.initial[0],binder,true));}
                [Frame] fn frame()->void {let status=0;if let scene=state.live {scene.advance();if scene.state()==ScenePhase.Active { if let slot=scene.arena.find_behaviour("first", "Probe") { if !slot.is_enabled() { status=1; } } }} Gfx.fill_rect(620,48,1,1,Color.rgb(trace.constructors as long,trace.attaches as long,trace.links as long)); Gfx.fill_rect(621,48,1,1,Color.rgb(trace.cleanup as long,trace.unlinkOrder as long,status as long));}
                """);
        play(session -> {
            var outcome = session.advance(20, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind());
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            assertEquals(0x020202, image.getRGB(620, 48) & 0x00ffffff);
            assertEquals(0x000001, image.getRGB(621, 48) & 0x00ffffff);
        });
    }

    @Test void nativeRendererVisualFixture() throws Exception { rendererVisualFixture(true, false, 2); }
    @Test void residentStandardRendererFixture() throws Exception { rendererVisualFixture(true, false, 2, false, false, true); }
    @Test void legacyRendererVisualFixture() throws Exception { rendererVisualFixture(false, false, 2); }
    @Test void nativeRendererVisualReversedFixture() throws Exception { rendererVisualFixture(true, true, 2); }
    @Test void legacyRendererVisualReversedFixture() throws Exception { rendererVisualFixture(false, true, 2); }
    @Test void nativeRendererBenchmark0() throws Exception { emptyRendererFixture(true); }
    @Test void legacyRendererBenchmark0() throws Exception { emptyRendererFixture(false); }
    @Test void nativeRendererBenchmark64() throws Exception { rendererVisualFixture(true, false, 64); }
    @Test void legacyRendererBenchmark64() throws Exception { rendererVisualFixture(false, false, 64); }
    @Test void nativeRendererBenchmark128() throws Exception { rendererVisualFixture(true, false, 128); }
    @Test void legacyRendererBenchmark128() throws Exception { rendererVisualFixture(false, false, 128); }
    @Test void nativeRendererBenchmark256() throws Exception { rendererVisualFixture(true, false, 256); }
    @Test void legacyRendererBenchmark256() throws Exception { rendererVisualFixture(false, false, 256); }
    @Test void nativeRendererBenchmark384() throws Exception { rendererVisualFixture(true, false, 384); }
    @Test void nativeRendererBenchmark448() throws Exception { rendererVisualFixture(true, false, 448); }
    @Test void nativeRendererBenchmark480() throws Exception { rendererVisualFixture(true, false, 480); }
    @Test void nativeRendererBenchmark496() throws Exception { rendererVisualFixture(true, false, 496); }
    @Test void nativeRendererBenchmark512() throws Exception { rendererVisualFixture(true, false, 512); }
    @Test void nativeRendererLoadingWithActiveScene512() throws Exception { rendererVisualFixture(true, false, 512, false, true); }
    @Test void legacyRendererBenchmark384() throws Exception { rendererVisualFixture(false, false, 384); }
    @Test void nativeRendererParentVisualFixture() throws Exception { rendererVisualFixture(true, false, 2, true); }
    @Test void nativeRendererMutationFixture() throws Exception { rendererMutationFixture(true, false, 2, false); }
    @Test void nativeRendererLifecycleBenchmark() throws Exception { rendererMutationFixture(true, false, 2, true, true); }

    private void emptyRendererFixture(boolean nativeScene) throws Exception {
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

    private void rendererVisualFixture(boolean nativeScene, boolean reverse, int count) throws Exception {
        rendererVisualFixture(nativeScene, reverse, count, false);
    }

    private void rendererVisualFixture(boolean nativeScene, boolean reverse, int count, boolean parented) throws Exception {
        rendererVisualFixture(nativeScene, reverse, count, parented, false);
    }

    private void rendererVisualFixture(boolean nativeScene, boolean reverse, int count, boolean parented, boolean withActive) throws Exception {
        rendererVisualFixture(nativeScene, reverse, count, parented, withActive, false);
    }

    private void rendererVisualFixture(boolean nativeScene, boolean reverse, int count, boolean parented, boolean withActive, boolean residentFixture) throws Exception {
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

    private void rendererMutationFixture(boolean nativeScene, boolean reverse, int count, boolean parented) throws Exception {
        rendererMutationFixture(nativeScene, reverse, count, parented, false);
    }

    private void rendererMutationFixture(boolean nativeScene, boolean reverse, int count, boolean parented, boolean lifecycle) throws Exception {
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
            assertStructuralMutationRejected();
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

    @Test void nativeRendererRejectsDuplicateRawSlotDefinitions() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        write("src/probe/mod.barrel", "pub struct Alpha; pub rom AlphaDef; pub struct Zulu; pub rom ZuluDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                declare struct Trace(pub mut constructors: int);
                declare global trace: Trace = new Trace(0);
                [Behaviour(name="Alpha")] rom AlphaDef {}
                [Behaviour(name="Zulu")] rom ZuluDef {}
                declare struct Alpha with Behaviour { ctor attach(owner: GameObject, config: AlphaDef) { trace.constructors += 1; } }
                declare struct Zulu with Behaviour { ctor attach(owner: GameObject, config: ZuluDef) { trace.constructors += 1; } }
                """);
        scene.attach("object", "Alpha"); scene.attach("object", "SpriteRenderer"); scene.attach("object", "Zulu");
        var mapper = new ObjectMapper();
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        mapper.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var names = java.util.List.of("vector", "tile", "palette", "sprite", "alpha", "zulu", "overwritten", "survivor");
        var ids = new java.util.ArrayList<String>();
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", names.size() + 2);
        var indexed = index.putArray("assets");
        indexed.addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText()).put("root", "room").put("included_in_build", true);
        for (int i = 0; i < names.size(); i++) {
            var id = java.util.UUID.randomUUID().toString(); ids.add(id);
            indexed.addObject().put("asset_id", i + 2).put("asset_uuid", id).put("root", names.get(i)).put("included_in_build", true);
        }
        for (int i = 0; i < names.size(); i++) {
            String model = switch (i) { case 0 -> "Vec2Def"; case 1 -> "TileRef"; case 2 -> "PaletteRef";
                case 3 -> "SpriteRendererDef"; case 4 -> "AlphaDef"; case 5 -> "ZuluDef"; default -> "GameObjectDef"; };
            var doc = mapper.createObjectNode().put("schema_version", 1).put("asset_uuid", ids.get(i))
                    .put("name", names.get(i)).put("type", "rom").put("model", model);
            var values = doc.putObject("values");
            if (i == 0) { values.put("x", 0); values.put("y", 0); }
            if (i == 1 || i == 2) { values.put("slot", 0); values.put("index", 0); }
            if (i == 3) {
                values.putObject("tile").put("asset_uuid", ids.get(1));
                values.putObject("palette").put("asset_uuid", ids.get(2));
                values.putObject("pivot").put("asset_uuid", ids.get(0));
                values.put("layer", 1).put("priority", 2);
            }
            if (i >= 6) {
                String other = i == 6 ? "Zulu" : "Alpha";
                values.put("id", names.get(i)).put("name", names.get(i)).put("parent", -1).put("behaviourCount", 1);
                values.putObject("behaviours").put("SpriteRenderer", 0).put(other, 0);
                var configs = values.putObject("configs");
                configs.putObject("SpriteRendererDef").put("asset_uuid", ids.get(3));
                configs.putObject(other + "Def").put("asset_uuid", ids.get(i == 6 ? 5 : 4));
                values.putObject("localPosition").put("asset_uuid", ids.get(0));
            }
            write("assets/" + names.get(i) + "/asset.json", mapper.writeValueAsString(doc));
        }
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        var path = root.resolve("scenes/Lab.json");
        var definition = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var object = (com.fasterxml.jackson.databind.node.ObjectNode) definition.withArray("gameObjects").get(0);
        var renderer = object.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        renderer.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        renderer.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        definition.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(path.toFile(), definition);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, BankLoader, bankPool } from @core:scene;
                import { GameObject, SpriteRendererDef, ArenaLow } from @core:scene/arena;
                import { Vec2Def } from @core:math;
                import { TileRef, PaletteRef } from @core:assets;
                import { scene_binder } from @core:scene/bindings;
                import { trace, AlphaDef, ZuluDef } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct Loader();
                implements BankLoader for Loader using loader {
                    fn start(assetId: int, slot: int) -> (status: int, loading_handle: int) { return (status: 0, loading_handle: 1); }
                    fn poll(lease: int) -> (status: int, state: int, position: int, progress: int) { return (status: 0, state: 3, position: 0, progress: 10000); }
                    fn commit(lease: int) -> int { return 0; }
                    fn release(lease: int) -> int { return 0; }
                }
                declare struct Control(pub mut live: optional LiveScene, pub mut frame: int, pub mut passed: bool) {
                    ctor make() { this.live = none; this.frame = 0; this.passed = true; }
                }
                declare global control: Control = new Control.make();
                [Init] fn init() -> void {
                    let loader: BankLoader = new Loader(); bankPool.install(loader);
                    control.live = some(new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), false));
                }
                [Frame] fn frame() -> void {
                    if let scene = control.live {
                        scene.advance();
                        if control.frame == 1 || control.frame == 2 {
                            if let first = ArenaLow.find_object(scene.arena, "object") {
                                let record = assets.overwritten;
                                if control.frame == 2 { record = assets.survivor; }
                                let assembly = scene_binder().assemblies(1 as long, 0 as long, 0 as long).arena;
                                trace.constructors = 0;
                                control.passed = control.passed && assembly.validate(record).hasSome();
                                control.passed = control.passed && trace.constructors == 0;
                            } else { control.passed = false; }
                        }
                        control.frame += 1;
                        let marker = 0;
                        if control.passed { marker = control.frame; }
                        Gfx.fill_rect(16, 16, 8, 8, Color.rgb(marker as long, 0, 0));
                    }
                }
                """);
        play(session -> { assertFrame(session, 1); assertFrame(session, 2); assertFrame(session, 3); });
    }

    @Test void nativeLiveSceneReentrantBankReleaseDoesNotRemountOrRepeat() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        write("src/probe/mod.barrel", "pub struct PendingClose; pub rom PendingCloseDef; pub struct ProbeRef; pub rom ProbeRefDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject, SpriteRenderer } from @core:scene/arena;
                import { Cleanable, Initializable, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                [Behaviour(name="PendingClose")] rom PendingCloseDef {}
                declare struct PendingClose with Behaviour(pub owner: GameObject, pub mut attempts: int) {
                    ctor attach(owner: GameObject, config: PendingCloseDef) { this.owner = owner; this.attempts = 0; }
                }
                implements Cleanable for PendingClose using actor {
                    fn cleanup(reached: int) -> int {
                        actor.attempts += 1;
                        if actor.attempts == 1 { return STAGE_PENDING; }
                        return STAGE_COMPLETE;
                    }
                }
                [Behaviour(name="ProbeRef")] rom ProbeRefDef { [BehaviourRef(target="SpriteRenderer")] renderer: int; }
                declare struct Trace(pub mut alias: optional SpriteRenderer) { ctor make() { this.alias = none; } }
                declare global trace: Trace = new Trace.make();
                declare struct ProbeRef with Behaviour(pub owner: GameObject, pub mut renderer: optional SpriteRenderer) {
                    ctor attach(owner: GameObject, config: ProbeRefDef) { this.owner = owner; this.renderer = none; }
                }
                implements Initializable for ProbeRef using actor {
                    fn initialize() -> int { trace.alias = actor.renderer; return STAGE_COMPLETE; }
                }
                """);
        scene.attach("object", "PendingClose");
        scene.attach("object", "ProbeRef");
        scene.attach("object", "SpriteRenderer");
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
        var renderer = object.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        renderer.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        renderer.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        object.withObjectProperty("behaviourProperties").withObjectProperty("ProbeRef").put("renderer", "object");
        var banks = definition.putArray("banks");
        banks.addObject().put("asset", "assets.room").put("slot", 0);
        banks.addObject().put("asset", "assets.room").put("slot", 1);
        mapper.writeValue(path.toFile(), definition);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { LiveScene, ScenePhase, LifecycleStage, BankLoader, bankPool } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Vec2 } from @core:math;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct Probe(pub mut scene: optional LiveScene, pub mut next: int, pub mut order: int) {
                    ctor make() { this.scene = none; this.next = 0; this.order = 0; }
                }
                implements BankLoader for Probe using probe {
                    fn start(assetId: int, slot: int) -> (status: int, loading_handle: int) {
                        probe.next += 1; return (status: 0, loading_handle: probe.next);
                    }
                    fn poll(lease: int) -> (status: int, state: int, position: int, progress: int) {
                        return (status: 0, state: 3, position: 0, progress: 10000);
                    }
                    fn commit(lease: int) -> int { return 0; }
                    fn release(lease: int) -> int {
                        probe.order = probe.order * 10 + lease;
                        if let live = probe.scene {
                            live.cleanup();
                            let assembly = scene_binder().assemblies(1 as long, 0 as long, 0 as long);
                            live.arena.assemble(assembly.arena);
                        }
                        if lease == 2 { return 7; }
                        return 0;
                    }
                }
                declare global probe: Probe = new Probe.make();
                declare global marker: int = 0;
                [Init] fn init() -> void {
                    let loader: BankLoader = probe; bankPool.install(loader);
                    let live = new LiveScene.make(assets.generated.scenePlay.initial[0], scene_binder(), false);
                    probe.scene = some(live);
                }
                [Frame] fn frame() -> void {
                    if let live = probe.scene {
                    live.advance();
                    if trace.alias.hasSome() && marker == 0 {
                    let before = false;
                    if let sprite = trace.alias {
                        sprite.priority_write(41); sprite.pivot_write(new Vec2(3.0, 4.0));
                        before = sprite.priority_read() == 41 && sprite.pivot_read().x == 3.0 && sprite.pivot_read().y == 4.0;
                    }
                    live.unload(); live.advance();
                    let pending = probe.order == 0 && live.state() == ScenePhase.Closing;
                    live.advance();
                    let diagnosticOk = false;
                    if let diagnostic = live.cleanup_diagnostic() {
                        diagnosticOk = diagnostic.code == 7 && diagnostic.stage == LifecycleStage.Cleanup;
                    }
                    let after = false;
                    if let sprite = trace.alias {
                        after = sprite.set_image(1, 0, 0) != 0;
                    }
                    if before && after && pending && probe.order == 21 && live.state() == ScenePhase.CleanupFailed && diagnosticOk
                            && !live.arena.failure.hasSome() && !live.arena.find_object("object").hasSome() { marker = 5; }
                    }
                    }
                    Gfx.fill_rect(16, 16, 8, 8, Color.rgb(marker as long, 0, 0));
                }
                """);
        play(session -> assertFrameEventually(session, 5));
    }

    @Test void nativeManagedCleanupRetainsPositionCopyAcrossPending() throws Exception {
        project("{\"scenes\":[{\"name\":\"Harness\",\"loaded\":true},{\"name\":\"Lab\",\"loaded\":false}]}");
        write("scenes/Harness.json", "{\"gameObjects\":[]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        write("src/probe/mod.barrel", "pub struct PendingNative; pub rom PendingNativeDef;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Cleanable, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                import { Vec2 } from @core:math;
                [Behaviour(name="PendingNative")] rom PendingNativeDef {}
                declare struct PendingNative with Behaviour(pub owner: GameObject, pub mut attempts: int) {
                    ctor attach(owner: GameObject, config: PendingNativeDef) { this.owner = owner; this.attempts = 0; }
                }
                implements Cleanable for PendingNative using actor {
                    fn cleanup(reached: int) -> int {
                        actor.attempts += 1;
                        actor.owner.transform.position_write(new Vec2(7.0, 8.0));
                        if actor.attempts == 1 { return STAGE_PENDING; }
                        return STAGE_COMPLETE;
                    }
                }
                """);
        scene.attach("object", "PendingNative");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { Transform2D } from @core:scene/arena;
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { SceneInstance, ScenePhase, start_play, advance_play, scenes } from @core:scene;
                import { Vec2 } from @core:math;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct Check(pub mut scene: optional SceneInstance, pub mut saved: optional Vec2, pub mut phase: int, pub mut rhsCalls: int) {
                    ctor make() { this.scene = none; this.saved = none; this.phase = 0; this.rhsCalls = 0; }
                }
                declare global check: Check = new Check.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader(); let started = start_play(assets.generated.scenePlay, scene_binder());
                    check.scene = some(scenes.load(assets.scenes.scene_lab));
                }
                fn release_during_rhs() -> Vec2 {
                    check.rhsCalls += 1;
                    if let scene = check.scene { scene.unload(); }
                    for i: long from (0 as long) until (12 as long) { advance_play(); }
                    return new Vec2(9.0, 10.0);
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let scene = check.scene {
                        if check.phase == 0 && scene.state() == ScenePhase.Active {
                            if let object = scene.arena.find_object("object") {
                                let bindings = scene_binder().assemblies(1 as long, 0 as long, 0 as long);
                                scene.arena.assemble(bindings.arena);
                                if scene.arena.failure.hasSome() {
                                    let alias = object.transform;
                                    check.saved = some(alias.position_read());
                                    scene.unload();
                                    check.rhsCalls += 1;
                                    check.phase = 1;
                                }
                            }
                        } else if check.phase == 1 && scene.state() == ScenePhase.Unloaded {
                            if let saved = check.saved {
                                if saved.x == 0.0 && saved.y == 0.0 && check.rhsCalls == 1 { check.phase = 2; }
                            }
                        }
                    }
                    Gfx.fill_rect(16, 16, 8, 8, Color.rgb(check.phase as long, 0, 0));
                }
                """);
        play(session -> {
            for (int i = 0; i < 80; i++) session.advance(1, ignored -> {});
            assertFrame(session, 2);
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"read", "write", "world"})
    void expiredTransformTrapsOnReadAndWrite(String access) throws Exception {
        project("{\"scenes\":[{\"name\":\"Harness\",\"loaded\":true},{\"name\":\"Lab\",\"loaded\":false}]}");
        write("scenes/Harness.json", "{\"gameObjects\":[]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "object", "Object");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { Transform2D } from @core:scene/arena;
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { SceneInstance, ScenePhase, start_play, advance_play, scenes } from @core:scene;
                import { Vec2 } from @core:math;
                declare struct Check(pub mut loaded: optional SceneInstance, pub mut retained: optional Transform2D) {
                    ctor make() { this.loaded = none; this.retained = none; }
                }
                declare global check: Check = new Check.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader(); let started = start_play(assets.generated.scenePlay, scene_binder());
                    check.loaded = some(scenes.load(assets.scenes.scene_lab));
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let scene = check.loaded {
                        if scene.state() == ScenePhase.Active && !check.retained.hasSome() {
                            if let object = scene.arena.find_object("object") {
                                check.retained = some(object.transform); scene.unload();
                            }
                        } else if scene.state() == ScenePhase.Unloaded {
                            if let alias = check.retained { EXPIRED_ACCESS }
                        }
                    }
                }
                """.replace("EXPIRED_ACCESS", switch (access) {
                    case "write" -> "alias.position_write(new Vec2(9.0, 10.0));";
                    case "world" -> "let value = alias.world_position();";
                    default -> "let value = alias.position_read();";
                }));
        play(session -> {
            for (int i = 0; i < 80; i++) {
                var outcome = session.advance(1, ignored -> {});
                if (outcome.kind() != AutomationOutcome.Kind.SUCCEEDED) {
                    var fault = (Map<?, ?>) session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault");
                    assertNotNull(fault);
                    var trap = (Map<?, ?>) fault.get("trap");
                    assertNotNull(trap);
                    assertEquals(0x0F, ((Number) trap.get("code")).intValue());
                    return;
                }
            }
            fail("Expired transform access did not trap");
        });
    }

    @Test void nativeManagedScenePublishesTransformWritesAcrossAliases() throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "parent", "Parent"); scene.add("parent", "child", "Child");
        scene.add(null, "root_big", "RootBig");
        scene.add("root_big", "parent_big", "ParentBig");
        scene.add("parent_big", "child_big", "ChildBig");
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { NativeScene } from @core:scene/native;
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { start_play, advance_play, scenes } from @core:scene;
                import { Vec2 } from @core:math;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                [Init] fn init() -> void {
                    install_scene_bank_loader(); let started = start_play(assets.generated.scenePlay, scene_binder());
                }
                [Frame] fn frame() -> void {
                    Gfx.clear(Color.rgba(0, 0, 0, 255)); advance_play();
                    if let scene = scenes.initial_instance(assets.generated.scenePlay.initial[0]) {
                        if let parent = scene.arena.find_object("parent") {
                            if let child = scene.arena.find_object("child") {
                                let alias = parent.transform;
                                alias.position_write(new Vec2(10.0, 20.0));
                                child.transform.position_write(new Vec2(3.0, 4.0));
                                let local = parent.transform.position_read();
                                let world = child.transform.world_position();
                                if local.x == 10.0 && local.y == 20.0 && world.x == 13.0 && world.y == 24.0 {
                                    Gfx.fill_rect(16, 16, 8, 8, Color.rgba(53, 0, 0, 255));
                                }
                            }
                        }
                        if let root = scene.arena.find_object("root_big") {
                            if let parent = scene.arena.find_object("parent_big") {
                                if let child = scene.arena.find_object("child_big") {
                                    root.transform.position_write(new Vec2(-9007199254740992.0, 0.0));
                                    parent.transform.position_write(new Vec2(9007199254740992.0, 0.0));
                                    child.transform.position_write(new Vec2(1.0, 0.0));
                                    if child.transform.world_position().x == 0.0 {
                                        Gfx.fill_rect(28, 16, 8, 8, Color.rgba(54, 0, 0, 255));
                                    }
                                }
                            }
                        }
                    }
                }
                """);
        play(session -> {
            for (int i = 0; i < 20; i++) session.advance(1, ignored -> {});
            assertFrame(session, 53, 54);
        });
    }

    @Test void generatedBinderPreservesDirectAttachAndAuthoredOrder() throws Exception {
        generatedBinderPreservesDirectAttachAndAuthoredOrder(false);
    }

    @Test void nativeGeneratedBinderValidatesBeforeConstructors() throws Exception {
        generatedBinderPreservesDirectAttachAndAuthoredOrder(true);
    }

    private void generatedBinderPreservesDirectAttachAndAuthoredOrder(boolean nativeManaged) throws Exception {
        project("{\"scenes\":[{\"name\":\"Lab\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        scene.add(null, "first", "First"); scene.add(null, "second", "Second");
        write("src/probe/mod.barrel", "pub struct Alpha; pub rom AlphaDef; pub struct Beta; pub rom BetaDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                declare struct Trace(pub mut constructors: int);
                declare global trace: Trace = new Trace(0);
                [Behaviour(name="Alpha")] rom AlphaDef { strength: int = 7 }
                declare struct Alpha with Behaviour { ctor attach(owner: GameObject, config: AlphaDef) { trace.constructors = trace.constructors * 10 + 1; } }
                [Behaviour(name="Beta")] rom BetaDef {}
                declare struct Beta with Behaviour { ctor attach(owner: GameObject, config: BetaDef) { trace.constructors = trace.constructors * 10 + 2; } }
                """);
        scene.attach("first", "Beta"); scene.attach("first", "Alpha");
        scene.attach("second", "Alpha"); scene.attach("second", "Beta");
        var mapper = new ObjectMapper();
        var names = java.util.List.of("vector", "alpha", "beta", "duplicate", "missing", "valid", "batch");
        var ids = new java.util.ArrayList<String>();
        var index = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 8);
        var indexed = index.putArray("assets");
        for (int i = 0; i < names.size(); i++) {
            var id = java.util.UUID.randomUUID().toString(); ids.add(id);
            indexed.addObject().put("asset_id", i + 1).put("asset_uuid", id).put("root", names.get(i)).put("included_in_build", true);
        }
        for (int i = 0; i < names.size(); i++) {
            String model = switch (i) { case 0 -> "Vec2Def"; case 1 -> "AlphaDef"; case 2 -> "BetaDef"; case 6 -> "TestRecords"; default -> "GameObjectDef"; };
            var doc = mapper.createObjectNode().put("schema_version", 1).put("asset_uuid", ids.get(i))
                    .put("name", names.get(i)).put("type", "rom").put("model", model);
            var values = doc.putObject("values");
            if (i == 0) { values.put("x", 0); values.put("y", 0); }
            if (i == 1) values.put("strength", 7);
            if (i >= 3 && i <= 5) {
                values.put("id", names.get(i)).put("name", names.get(i)).put("parent", -1).put("behaviourCount", 2);
                values.putObject("behaviours").put("Alpha", 0).put("Beta", i == 3 ? 0 : 1);
                var configs = values.putObject("configs");
                configs.putObject("AlphaDef").put("asset_uuid", ids.get(1));
                if (i != 4) configs.putObject("BetaDef").put("asset_uuid", ids.get(2));
                values.putObject("localPosition").put("asset_uuid", ids.get(0));
            }
            if (i == 6) {
                var records = values.putArray("records");
                records.addObject().put("asset_uuid", ids.get(5));
                records.addObject().put("asset_uuid", ids.get(3));
                values.putObject("slots").put("valid", 0).put("duplicate", 1);
                values.putObject("lookup").putObject("good").put("asset_uuid", ids.get(5));
            }
            write("assets/" + names.get(i) + "/asset.json", mapper.writeValueAsString(doc));
        }
        write("assets/.prometeu/index.json", mapper.writeValueAsString(index));
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        String program = (nativeManaged ? "import { NativeScene } from @core:scene/native;\n" : "") + """
                import { scene_binder } from @core:scene/bindings;
                import { GameObject, GameObjectDef as ObjectAlias, Arena, ObjectBehaviours, BindingIssue, ArenaAssembly } from @core:scene/arena;
                import { STAGE_PENDING, STAGE_COMPLETE } from @core:scene;
                import { Vec2Def } from @core:math;
                import { trace, AlphaDef, BetaDef } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                rom TestRecords { records: rom_array<ObjectAlias>; slots: rom_map<str, int>; lookup: rom_map<str, ObjectAlias> }
                declare struct Reentry(pub target: Arena, pub inner: ArenaAssembly, pub mut calls: int, pub mut cleanupStatus: int);
                implements ArenaAssembly for Reentry using binder {
                    fn validate(record: ObjectAlias) -> optional BindingIssue {
                        if binder.calls == 0 {
                            binder.calls = 1;
                            binder.target.assemble(binder.inner);
                            binder.cleanupStatus = binder.target.cleanup();
                        }
                        return binder.inner.validate(record);
                    }
                    fn attach_to(owner: GameObject, index: long) -> optional ObjectBehaviours { return binder.inner.attach_to(owner, index); }
                    fn link(record: ObjectAlias, index: long) -> optional BindingIssue { return binder.inner.link(record, index); }
                    fn unlink(index: long) { binder.inner.unlink(index); }
                }
                fn marked_object(value: ObjectAlias) -> ObjectAlias { trace.constructors = trace.constructors * 10 + 1; return value; }
                fn marked_key() -> str { trace.constructors = trace.constructors * 10 + 2; return "Beta"; }
                fn check_continue(value: ObjectAlias) -> int {
                    for i: long from (0 as long) until (2 as long) {
                        if let found = value.behaviours["Beta"] { if i == (0 as long) { continue; } return found; }
                        else { return -1; }
                    }
                    return -2;
                }

                [Init] fn init() -> void {}
                [Frame] fn frame() -> void {
                    let definition = assets.generated.scenePlay.initial[0];
                    let world = new Arena.make("binding", definition.objects, definition.slots, 9);
                    let initial = scene_binder().assemblies(2 as long, 0 as long, 0 as long);
                    world.assemble(initial.arena);
                    let assemblies = scene_binder().assemblies(2 as long, 0 as long, 0 as long);
                    let passed = true;
                    if let first = world.find_object("first") { if let second = world.find_object("second") {
                        trace.constructors = 0;
                        let shadow = 77;
                        if let shadow = marked_object(first.definition).behaviours[marked_key()] { passed = passed && shadow == 0; }
                        else { passed = false; }
                        passed = passed && shadow == 77 && trace.constructors == 12 && check_continue(first.definition) == 0;
                        if let absent = first.definition.behaviours["Unknown"] { passed = false; }
                        else { passed = passed && true; }
                        if let config = first.definition.configs[AlphaDef] { passed = passed && config.strength == 7; }
                        else { passed = false; }

                        trace.constructors = 0;
                        let direct = assemblies.arena.attach_to(first, 0 as long);
                        passed = passed && direct.hasSome() && trace.constructors == 21;
                        passed = passed && !assemblies.arena.validate(first.definition).hasSome();
                        trace.constructors = 0;
                        let validated = assemblies.arena.attach_to(first, 0 as long);
                        passed = passed && validated.hasSome() && trace.constructors == 21;
                        trace.constructors = 0;
                        let mismatch = assemblies.arena.attach_to(second, 0 as long);
                        passed = passed && mismatch.hasSome() && trace.constructors == 12;
                        passed = passed && !assemblies.arena.validate(second.definition).hasSome();
                        trace.constructors = 0;
                        let next = assemblies.arena.attach_to(second, 1 as long);
                        passed = passed && next.hasSome() && trace.constructors == 12;
                        passed = passed && assemblies.arena.validate(assets.duplicate).hasSome();
                        let saved = first.definition.behaviours["Beta"];
                        if let value = saved { passed = passed && value == 0; } else { passed = false; }
                        if let value = assets.missing.configs[BetaDef] { passed = false; } else { passed = passed && true; }
                        passed = passed && assemblies.arena.validate(assets.missing).hasSome();
                        trace.constructors = 0;
                        let batch = assets.batch;
                        let positional = new Arena.make("positional", batch.records, batch.slots, 2);
                        passed = passed && positional.cleanup() == 0;
                        let dynamicKey = "good";
                        if let record = batch.lookup[dynamicKey] { passed = passed && record.id == "valid"; } else { passed = false; }
                        if let record = batch.lookup["missing"] { passed = false; } else { passed = passed && true; }
                        let arena = new Arena.make("invalid", batch.records, batch.slots, 1);
                        let checkAssembly = scene_binder().assemblies(2 as long, 0 as long, 0 as long);
                        arena.assemble(checkAssembly.arena);
                        passed = passed && arena.failure.hasSome() && trace.constructors == 0;
                        // NATIVE_REENTRY_CHECK
                    } else { passed = false; } } else { passed = false; }
                    passed = passed && world.cleanup() == STAGE_COMPLETE;
                    let marker = 0; if passed { marker = 1; }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(marker as long, 0 as long, 0 as long));
                }
                """;
        if (nativeManaged) program = program.replace("// NATIVE_REENTRY_CHECK", """
                let target = new Arena.make("reentry", batch.records, batch.slots, 3);
                let delegate = scene_binder().assemblies(2 as long, 0 as long, 0 as long);
                let reentry = new Reentry(target, delegate.arena, 0, -1);
                let wrapped: ArenaAssembly = reentry;
                trace.constructors = 0;
                target.assemble(wrapped);
                passed = passed && reentry.calls == 1 && reentry.cleanupStatus == STAGE_PENDING &&
                    target.failure.hasSome() && trace.constructors == 0 && target.cleanup() == STAGE_COMPLETE;
                """);
        write("src/main.pbs", program);
        play(session -> {
            var outcome = session.advance(1, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
            assertEquals(1, ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255);
        });
    }

    @Test void arrayIfLetPreservesValuesAndEvaluationOrder() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare global calls: int = 0;
                declare struct Value(pub n: int);
                declare contract Reader { fn read() -> int; }
                implements Reader for Value using value { fn read() -> int { return value.n; } }
                fn marked_array(value: array<int>) -> array<int> { calls = calls * 10 + 1; return value; }
                fn marked_index() -> long { calls = calls * 10 + 2; return 0 as long; }
                fn check_continue(value: array<int>) -> int {
                    for i: long from (0 as long) until (2 as long) {
                        if let found = value[0] { if i == (0 as long) { continue; } return found; }
                        else { return -1; }
                    }
                    return -2;
                }
                [Frame] fn frame() -> void {
                    let values = new array<int>(2); values[0] = 0;
                    let passed = true; let shadow = 44;
                    if let shadow = marked_array(values)[marked_index()] { passed = shadow == 0; } else { passed = false; }
                    passed = passed && shadow == 44 && calls == 12 && check_continue(values) == 0;
                    if let missing = values[1] { passed = false; } else { passed = passed && true; }
                    let held = values[0]; if let escaped = held { passed = passed && escaped == 0; } else { passed = false; }
                    let refs = new array<Value>(2); refs[0] = new Value(37);
                    if let item = refs[0] { refs[0] = new Value(99); passed = passed && item.n == 37; } else { passed = false; }
                    if let missing = refs[1] { passed = false; } else { passed = passed && true; }
                    let readers: array<Reader> = [new Value(42) as Reader];
                    if let reader = readers[0] { passed = passed && reader.read() == 42; } else { passed = false; }
                    let tuples: array<(left: int, right: int)> = [(left: 20, right: 22)];
                    if let pair = tuples[0] { passed = passed && pair.left == 20 && pair.right == 22; } else { passed = false; }
                    let markerValue = 0; if passed { markerValue = 1; }
                    Gfx.fill_rect(16, 16, 8, 8, Color.rgb(markerValue as long, 0, 0));
                }
                """);
        play(session -> assertFrame(session, 1));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {-1, 2})
    void arrayIfLetOutOfBoundsTraps(int index) throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", "[Frame] fn frame() -> void { let xs = new array<int>(2); if let item = xs[" + index + "] {} }");
        play(session -> {
            var result = session.advance(1, ignored -> {});
            assertNotEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind());
            var fault = (Map<?, ?>) session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault");
            assertNotNull(fault); var trap = (Map<?, ?>) fault.get("trap"); assertNotNull(trap);
            assertEquals(3, ((Number) trap.get("code")).intValue());
            assertEquals(0xA5, ((Number) trap.get("opcode")).intValue());
        });
    }

    @Test void unrelatedGameplayContractsDoNotBecomeSceneHooks() throws Exception {
        project("{\"scenes\":[{\"name\":\"HUD\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "HUD");
        var point = p.studio.api.project.EditorScene.UIPoint.TOP_LEFT;
        var probe = new p.studio.api.project.EditorScene.BehaviourUI("probe", "ProbeUI", null, Map.of(), Map.of());
        scene.setUI(java.util.List.of(new p.studio.api.project.EditorScene.GameObjectUI("ui", "UI", 0, 0, 8, 8,
                point, point, java.util.List.of(probe), java.util.List.of())));
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/probe/mod.barrel", "pub struct ProbeUI; pub rom ProbeUIDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { BehaviourUI, GameObjectUI } from @core:scene/ui;
                import { Initializable, STAGE_COMPLETE } from @core:scene;
                [BehaviourUI(name="ProbeUI")] rom ProbeUIDef {}
                declare struct Trace(pub mut calls: int, pub mut initialized: int);
                declare global trace: Trace = new Trace(0, 0);
                declare contract Updatable { fn update(); }
                declare contract Blitable { fn blit(); }
                declare struct ProbeUI with BehaviourUI { ctor attach(owner: GameObjectUI, config: ProbeUIDef) {} }
                implements Updatable for ProbeUI using probe { fn update() { trace.calls += 1; } }
                implements Blitable for ProbeUI using probe { fn blit() { trace.calls += 1; } }
                implements Initializable for ProbeUI using probe { fn initialize() -> int { trace.initialized += 1; return STAGE_COMPLETE; } }
                """);
        write("src/main.pbs", """
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { start_play, advance_play } from @core:scene;
                import { trace } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                [Init] fn init() -> void { install_scene_bank_loader(); let started = start_play(assets.generated.scenePlay, scene_binder()); }
                [Frame] fn frame() -> void { advance_play(); Gfx.fill_rect(100, 16, 8, 8, Color.rgb((trace.calls + trace.initialized * 10) as long, 0, 0)); }
                """);
        play(session -> {
            int value = 0;
            for (int i = 0; i < 20; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                value = ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255;
                assertTrue(value == 0 || value == 10, "Unrelated gameplay hook ran: " + value);
            }
            assertEquals(10, value, "The genuine initialization hook must run");
        });
    }

    @Test void inactiveUIObjectsAndAncestorsSuspendBehaviourUpdates() throws Exception {
        project("{\"scenes\":[{\"name\":\"HUD\",\"loaded\":true}]}");
        var scene = ProjectSceneFiles.create(root, "HUD");
        var point = p.studio.api.project.EditorScene.UIPoint.TOP_LEFT;
        var parentBehaviour = new p.studio.api.project.EditorScene.BehaviourUI("parent-probe", "UpdateProbe", null, Map.of("role", 1), Map.of());
        var childBehaviour = new p.studio.api.project.EditorScene.BehaviourUI("child-probe", "UpdateProbe", null, Map.of("role", 2), Map.of());
        var child = new p.studio.api.project.EditorScene.GameObjectUI("child", "Child", 0, 0, 8, 8, point, point, java.util.List.of(childBehaviour), java.util.List.of());
        scene.setUI(java.util.List.of(new p.studio.api.project.EditorScene.GameObjectUI("parent", "Parent", 0, 0, 8, 8, point, point, java.util.List.of(parentBehaviour), java.util.List.of(child))));
        write("src/probe/mod.barrel", "pub struct UpdateProbe; pub rom UpdateProbeDef; pub struct State; pub global state;");
        write("src/probe/main.pbs", """
                import { BehaviourUI, GameObjectUI } from @core:scene/ui;
                import { Updatable } from @core:scene;
                [BehaviourUI(name="UpdateProbe")] rom UpdateProbeDef { [Field(initial=1)] role: int; }
                declare struct State(pub mut parent: optional GameObjectUI, pub mut child: optional GameObjectUI,
                    pub mut parentCount: int, pub mut childCount: int, pub mut phase: int,
                    pub mut parentBase: int, pub mut childBase: int) {
                    ctor make() { this.parent = none; this.child = none; this.parentCount = 0; this.childCount = 0;
                        this.phase = 0; this.parentBase = 0; this.childBase = 0; }
                }
                declare global state: State = new State.make();
                declare struct UpdateProbe with BehaviourUI(pub role: int) {
                    ctor attach(owner: GameObjectUI, config: UpdateProbeDef) {
                        this.role = config.role;
                        if this.role == 1 { state.parent = some(owner); } else { state.child = some(owner); }
                    }
                }
                implements Updatable for UpdateProbe using probe {
                    fn update() { if probe.role == 1 { state.parentCount += 1; } else { state.childCount += 1; } }
                }
                """);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { start_play, advance_play } from @core:scene;
                import { state } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                [Init] fn init() -> void { install_scene_bank_loader(); let _started = start_play(assets.generated.scenePlay, scene_binder()); }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let parent = state.parent { if let child = state.child {
                        if state.phase == 0 && state.parentCount > 0 && state.childCount > 0 {
                            state.parentBase = state.parentCount; state.childBase = state.childCount;
                            let _ok = parent.set_active(false); state.phase = 1;
                        } else if state.phase == 1 {
                            if state.parentCount != state.parentBase || state.childCount != state.childBase { state.phase = 200; }
                            else { let _a = parent.set_active(true); let _b = child.set_active(false); state.phase = 2; }
                        } else if state.phase == 2 {
                            if state.parentCount != state.parentBase + 1 || state.childCount != state.childBase { state.phase = 201; }
                            else { let _ok = child.set_active(true); state.phase = 3; }
                        } else if state.phase == 3 {
                            if state.parentCount != state.parentBase + 2 || state.childCount != state.childBase + 1 { state.phase = 202; }
                            else { state.phase = 4; }
                        }
                    } }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(state.phase as long, 0, 0));
                }
                """);
        play(session -> {
            int phase = 0;
            for (int i = 0; i < 120 && phase != 4; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                phase = ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255;
                assertTrue(phase < 200, "Inactive UI update check failed at " + phase);
            }
            assertEquals(4, phase);
        });
    }

    @Test void uiCleanupFailureSurvivesAnotherAttachmentsPendingRetry() throws Exception {
        project("{\"scenes\":[{\"name\":\"Harness\",\"loaded\":true},{\"name\":\"HUD\",\"loaded\":false}]}");
        write("scenes/Harness.json", "{\"gameObjects\":[]}");
        var scene = ProjectSceneFiles.create(root, "HUD");
        var point = p.studio.api.project.EditorScene.UIPoint.TOP_LEFT;
        var pending = new p.studio.api.project.EditorScene.BehaviourUI("pending", "CleanupUI", null, Map.of("role", 1), Map.of());
        var failing = new p.studio.api.project.EditorScene.BehaviourUI("failing", "CleanupUI", null, Map.of("role", 2), Map.of());
        scene.setUI(java.util.List.of(new p.studio.api.project.EditorScene.GameObjectUI("root", "Root", 0, 0, 8, 8,
                point, point, java.util.List.of(pending, failing), java.util.List.of())));
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/probe/mod.barrel", "pub struct CleanupUI; pub rom CleanupUIDef; pub struct Stats; pub global stats;");
        write("src/probe/main.pbs", """
                import { BehaviourUI, GameObjectUI } from @core:scene/ui;
                import { Cleanable, STAGE_COMPLETE, STAGE_PENDING } from @core:scene;
                [BehaviourUI(name="CleanupUI")] rom CleanupUIDef { [Field(initial=0)] role: int; }
                declare struct Stats(pub mut failed: int, pub mut pending: int);
                declare global stats: Stats = new Stats(0, 0);
                declare struct CleanupUI with BehaviourUI(pub role: int, pub mut attempts: int) {
                    ctor attach(owner: GameObjectUI, config: CleanupUIDef) { this.role = config.role; this.attempts = 0; }
                }
                implements Cleanable for CleanupUI using actor {
                    fn cleanup(reached: int) -> int {
                        if actor.role == 2 { stats.failed += 1; return -17; }
                        actor.attempts += 1;
                        stats.pending += 1;
                        if actor.attempts == 1 { return STAGE_PENDING; }
                        return STAGE_COMPLETE;
                    }
                }
                """);
        write("src/main.pbs", """
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { SceneInstance, ScenePhase, LifecycleStage, start_play, advance_play, scenes } from @core:scene;
                import { stats } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct Check(pub mut scene: optional SceneInstance, pub mut phase: int) {
                    ctor make() { this.scene = none; this.phase = 0; }
                }
                declare global check: Check = new Check.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader(); let _started = start_play(assets.generated.scenePlay, scene_binder());
                    check.scene = some(scenes.load(assets.scenes.scene_hud));
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let scene = check.scene {
                        if check.phase == 0 && scene.state() == ScenePhase.Active { scene.unload(); check.phase = 1; }
                        else if check.phase == 1 && scene.state() == ScenePhase.CleanupFailed {
                            if let diagnostic = scene.cleanup_diagnostic() {
                                if diagnostic.stage == LifecycleStage.Cleanup && diagnostic.code == -17 &&
                                    diagnostic.objectId == "root" && diagnostic.behaviour == "CleanupUI" && diagnostic.field == "failing" &&
                                    stats.failed == 1 && stats.pending == 2 { check.phase = 2; } else { check.phase = 200; }
                            } else { check.phase = 200; }
                        } else if check.phase == 1 && scene.state() == ScenePhase.Unloaded { check.phase = 201; }
                    }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(check.phase as long, 0, 0));
                }
                """);
        play(session -> {
            int phase = 0;
            for (int i = 0; i < 120 && phase != 2; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                phase = ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255;
                assertTrue(phase < 200, "Cleanup failure was lost at " + phase);
            }
            assertEquals(2, phase, "Cleanup failure must survive a pending retry");
        });
    }

    @Test void customUIReferencesLinkPerSceneAndUnlinkOnUnload() throws Exception {
        project("{\"scenes\":[{\"name\":\"Harness\",\"loaded\":true},{\"name\":\"HUD\",\"loaded\":false}]}");
        write("scenes/Harness.json", "{\"gameObjects\":[]}");
        var scene = ProjectSceneFiles.create(root, "HUD");
        scene.add(null, "actor", "Actor");
        var point = p.studio.api.project.EditorScene.UIPoint.TOP_LEFT;
        var ref = new p.studio.api.project.EditorScene.BehaviourReferenceTarget("child");
        var reader = new p.studio.api.project.EditorScene.BehaviourUI("reader", "ReaderUI", null, Map.of(), Map.of("peer", ref, "terminal", new p.studio.api.project.EditorScene.BehaviourReferenceTarget("actor")));
        var target = new p.studio.api.project.EditorScene.BehaviourUI("target", "TargetUI", null, Map.of(), Map.of());
        var child = new p.studio.api.project.EditorScene.GameObjectUI("child", "Child", 0, 0, 4, 4, point, point, java.util.List.of(target), java.util.List.of());
        scene.setUI(java.util.List.of(new p.studio.api.project.EditorScene.GameObjectUI("root", "Root", 0, 0, 8, 8, point, point, java.util.List.of(reader), java.util.List.of(child))));
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/probe/mod.barrel", "pub struct Terminal; pub rom TerminalDef; pub struct ReaderUI; pub rom ReaderUIDef; pub struct TargetUI; pub rom TargetUIDef; pub struct State; pub global state;");
        write("src/probe/main.pbs", """
                import { BehaviourUI, GameObjectUI } from @core:scene/ui;
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Initializable, Cleanable, STAGE_COMPLETE } from @core:scene;
                [Behaviour(name="Terminal")] rom TerminalDef {}
                declare struct Terminal with Behaviour(pub serial: int) {
                    ctor attach(owner: GameObject, config: TerminalDef) { state.terminals += 1; this.serial = state.terminals; }
                }
                [BehaviourUI(name="TargetUI")] rom TargetUIDef {}
                [BehaviourUI(name="ReaderUI")] rom ReaderUIDef {
                    [BehaviourRef(target="TargetUI")] peer: int;
                    [BehaviourRef(target="Terminal")] terminal: int;
                    [BehaviourRef(target="TargetUI", allowMissing=true)] missing: int;
                }
                declare struct State(pub mut serial: int, pub mut terminals: int, pub mut linked: int, pub mut cleaned: int,
                    pub mut bad: bool, pub mut first: optional ReaderUI, pub mut second: optional ReaderUI) {
                    ctor make() { this.serial = 0; this.terminals = 0; this.linked = 0; this.cleaned = 0; this.bad = false; this.first = none; this.second = none; }
                }
                declare global state: State = new State.make();
                declare struct TargetUI with BehaviourUI(pub serial: int) {
                    ctor attach(owner: GameObjectUI, config: TargetUIDef) { state.serial += 1; this.serial = state.serial; }
                }
                declare struct ReaderUI with BehaviourUI(pub mut terminal: optional Terminal, pub mut peer: optional TargetUI, pub mut missing: optional TargetUI) {
                    ctor attach(owner: GameObjectUI, config: ReaderUIDef) { this.terminal = none; this.peer = none; this.missing = none; }
                }
                implements Initializable for ReaderUI using reader {
                    fn initialize() -> int {
                        if let terminal = reader.terminal {
                            if terminal.serial != state.linked + 1 { state.bad = true; }
                        } else { state.bad = true; }
                        if let peer = reader.peer {
                            if reader.missing.hasSome() || peer.serial != state.linked + 1 { state.bad = true; }
                        } else { state.bad = true; }
                        state.linked += 1;
                        if state.linked == 1 { state.first = some(reader); }
                        if state.linked == 2 { state.second = some(reader); }
                        return STAGE_COMPLETE;
                    }
                }
                implements Cleanable for ReaderUI using reader {
                    fn cleanup(reached: int) -> int {
                        if !reader.peer.hasSome() || !reader.terminal.hasSome() { state.bad = true; }
                        state.cleaned += 1; return STAGE_COMPLETE;
                    }
                }
                """);
        scene.attach("actor", "Terminal");
        write("src/main.pbs", """
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { SceneInstance, ScenePhase, start_play, advance_play, scenes } from @core:scene;
                import { state } from @lifecycle:probe;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct Check(pub mut a: optional SceneInstance, pub mut b: optional SceneInstance,
                    pub mut fresh: optional SceneInstance, pub mut phase: int) {
                    ctor make() { this.a = none; this.b = none; this.fresh = none; this.phase = 0; }
                }
                declare global check: Check = new Check.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader(); let _started = start_play(assets.generated.scenePlay, scene_binder());
                    check.a = some(scenes.load(assets.scenes.scene_hud));
                    check.b = some(scenes.load(assets.scenes.scene_hud));
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let a = check.a { if let b = check.b {
                        if check.phase == 0 && a.state() == ScenePhase.Active && b.state() == ScenePhase.Active {
                            if state.bad || state.linked != 2 { check.phase = 200; } else { a.unload(); check.phase = 1; }
                        } else if check.phase == 1 && a.state() == ScenePhase.Unloaded {
                            if let first = state.first { if let second = state.second {
                                if first.terminal.hasSome() || !second.terminal.hasSome() || first.peer.hasSome() || !second.peer.hasSome() || state.cleaned != 1 { check.phase = 201; }
                                else { check.fresh = some(scenes.load(assets.scenes.scene_hud)); check.phase = 2; }
                            } }
                        } else if check.phase == 2 {
                            if let fresh = check.fresh { if fresh.state() == ScenePhase.Active {
                                if state.bad || state.linked != 3 { check.phase = 202; } else { check.phase = 3; }
                            } }
                        }
                    } }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(check.phase as long, 0, 0));
                }
                """);
        play(session -> {
            int phase = 0;
            for (int i = 0; i < 120 && phase != 3; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                phase = ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255;
                assertTrue(phase < 200, "BehaviourUI reference check failed at " + phase);
            }
            assertEquals(3, phase, "BehaviourUI references should link, unlink and relink per scene");
        });
    }

    @Test void customBehaviourUIsRunLifecyclePerAttachmentAndSceneInstance() throws Exception {
        project("{\"scenes\":[{\"name\":\"Harness\",\"loaded\":true},{\"name\":\"HUD\",\"loaded\":false}]}");
        write("scenes/Harness.json", "{\"gameObjects\":[]}");
        var scene = ProjectSceneFiles.create(root, "HUD");
        var point = p.studio.api.project.EditorScene.UIPoint.TOP_LEFT;
        var one = new p.studio.api.project.EditorScene.BehaviourUI("one", "ProbeUI", null, Map.of("role", 1), Map.of());
        var two = new p.studio.api.project.EditorScene.BehaviourUI("two", "ProbeUI", null, Map.of("role", 2), Map.of());
        scene.setUI(java.util.List.of(new p.studio.api.project.EditorScene.GameObjectUI("hud", "HUD", 0, 0, 8, 8,
                point, point, java.util.List.of(one, two), java.util.List.of())));
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        String program = """
                import { BehaviourUI, GameObjectUI } from @core:scene/ui;
                import { Updatable, Blitable, Initializable, Preparable, Cleanable, STAGE_COMPLETE, REACHED_PREPARATION, SceneInstance, ScenePhase, start_play, advance_play, scenes } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                [BehaviourUI(name="ProbeUI")] rom ProbeUIDef { [Field(initial=0)] role: int; }
                declare struct Trace(pub mut built: int, pub mut initialized: int, pub mut prepared: int,
                    pub mut updated: int, pub mut drawn: int, pub mut cleaned: int, pub mut bad: bool);
                declare global trace: Trace = new Trace(0, 0, 0, 0, 0, 0, false);
                declare struct ProbeUI with BehaviourUI(pub role: int) {
                    ctor attach(owner: GameObjectUI, config: ProbeUIDef) {
                        this.role = config.role;
                        if owner.identifier() != "hud" { trace.bad = true; }
                        trace.built += this.role;
                    }
                }
                implements Initializable for ProbeUI using probe {
                    fn initialize() -> int { trace.initialized += probe.role; return STAGE_COMPLETE; }
                }
                implements Preparable for ProbeUI using probe {
                    fn prepare() -> int { trace.prepared += probe.role; return STAGE_COMPLETE; }
                }
                implements Updatable for ProbeUI using probe {
                    fn update() { trace.updated += probe.role; }
                }
                implements Blitable for ProbeUI using probe {
                    fn blit() { trace.drawn += probe.role; }
                }
                implements Cleanable for ProbeUI using probe {
                    fn cleanup(reached: int) -> int {
                        if reached != REACHED_PREPARATION { trace.bad = true; }
                        trace.cleaned += probe.role; return STAGE_COMPLETE;
                    }
                }
                declare struct Check(pub mut a: optional SceneInstance, pub mut b: optional SceneInstance, pub mut phase: int) {
                    ctor make() { this.a = none; this.b = none; this.phase = 0; }
                }
                declare global check: Check = new Check.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader();
                    let _started = start_play(assets.generated.scenePlay, scene_binder());
                    check.a = some(scenes.load(assets.scenes.scene_hud));
                    check.b = some(scenes.load(assets.scenes.scene_hud));
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let a = check.a { if let b = check.b {
                        if check.phase == 0 && a.state() == ScenePhase.Active && b.state() == ScenePhase.Active {
                            if trace.bad || trace.built != 6 || trace.initialized != 6 || trace.prepared != 6 { check.phase = 200; }
                            else { check.phase = 1; }
                        } else if check.phase == 1 && trace.updated >= 6 && trace.drawn >= 6 {
                            a.unload(); check.phase = 2;
                        } else if check.phase == 2 && a.state() == ScenePhase.Unloaded {
                            if trace.bad || trace.cleaned != 3 || b.state() != ScenePhase.Active { check.phase = 201; }
                            else { b.unload(); check.phase = 3; }
                        } else if check.phase == 3 && b.state() == ScenePhase.Unloaded {
                            if trace.bad || trace.cleaned != 6 { check.phase = 202; } else { check.phase = 4; }
                        }
                    } }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(check.phase as long, 0, 0));
                }
                """;
        int split = program.indexOf("declare struct Check");
        String imports = program.substring(0, program.indexOf("[BehaviourUI"));
        write("src/probe/mod.barrel", "pub struct ProbeUI; pub rom ProbeUIDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", program.substring(0, split));
        write("src/main.pbs", imports + "import { trace } from @lifecycle:probe;\n" + program.substring(split));
        play(session -> {
            int phase = 0;
            for (int i = 0; i < 120 && phase != 4; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                phase = ImageIO.read(new ByteArrayInputStream(outcome.capture().png())).getRGB(100, 16) >> 16 & 255;
                assertTrue(phase < 200, "BehaviourUI lifecycle failed at " + phase);
            }
            assertEquals(4, phase, "BehaviourUI instances must complete lifecycle independently");
        });
    }

    @Test void uiInstancesMutateIndependentlyAndRetireOnUnload() throws Exception {
        project("{\"scenes\":[{\"name\":\"Harness\",\"loaded\":true},{\"name\":\"HUD\",\"loaded\":false}]}");
        write("scenes/Harness.json", "{\"gameObjects\":[]}");
        var mapper = new ObjectMapper();
        var bankId = java.util.UUID.fromString("12345678-1234-1234-1234-123456789abc");
        var bank = Files.createDirectories(root.resolve("assets/hero"));
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) image.setRGB(x, y, 0xffff0000);
        var tile = bank.resolve("heart.png"); ImageIO.write(image, "png", tile.toFile());
        var secondTile = bank.resolve("heart2.png"); ImageIO.write(image, "png", secondTile.toFile());
        var manifest = mapper.createObjectNode().put("schema_version", 1).put("asset_uuid", bankId.toString()).put("name", "hero").put("type", "glyph_bank");
        manifest.putObject("preload").put("enabled", false);
        var output = manifest.putObject("output").put("format", "GLYPH/indexed_v1").put("codec", "NONE");
        output.putObject("metadata").put("tile_size", "8x8").put("specialization", "ui");
        output.putObject("pipeline").putArray("palettes").addObject().put("index", 0).put("palette_id", "red")
                .putObject("palette").putArray("rgba8888").add(0xff0000ff);
        var fingerprint = p.animation.AnimationRevision.of(Files.readAllBytes(tile));
        var artifacts = manifest.putArray("artifacts");
        artifacts.addObject().put("artifact_id", "heart").put("file", "heart.png").put("index", 0).put("fingerprint", fingerprint);
        artifacts.addObject().put("artifact_id", "heart2").put("file", "heart2.png").put("index", 1).put("fingerprint", fingerprint);
        mapper.writeValue(bank.resolve("asset.json").toFile(), manifest);
        var material = mapper.createObjectNode().put("schema_version", 1); material.putArray("palettes");
        var group = material.putArray("schemas").addObject().put("schema_id", "base").put("status", "ok").put("version", 1);
        group.putObject("material_indices").put("0", "#FF0000FF");
        var bindings = group.putArray("artifact_bindings");
        bindings.addObject().put("artifact_id", "heart").put("fingerprint", fingerprint);
        bindings.addObject().put("artifact_id", "heart2").put("fingerprint", fingerprint);
        mapper.writeValue(bank.resolve("glyph-material.json").toFile(), material);
        write("assets/.prometeu/index.json", "{\"schema_version\":1,\"next_asset_id\":2,\"assets\":[{\"asset_id\":1,\"asset_uuid\":\"" + bankId + "\",\"root\":\"hero\",\"included_in_build\":true}]}");
        var scene = ProjectSceneFiles.create(root, "HUD");
        var glyph = new p.studio.api.project.EditorScene.GlyphUI(bankId, "heart", "red");
        var link = new p.studio.api.project.EditorScene.BehaviourUI("link", "GlyphLink", null, Map.of(),
                Map.of("target", new p.studio.api.project.EditorScene.BehaviourReferenceTarget("refGlyph")));
        var child = new p.studio.api.project.EditorScene.GameObjectUI("child", "Child", 4, 0, 8, 8,
                p.studio.api.project.EditorScene.UIPoint.TOP_LEFT, p.studio.api.project.EditorScene.UIPoint.TOP_LEFT,
                java.util.List.of(new p.studio.api.project.EditorScene.BehaviourUI(java.util.UUID.randomUUID().toString(), "GlyphUI", glyph, java.util.Map.of(), java.util.Map.of()),
                        new p.studio.api.project.EditorScene.BehaviourUI(java.util.UUID.randomUUID().toString(), "GlyphUI", glyph, java.util.Map.of(), java.util.Map.of())), java.util.List.of());
        scene.setUI(java.util.List.of(new p.studio.api.project.EditorScene.GameObjectUI("parent", "Parent", 10, 0, 16, 16,
                p.studio.api.project.EditorScene.UIPoint.TOP_LEFT, p.studio.api.project.EditorScene.UIPoint.TOP_LEFT,
                java.util.List.of(link), java.util.List.of(child)),
                new p.studio.api.project.EditorScene.GameObjectUI("refGlyph", "Referenced glyph", 300, 100, 8, 8,
                        p.studio.api.project.EditorScene.UIPoint.TOP_LEFT, p.studio.api.project.EditorScene.UIPoint.TOP_LEFT,
                        java.util.List.of(new p.studio.api.project.EditorScene.BehaviourUI("ref-art", "GlyphUI", glyph, Map.of(), Map.of())), java.util.List.of())));
        write("src/probe/mod.barrel", "pub struct GlyphLink; pub rom GlyphLinkDef;");
        write("src/probe/main.pbs", """
                import { BehaviourUI, GameObjectUI, GlyphUI } from @core:scene/ui;
                import { Initializable } from @core:scene;
                [BehaviourUI(name="GlyphLink")] rom GlyphLinkDef { [BehaviourRef(target="GlyphUI")] target: int; }
                declare struct GlyphLink with BehaviourUI(pub mut target: optional GlyphUI) {
                    ctor attach(owner: GameObjectUI, config: GlyphLinkDef) { this.target = none; }
                }
                implements Initializable for GlyphLink using link {
                    fn initialize() -> int {
                        if let target = link.target { if target.set_glyph(1) { return 0; } }
                        return 2;
                    }
                }
                """);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                import { SceneInstance, ScenePhase, start_play, advance_play, scenes } from @core:scene;
                import { GameObjectUI, GlyphUI } from @core:scene/ui;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                declare struct Check(pub mut a: optional SceneInstance, pub mut b: optional SceneInstance,
                    pub mut fresh: optional SceneInstance, pub mut held: optional GameObjectUI, pub mut art: optional GlyphUI,
                    pub mut phase: int) {
                    ctor make() { this.a = none; this.b = none; this.fresh = none; this.held = none; this.art = none; this.phase = 0; }
                }
                declare global check: Check = new Check.make();
                [Init] fn init() -> void {
                    install_scene_bank_loader();
                    let _started = start_play(assets.generated.scenePlay, scene_binder());
                    check.a = some(scenes.load(assets.scenes.scene_hud));
                    check.b = some(scenes.load(assets.scenes.scene_hud));
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if let a = check.a { if let b = check.b {
                        if check.phase == 0 && a.state() == ScenePhase.Active && b.state() == ScenePhase.Active {
                            if let parent = a.ui_component("parent") { if let child = a.ui_component("child") {
                                if let other = b.ui_component("child") { if let glyph = child.glyph(0) { if let target = a.ui_component("refGlyph") { if let targetGlyph = target.glyph(0) {
                                    if child.left() != 14 || other.left() != 14 || parent.glyph(0).hasSome() || !child.glyph(1).hasSome() || targetGlyph.glyph_id() != 1 { check.phase = 200; }
                                    else { if let second = child.glyph(1) {
                                        if !parent.set_position(20, 0) || !child.set_position(6, 8) || !child.set_alignment(2, 4) || !glyph.set_glyph(1) || !second.set_active(false) || glyph.glyph_id() != 0 { check.phase = 204; }
                                        else { check.held = some(child); check.art = some(glyph); check.phase = 1; }
                                    } }
                                } } } }
                            } }
                        } else if check.phase == 1 {
                            if let child = check.held { if let glyph = check.art { if let other = b.ui_component("child") {
                                if child.left() != 38 || glyph.glyph_id() != 1 || other.left() != 14 { check.phase = 201; }
                                else { if let second = child.glyph(1) {
                                    if !glyph.set_active(false) || !second.set_active(true) { check.phase = 205; } else { check.phase = 2; }
                                } }
                            } } }
                        } else if check.phase == 2 {
                            a.unload(); check.phase = 3;
                        } else if check.phase == 3 && a.state() == ScenePhase.Unloaded {
                            if let child = check.held { if let glyph = check.art {
                                if child.set_position(0, 0) || glyph.set_glyph(0) || a.ui_component("child").hasSome() { check.phase = 202; }
                                else { check.fresh = some(scenes.load(assets.scenes.scene_hud)); check.phase = 4; }
                            } }
                        } else if check.phase == 4 {
                            if let fresh = check.fresh { if let child = fresh.ui_component("child") { if let glyph = child.glyph(0) {
                                if child.left() == 14 && glyph.glyph_id() == 0 { check.phase = 5; } else { check.phase = 203; }
                            } } }
                        }
                    } }
                    Gfx.fill_rect(100, 16, 8, 8, Color.rgb(check.phase as long, 0, 0));
                }
                """);
        play(session -> {
            int phase = 0;
            for (int i = 0; i < 120 && phase != 5; i++) {
                var outcome = session.advance(1, ignored -> {});
                assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
                assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
                var frame = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
                phase = frame.getRGB(100, 16) >> 16 & 255;
                assertTrue(phase < 200, "UI lifecycle check failed at " + phase);
                if (phase == 1) {
                    assertEquals(0xffff0000, frame.getRGB(14, 0), "Both instances begin at the authored position");
                    assertNotEquals(0xffff0000, frame.getRGB(42, 0));
                }
                if (phase == 2) {
                    assertEquals(0xffff0000, frame.getRGB(14, 0), "Second instance must remain independent");
                    assertEquals(0xffff0000, frame.getRGB(42, 0), "First extension must follow the changed component alignment");
                }
                if (phase == 3) assertEquals(0xffff0000, frame.getRGB(42, 0), "Second extension must follow the same alignment");
            }
            assertEquals(5, phase, "UI instances should be retired and recreated");
        });
    }

    @Test void compilesMaintainedSceneProjects() throws Exception {
        var mapper = new ObjectMapper();
        for (String property : java.util.List.of("studio.test.pong", "studio.test.workshop")) {
            var source = Path.of(System.getProperty(property));
            var name = source.getFileName().toString();
            var copy = root.resolve(name);
            p.studio.app.GameProjectFixture.copy(source, copy);
            var setup = new ProjectLocalStudioSetupStore(mapper);
            var project = new ProjectCatalogService(root, mapper, setup).openProject(copy);
            setup.save(project, new ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null));
            try (var workers = Executors.newSingleThreadExecutor(); var packer = Packer.bootstrap(mapper, ignored -> {})) {
                var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
                var build = new StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(layouts), packer.workspaceService(),
                        mapper, new ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest())
                        .withAssetPreflight(new AssetBudgetInspection(mapper, packer.workspaceService(), setup::load))
                        .withNativeSceneTarget(new p.studio.app.assets.AssetCapacityProfiles(mapper)::nativeSceneTarget)
                        .preparePlay(project, setup.load(project), ignored -> {}).completion().toCompletableFuture().get(90, TimeUnit.SECONDS);
                assertTrue(build.success(), () -> name + ": " + build.issues().stream().map(issue -> issue.toMap().toString()).toList());
                System.out.println("Scene migration compilation passed: " + name);
            }
        }
    }

    @Test void iterateEvaluatesTheSourceOnceAndSupportsNestedControlFlow() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                declare struct Source(pub mut calls: int, values: array<int>) {
                    fn get() -> array<int> { this.calls += 1; return this.values; }
                }
                [Frame] fn frame() -> void {
                    let values = new array<int>(3);
                    values[0] = 1; values[1] = 2; values[2] = 3;
                    let source = new Source(0, values);
                    let sum = 0;
                    iterate source.get() using value {
                        if value == 1 { continue; }
                        sum += value;
                        if value == 2 { break; }
                    }
                    Gfx.clear(Color.rgb((source.calls * 10 + sum) as long, 0, 0));
                }
                """);
        play(session -> assertFrame(session, 12));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "values.add(2);", "values.insert(0, 2);", "values.clearAt(0);",
            "let discarded = values.removeAt(0);", "values.clear();", "values.resize(2);",
            "values.reserve(100);", "values.trim();", "values[0] = 2;"
    })
    void iterateListDetectsEachMutation(String mutation) throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { list } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new list<int>(); values.add(1);
                    iterate values using value { MUTATION }
                }
                """.replace("MUTATION", mutation));
        play(session -> {
            var result = session.advance(1, ignored -> {});
            assertNotEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind(), mutation);
            assertCollectionCause(session);
        });
    }

    @Test void iterateListAllowsMutatingTheStoredObjects() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { list } from @sdk:collections;
                declare struct Box(pub mut value: int);
                [Frame] fn frame() -> void {
                    let values = new list<Box>();
                    let item = new Box(4);
                    values.add(item);
                    iterate values using box { box.value += 3; }
                    Gfx.clear(Color.rgb(item.value as long, 0, 0));
                }
                """);
        play(session -> assertFrame(session, 7));
    }

    @Test void iterateMapVisitsPairsAndDetectsReplacement() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        String program = """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { map } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new map<int, int>();
                    values[1] = 4; values[2] = 5;
                    let sum = 0;
                    iterate values using entry { sum += entry.value(); MUTATION }
                    Gfx.clear(Color.rgb(sum as long, 0, 0));
                }
                """;
        write("src/main.pbs", program.replace("MUTATION", ""));
        play(session -> assertFrame(session, 9));
        write("src/main.pbs", program.replace("MUTATION", "values[1] = 7;"));
        play(session -> {
            var result = session.advance(1, ignored -> {});
            assertNotEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind());
            assertCollectionCause(session);
        });
    }

    @Test void iterateSetVisitsEntriesAndDetectsMutation() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        String program = """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { set } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new set<int>();
                    let a = values.add(1); let b = values.add(2); let c = values.add(3);
                    let sum = 0;
                    iterate values using value { sum += value; MUTATION }
                    Gfx.clear(Color.rgb(sum as long, 0, 0));
                }
                """;
        write("src/main.pbs", program.replace("MUTATION", ""));
        play(session -> assertFrame(session, 6));
        write("src/main.pbs", program.replace("MUTATION", "values.clear();"));
        play(session -> {
            var result = session.advance(1, ignored -> {});
            assertNotEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind());
            assertCollectionCause(session);
        });
    }

    @Test void iterateStackUsesStackOrderAndDetectsMutation() throws Exception {
        checkQueueOrStack("stack", "push", 321);
    }

    @Test void iterateQueueUsesQueueOrderAndDetectsMutation() throws Exception {
        checkQueueOrStack("queue", "enqueue", 123);
    }

    @Test void iterateLinkedUsesListOrderAndDetectsMutation() throws Exception {
        checkQueueOrStack("linked", "add", 123);
    }

    private void checkQueueOrStack(String type, String add, int expected) throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        String program = """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { TYPE } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new TYPE<int>();
                    values.ADD(1); values.ADD(2); values.ADD(3);
                    let sum = 0;
                    iterate values using value { sum = sum * 10 + value; MUTATION }
                    Gfx.clear(Color.rgb(sum as long, 0, 0));
                }
                """.replace("TYPE", type).replace("ADD", add);
        // Encode the first two digits to stay within the color channel.
        write("src/main.pbs", program.replace("MUTATION", "").replace("sum as long", "(sum / 10) as long"));
        play(session -> assertFrame(session, expected / 10));
        write("src/main.pbs", program.replace("MUTATION", "values.clear();"));
        play(session -> {
            var result = session.advance(1, ignored -> {});
            assertNotEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind());
            assertCollectionCause(session);
        });
    }

    @Test void iterateListReadsEveryPresentValue() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { list } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new list<int>();
                    values.add(1); values.add(2); values.add(3);
                    let sum = 0;
                    iterate values using value { sum += value; }
                    Gfx.clear(Color.rgb(sum as long, 0, 0));
                }
                """);
        play(session -> assertFrame(session, 6));
    }

    @Test void iterateListDetectsChangesThroughAnAlias() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { list } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new list<int>();
                    values.add(1);
                    let alias = values;
                    iterate values using value { alias[0] = value + 1; }
                }
                """);
        play(session -> {
            var result = session.advance(1, ignored -> {});
            assertNotEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind());
            assertCollectionCause(session);
        });
    }

    @Test void iterateSnapshotSurvivesMutationAndContinue() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                import { list, Cursor } from @sdk:collections;
                [Frame] fn frame() -> void {
                    let values = new list<int>();
                    values.add(1); values.add(2); values.add(3);
                    let sum = 0;
                    let snapshot: Cursor<int> = values.cursor();
                    iterate values.cursor() using value {
                        if value == 1 { values.clear(); continue; }
                        sum += value;
                    }
                    iterate snapshot using value {
                        if let current = snapshot.current() {
                            if current != value { sum += 100; }
                        }
                        sum += value;
                    }
                    Gfx.clear(Color.rgb(sum as long, 0, 0));
                }
                """);
        play(session -> assertFrame(session, 11));
    }

    @Test void iterateArrayReadsPresentElementsAndSeesLaterWrites() throws Exception {
        project("{\"scenes\":[{\"name\":\"Empty\",\"loaded\":true}]}");
        write("scenes/Empty.json", "{\"gameObjects\":[]}");
        write("src/mod.barrel", "pub fn frame() -> void;");
        write("src/main.pbs", """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                [Frame] fn frame() -> void {
                    let values = new array<int>(4);
                    values[0] = 1;
                    values[2] = 3;
                    let sum = 0;
                    iterate values using value {
                        sum += value;
                        if value == 1 { values[2] = 7; }
                    }
                    Gfx.clear(Color.rgb(sum as long, 0, 0));
                }
                """);
        play(session -> assertFrame(session, 8));
    }

    @Test void resumesStagesOncePerFrameAndKeepsPeersAliveThroughReverseCleanup() throws Exception {
        project("""
                {"scenes":[{"name":"Ordered","loaded":true}]}
                """);
        writeMutualReferenceArena();
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        fixture("src/probe/main.pbs", "stages-probe.pbs");
        fixture("src/main.pbs", "stages-driver.pbs");
        play(session -> {
            assertFrameEventually(session, 12, 1, 0, 0, 0, 0, 1); // only second initialization pending
            assertFrame(session, 12, 2, 0, 0, 0, 0, 1);
            assertFrame(session, 12, 3, 12, 0, 0, 0, 2); // Ready
            assertFrame(session, 12, 3, 12, 1, 1, 0, 3); // Active
            assertFrame(session, 12, 3, 12, 1, 1, 0, 3); // parent disabled
            assertFrame(session, 12, 3, 12, 2, 1, 0, 3); // second disabled
            assertFrame(session, 12, 3, 12, 3, 2, 0, 3); // same instances resume
            assertFrame(session, 12, 3, 12, 3, 2, 2, 4); // pending reverse cleanup
            assertFrame(session, 12, 3, 12, 3, 2, 21, 5);
            assertFrame(session, 12, 3, 12, 3, 2, 21, 5); // duplicate unload is idempotent
        });
    }

    @Test void bindsTwoCopiesOfTheSameDefinitionToTheirOwnLaterPeers() throws Exception {
        project("""
                {"scenes":[{"name":"Ordered","loaded":true}]}
                """);
        writeMutualReferenceArena();
        var scenePath = root.resolve("scenes/Ordered.json");
        var sceneMapper = new ObjectMapper();
        var definition = (com.fasterxml.jackson.databind.node.ObjectNode) sceneMapper.readTree(scenePath.toFile());
        definition.put("autoEnter", false);
        sceneMapper.writeValue(scenePath.toFile(), definition);
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef;");
        fixture("src/probe/main.pbs", "instances-probe.pbs");
        fixture("src/main.pbs", "instances-driver.pbs");
        play(session -> {
            assertFrame(session, 0, 0);
            assertFrameEventually(session, 3, 3);
            assertFrame(session, 0, 4);
        });
    }

    private void writeMutualReferenceArena() throws Exception {
        write("scenes/Ordered.json", """
                {"gameObjects":[{"id":"parent","name":"Parent","children":[
                  {"id":"first","name":"First","behaviours":["Probe"],
                   "behaviourProperties":{"Probe":{"role":1,"peer":"second"}}},
                  {"id":"second","name":"Second","behaviours":["Probe"],
                   "behaviourProperties":{"Probe":{"role":2,"peer":"first"}}}
                ]}]}
                """);
    }

    @Test void activationRequestsFromOneSceneWaitForTheNextSharedBoundary() throws Exception {
        for (boolean reverse : new boolean[]{false, true}) {
        project("{\"scenes\":[{\"name\":\"Lead\",\"loaded\":true},{\"name\":\"Sender\",\"loaded\":false},{\"name\":\"Target\",\"loaded\":false}]}");
        write("scenes/Lead.json", "{\"gameObjects\":[]}");
        write("scenes/Sender.json", "{\"autoEnter\":true,\"gameObjects\":[{\"id\":\"sender\",\"name\":\"Sender\",\"behaviours\":[\"Sender\"]}]}");
        write("scenes/Target.json", "{\"autoEnter\":true,\"gameObjects\":[{\"id\":\"target\",\"name\":\"Target\",\"behaviours\":[\"Target\"]}]}");
        write("src/probe/mod.barrel", "pub struct Sender; pub rom SenderDef; pub struct Target; pub rom TargetDef; pub struct Trace; pub global trace;");
        write("src/probe/main.pbs", """
                import { Behaviour, GameObject } from @core:scene/arena;
                import { Updatable, SceneInstance, ScenePhase } from @core:scene;
                [Behaviour(name="Sender")] rom SenderDef {}
                [Behaviour(name="Target")] rom TargetDef {}
                declare struct Trace(pub mut targetScene: optional SceneInstance, pub mut sent: bool, pub mut before: int, pub mut ticks: int) {
                    ctor make() { this.targetScene = none; this.sent = false; this.before = 0; this.ticks = 0; }
                }
                declare global trace: Trace = new Trace.make();
                declare struct Sender with Behaviour { ctor attach(owner: GameObject, config: SenderDef) {} }
                declare struct Target with Behaviour { ctor attach(owner: GameObject, config: TargetDef) {} }
                implements Updatable for Sender using sender { fn update() {
                    if !trace.sent { if let scene = trace.targetScene { if scene.state() == ScenePhase.Active {
                        if let owner = scene.arena.find_object("target") { trace.before = trace.ticks; owner.set_active(false); trace.sent = true; }
                    } } }
                } }
                implements Updatable for Target using target { fn update() { trace.ticks += 1; } }
                """);
        write("src/mod.barrel", "pub fn init() -> void; pub fn frame() -> void;");
        write("src/main.pbs", """
                import { start_play, advance_play, scenes } from @core:scene;
                import { scene_binder } from @core:scene/bindings;
                import { trace } from @lifecycle:probe;
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;
                declare global stage: int = 0;
                [Init] fn init() -> void {
                    let _started = start_play(assets.generated.scenePlay, scene_binder());
                    if REVERSE_ORDER {
                        trace.targetScene = some(scenes.load(assets.scenes.scene_target));
                        let sender = scenes.load(assets.scenes.scene_sender);
                    } else {
                        let sender = scenes.load(assets.scenes.scene_sender);
                        trace.targetScene = some(scenes.load(assets.scenes.scene_target));
                    }
                }
                [Frame] fn frame() -> void {
                    advance_play();
                    if trace.sent {
                        if stage == 0 { if trace.ticks == trace.before + EXPECTED_DELTA { stage = 1; } else { stage = 9; } }
                        else { if stage == 1 { if trace.ticks == trace.before + EXPECTED_DELTA { stage = 2; } else { stage = 9; } } }
                    }
                    let ink = Color.rgb(stage as long, 0, 0); Gfx.clear(ink);
                }
                """.replace("REVERSE_ORDER", Boolean.toString(reverse)).replace("EXPECTED_DELTA", reverse ? "0" : "1"));
        play(session -> { assertFrameEventually(session, 1); assertFrame(session, 2); });
        }
    }

    @Test void capturesHookCommandsBeforeTransitioningEitherArena() throws Exception {
        for (boolean reverse : new boolean[]{false, true}) {
            project("""
                    {"scenes":[{"name":"Lead","loaded":true},{"name":"Sender","loaded":false},{"name":"Target","loaded":false}]}
                    """);
            write("scenes/Lead.json", "{\"gameObjects\":[]}");
            write("scenes/Sender.json", """
                    {"autoEnter":false,"gameObjects":[{"id":"sender","name":"Sender","behaviours":["Sender"]}]}
                    """);
            write("scenes/Target.json", """
                    {"autoEnter":false,"gameObjects":[{"id":"target","name":"Target"}]}
                    """);
            write("src/probe/mod.barrel", "pub struct Sender; pub rom SenderDef; pub struct Target; pub global target;");
            fixture("src/probe/main.pbs", "commands-probe.pbs");
            write("src/main.pbs", resource("commands-driver.pbs").replace("REVERSE_ORDER", Boolean.toString(reverse)));
            play(session -> {
                assertFrameEventually(session, 2); // premature enter was discarded
                assertFrame(session, 2); // initialize asks to enter Target
                assertFrame(session, 3); // next boundary applies the captured enter
                assertFrame(session, 5); // enter/unload in same snapshot resolves to unload
            });
        }
    }

    @Test void retriesFailedBootstrapWithoutReplacingItsDiagnosticOrStoppingAnIndependentArena() throws Exception {
        project("""
                {"scenes":[{"name":"Bad","loaded":true},{"name":"Next","loaded":true},{"name":"Ally","loaded":false}]}
                """);
        write("scenes/Bad.json", """
                {"gameObjects":[
                  {"id":"first","name":"First","behaviours":["Probe"],"behaviourProperties":{"Probe":{"role":1}}},
                  {"id":"middle","name":"Middle","behaviours":["Probe"],"behaviourProperties":{"Probe":{"role":2}}},
                  {"id":"last","name":"Last","behaviours":["Probe"],"behaviourProperties":{"Probe":{"role":3}}}
                ]}
                """);
        write("scenes/Next.json", "{\"gameObjects\":[]}");
        write("scenes/Ally.json", """
                {"autoEnter":true,"gameObjects":[{"id":"ally","name":"Ally","behaviours":["Probe"]}]}
                """);
        write("src/probe/mod.barrel", "pub struct Probe; pub rom ProbeDef; pub struct Trace; pub global trace;");
        fixture("src/probe/main.pbs", "retry-probe.pbs");
        fixture("src/main.pbs", "retry-driver.pbs");
        play(PbsArenaLifecycleInstalledRuntimeTest::assertRetrySequence);
    }

    private void project(String composition) throws Exception {
        write("prometeu.json", """
                {"name":"lifecycle","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        write("scenes/.play.json", composition);
        write("src/mod.barrel", "");
    }

    private void fixture(String path, String fixture) throws Exception { write(path, resource(fixture)); }

    private String resource(String fixture) throws Exception {
        try (var source = getClass().getResourceAsStream("/arena-lifecycle/" + fixture)) {
            assertNotNull(source, fixture);
            return new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private void write(String path, String value) throws Exception {
        Path file = root.resolve(path);
        Files.writeString(Files.createDirectories(file.getParent()).resolve(file.getFileName()), value);
    }

    private static void assertCollectionCause(HeadlessGateway.Session session) throws Exception {
        var fault=(Map<?,?>)session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault");
        assertNotNull(fault);
        var trap=(Map<?,?>)fault.get("trap");
        assertNotNull(trap);
        assertEquals(2,((Number)trap.get("code")).intValue());
        assertEquals(6,((Number)trap.get("opcode")).intValue());
        assertEquals(1,((Number)trap.get("causeCode")).intValue());
        assertEquals(fault.get("pc"),trap.get("pc"));
    }

    private static void assertFrame(HeadlessGateway.Session session, int... expected) throws Exception {
        var outcome = session.advance(1, ignored -> {});
        assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
        assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
        int[] actual = new int[expected.length];
        for (int i = 0; i < actual.length; i++) actual[i] = (image.getRGB(16 + i * 12, 16) >> 16) & 255;
        assertArrayEquals(expected, actual, () -> "frame=" + java.util.Arrays.toString(actual));
    }

    private static void assertFrameEventually(HeadlessGateway.Session session, int... expected) throws Exception {
        for (int attempt = 0; attempt < 120; attempt++) {
            var outcome = session.advance(1, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
            assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            int[] actual = new int[expected.length];
            for (int i = 0; i < actual.length; i++) actual[i] = (image.getRGB(16 + i * 12, 16) >> 16) & 255;
            if (java.util.Arrays.equals(expected, actual)) return;
            assertTrue(java.util.Arrays.stream(actual).allMatch(value -> value == 0)
                            || (expected.length == 7 && (java.util.Arrays.equals(actual, new int[] {12, 0, 0, 0, 0, 0, 0})
                            || java.util.Arrays.equals(actual, new int[] {12, 0, 0, 0, 0, 0, 1}))),
                    () -> "Unexpected lifecycle state " + java.util.Arrays.toString(actual));
        }
        fail("Expected lifecycle state was not reached: " + java.util.Arrays.toString(expected));
    }

    private static void assertRetrySequence(HeadlessGateway.Session session) throws Exception {
        int[] phases = {6, 6, 5, 2, 3};
        int stage = 0;
        int previousAllyTicks = -1;
        for (int attempt = 0; attempt < 120; attempt++) {
            var outcome = session.advance(1, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
            assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
            var image = ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
            int[] actual = new int[6];
            for (int i = 0; i < actual.length; i++) actual[i] = (image.getRGB(16 + i * 12, 16) >> 16) & 255;
            if (stage == 0 && actual[0] != 6) continue;
            assertEquals(1, actual[5], "original failure diagnostic remains valid");
            assertEquals(213, actual[2], "failed instance cleans up in reverse order exactly once");
            if (previousAllyTicks >= 0) assertEquals(previousAllyTicks + 1, actual[3], "independent arena keeps updating");
            else assertEquals(0, actual[3]);
            previousAllyTicks = actual[3];
            if (actual[0] == phases[stage]) {
                assertEquals(stage < 3 ? 12 : 123, actual[1], "prepare order");
                assertEquals(stage == 4 ? 1 : 0, actual[4], "next initial scene starts in order");
                stage++;
                if (stage == phases.length) return;
            } else {
                assertTrue(stage > 0 && (actual[0] == phases[stage - 1] || actual[0] == 0),
                        () -> "Unexpected retry phase " + java.util.Arrays.toString(actual));
            }
        }
        fail("Retry did not complete all lifecycle phases");
    }

    @FunctionalInterface
    private interface PlayCheck { void run(HeadlessGateway.Session session) throws Exception; }

    private void assertStructuralMutationRejected() throws Exception {
        var mapper = new ObjectMapper();
        var setup = new ProjectLocalStudioSetupStore(mapper);
        var project = new ProjectCatalogService(root.getParent(), mapper, setup).openProject(root);
        setup.save(project, new ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null));
        try (var workers = Executors.newSingleThreadExecutor(); var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var build = new StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(layouts), packer.workspaceService(),
                    mapper, new ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest())
                    .withAssetPreflight(new AssetBudgetInspection(mapper, packer.workspaceService(), setup::load))
                    .withNativeSceneTarget(new p.studio.app.assets.AssetCapacityProfiles(mapper)::nativeSceneTarget)
                    .preparePlay(project, setup.load(project), ignored -> {}).completion().toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertFalse(build.success(), "structural aliases must not be writable");
            assertTrue(build.issues().stream().anyMatch(issue -> issue.code().equals("E_SEM_FIELD_READ_ACCESS_DENIED")
                    && issue.message().contains("attached")), () -> build.issues().toString());
            assertTrue(build.issues().stream().anyMatch(issue -> issue.code().equals("E_SEM_FIELD_READ_ACCESS_DENIED")
                    && issue.message().contains("slots")), () -> build.issues().toString());
        }
    }

    private void play(PlayCheck check) throws Exception {
        var mapper = new ObjectMapper();
        var setup = new ProjectLocalStudioSetupStore(mapper);
        var project = new ProjectCatalogService(root.getParent(), mapper, setup).openProject(root);
        setup.save(project, new ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null));
        try (var workers = Executors.newSingleThreadExecutor(); var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var build = new StudioShipperService(p.studio.app.compiler.InstalledCompilerGateway.create(layouts), packer.workspaceService(),
                    mapper, new ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), mapper)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest())
                    .withAssetPreflight(new AssetBudgetInspection(mapper, packer.workspaceService(), setup::load))
                        .withNativeSceneTarget(new p.studio.app.assets.AssetCapacityProfiles(mapper)::nativeSceneTarget)
                    .preparePlay(project, setup.load(project), ignored -> {}).completion().toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertTrue(build.success(), () -> build.issues().stream().map(issue -> issue.toMap().toString()).toList().toString());
            var captureDirectory = System.getenv("SPATIAL_CAPTURE_DIRECTORY");
            if (captureDirectory != null) {
                var src = build.manifestPath().getParent();
                var dst = Path.of(captureDirectory, root.getFileName().toString());
                try (var files = java.nio.file.Files.walk(src)) {
                    for (var file : files.toList()) {
                        var target = dst.resolve(src.relativize(file));
                        if (java.nio.file.Files.isDirectory(file)) java.nio.file.Files.createDirectories(target);
                        else java.nio.file.Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            var session = new HeadlessProcessGateway(mapper, setup::load).boot(project, "arena-lifecycle", build);
            try {
                check.run(session);
            } finally {
                session.shutdown().toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
        }
    }
}
