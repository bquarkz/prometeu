#!/usr/bin/env python3
"""Compile and execute focused managed Scene lifecycle cases on a local runtime."""

import argparse
import importlib.util
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]
CORPUS = ROOT / "tooling/scripts/pbs-production-corpus/run.py"
spec = importlib.util.spec_from_file_location("pbs_corpus", CORPUS)
corpus = importlib.util.module_from_spec(spec)
spec.loader.exec_module(corpus)

HEADER = """import { Enableable, Disableable, Initializable, Cleanable, Updatable, scenes, SceneInstance, ScenePhase } from @core:scene;
import { GameObject, Behaviour, ArenaLow } from @core:scene/arena;
import { Log } from @sdk:log;
[Behaviour(name="Actor")] rom ActorDef {}
declare struct Actor with Behaviour(owner: GameObject, settings: ActorDef) {
    ctor attach(owner: GameObject, settings: ActorDef) { this.owner = owner; this.settings = settings; }
}
"""
HAPPY = (
    HEADER
    + """
[Behaviour(name="Controller")] rom ControllerDef {}
implements Enableable for Actor using actor { fn on_enable() -> int { if let current = scenes.initial_instance(assets.lab) { if current.state() != ScenePhase.Active { return 8; } if let live = ArenaLow.find_behaviour(current.arena, "actor", "Actor") { if !live.is_effectively_active() { return 10; } } } let logged = Log.event(2, "test.enabled", "test", "enabled"); return 0; } }
implements Disableable for Actor using actor { fn on_disable() -> int { if let current = scenes.initial_instance(assets.lab) { if current.state() != ScenePhase.Ready && current.state() != ScenePhase.Unloading { return 9; } if let live = ArenaLow.find_behaviour(current.arena, "actor", "Actor") { if live.is_effectively_active() { return 11; } } } let logged = Log.event(2, "test.disabled", "test", "disabled"); return 0; } }
declare struct Controller with Behaviour(pub mut ticks: int, pub mut target: optional SceneInstance) {
    ctor attach(owner: GameObject, settings: ControllerDef) { this.ticks = 0; this.target = none; }
}
implements Updatable for Controller using actor {
 fn on_update() {
    actor.ticks += 1;
    if actor.ticks == 1 { actor.target = scenes.initial_instance(assets.lab); }
    if let target = actor.target {
      if actor.ticks == 1 { let first = target.deactivate(); let second = target.activate(); if !first || !second { let logged = Log.event(4, "test.command.failed", "test", "cancel requests failed"); } }
      if actor.ticks == 2 { let first = target.deactivate(); let second = target.activate(); let third = target.deactivate(); if !first || !second || !third { let logged = Log.event(4, "test.command.failed", "test", "deactivate requests failed"); } }
      if actor.ticks == 4 { if target.state() == ScenePhase.Ready { let logged = Log.event(2, "test.ready", "test", "ready"); } let accepted = target.activate(); if !accepted { let logged = Log.event(4, "test.command.failed", "test", "activate failed"); } }
      if actor.ticks == 6 { if target.state() == ScenePhase.Active { let logged = Log.event(2, "test.active", "test", "active"); } let accepted = target.unload(); let rejected = target.activate(); if !accepted || rejected { let logged = Log.event(4, "test.command.failed", "test", "unload precedence failed"); } }
      if actor.ticks == 20 { if target.state() == ScenePhase.Unloaded { let repeated = target.unload(); let rejected = target.activate(); if !repeated || rejected { let logged = Log.event(4, "test.command.failed", "test", "terminal commands failed"); } let logged = Log.event(2, "test.unloaded", "test", "unloaded"); let reloaded = scenes.load(assets.lab); } }
    }
 }
}
"""
)
FAILURE = (
    HEADER
    + """
implements Initializable for Actor using actor { fn on_initialize() -> int { let logged = Log.event(2, "test.initialize", "test", "initialize"); return 7; } }
implements Cleanable for Actor using actor { fn on_cleanup(reached: int) -> int { let logged = Log.event(2, "test.cleanup", "test", "cleanup"); return 1; } }
"""
)
ENABLE_FAILURE = (
    HEADER
    + """
implements Enableable for Actor using actor { fn on_enable() -> int { return 7; } }
"""
)
ENABLE_SUCCESS = (
    HEADER
    + """
implements Enableable for Actor using actor { fn on_enable() -> int { let logged = Log.event(2, "test.enabled", "test", "enabled"); return 0; } }
"""
)
DISABLE_FAILURE = """import { Enableable, Disableable, Updatable } from @core:scene;
import { GameObject, Behaviour } from @core:scene/arena;
[Behaviour(name="Actor")] rom ActorDef {}
declare struct Actor with Behaviour(pub owner: GameObject, settings: ActorDef) {
    ctor attach(owner: GameObject, settings: ActorDef) { this.owner = owner; this.settings = settings; }
}
implements Enableable for Actor using actor { fn on_enable() -> int { return 0; } }
implements Disableable for Actor using actor { fn on_disable() -> int { return 9; } }
implements Updatable for Actor using actor { fn on_update() { actor.owner.set_active(false); } }
"""
RESERVATION_ORDER = (
    HEADER
    + """
import { Composer } from @sdk:composer;
implements Initializable for Actor using actor {
 fn on_initialize() -> int {
    let binding = Composer.reserve_tilemap(4, 0, 0, 0);
    let logged = Log.event(2, "test.reserve.succeeded", "test", "unexpected reservation");
    return 0;
 }
}
"""
)
HIERARCHY = """import { Enableable, Disableable, Updatable } from @core:scene;
import { GameObject, Behaviour } from @core:scene/arena;
import { Log } from @sdk:log;
[Behaviour(name="Actor")] rom ActorDef {}
declare struct Actor with Behaviour(pub owner: GameObject, settings: ActorDef) {
    ctor attach(owner: GameObject, settings: ActorDef) { this.owner = owner; this.settings = settings; }
}
implements Enableable for Actor using actor { fn on_enable() -> int { let logged = Log.event(2, "test.enabled", "test", "enabled {id}", 0, Log.text_field("id", actor.owner.definition.id)); if actor.owner.definition.id == "parent" { actor.owner.set_active(false); } return 0; } }
implements Disableable for Actor using actor { fn on_disable() -> int { let logged = Log.event(2, "test.disabled", "test", "disabled {id}", 0, Log.text_field("id", actor.owner.definition.id)); return 0; } }
implements Updatable for Actor using actor { fn on_update() {} }
"""
DYNAMIC = """import { Enableable, Disableable, Updatable, scenes, SceneInstance } from @core:scene;
import { GameObject, Behaviour, DynamicTicket, DYNAMIC_ACTIVE, DYNAMIC_FAILED } from @core:scene/arena;
import { dynamic_factory } from @core:scene/bindings;
import { Log } from @sdk:log;
[Behaviour(name="Actor")] rom ActorDef {}
[Behaviour(name="Controller")] rom ControllerDef {}
declare struct Actor with Behaviour(pub owner: GameObject, settings: ActorDef) {
    ctor attach(owner: GameObject, settings: ActorDef) { this.owner = owner; this.settings = settings; }
}
implements Enableable for Actor using actor { fn on_enable() -> int { let logged = Log.event(2, "test.enabled", "test", "enabled"); return 0; } }
implements Disableable for Actor using actor { fn on_disable() -> int { if actor.owner.effective_active() { return 9; } let logged = Log.event(2, "test.disabled", "test", "disabled"); return 0; } }
implements Updatable for Actor using actor { fn on_update() {} }
declare struct Controller with Behaviour(pub mut ticks: int, pub mut target: optional SceneInstance, pub mut ticket: optional DynamicTicket) {
    ctor attach(owner: GameObject, settings: ControllerDef) { this.ticks = 0; this.target = none; this.ticket = none; }
}
implements Updatable for Controller using actor {
 fn on_update() {
    actor.ticks += 1;
    if actor.ticks == 1 { actor.target = scenes.initial_instance(assets.lab); }
    if let target = actor.target {
      if actor.ticks == 2 { actor.ticket = some(target.arena.create_dynamic(assets.lab.objects[0], none, dynamic_factory())); }
      if actor.ticks == 20 { if let ticket = actor.ticket { if ticket.state() == DYNAMIC_ACTIVE { let logged = Log.event(2, "test.dynamic.active", "test", "dynamic active"); } if ticket.state() == DYNAMIC_FAILED { if let issue = ticket.failure() { let logged = Log.event(4, "test.dynamic.failed", "test", "{field}", 0, Log.text_field("field", issue.field)); } } let status = target.arena.destroy_dynamic(ticket); } }
    }
 }
}
"""
UI_HIERARCHY = (
    HEADER
    + """
import { GameObjectUI, BehaviourUI } from @core:scene/ui;
[BehaviourUI(name="Status")] rom StatusDef {}
declare struct Status with BehaviourUI(pub owner: GameObjectUI) {
    ctor attach(owner: GameObjectUI, settings: StatusDef) { this.owner = owner; }
}
implements Enableable for Status using status {
 fn on_enable() -> int {
    let logged = Log.event(2, "test.ui.enabled", "test", "enabled {id}", 0, Log.text_field("id", status.owner.identifier()));
    if status.owner.identifier() == "uparent" { let accepted = status.owner.set_active(false); }
    return 0;
 }
}
implements Disableable for Status using status {
 fn on_disable() -> int { let logged = Log.event(2, "test.ui.disabled", "test", "disabled {id}", 0, Log.text_field("id", status.owner.identifier())); return 0; }
}
"""
)
CLEANUP_FAILURE = (
    HEADER
    + """
[Behaviour(name="Second")] rom SecondDef {}
declare struct Second with Behaviour(owner: GameObject, settings: SecondDef) {
    ctor attach(owner: GameObject, settings: SecondDef) { this.owner = owner; this.settings = settings; }
}
implements Initializable for Actor using actor { fn on_initialize() -> int { return 7; } }
implements Cleanable for Actor using actor { fn on_cleanup(reached: int) -> int { let logged = Log.event(2, "test.cleanup.first", "test", "first"); return 9; } }
implements Cleanable for Second using second { fn on_cleanup(reached: int) -> int { let logged = Log.event(2, "test.cleanup.second", "test", "second"); return 0; } }
"""
)
CLEANUP_LINKS = (
    HEADER
    + """
import { GameObjectUI, BehaviourUI } from @core:scene/ui;
[BehaviourUI(name="Status")] rom StatusDef {}
[Behaviour(name="Controller")] rom ControllerDef {}
declare struct Status with BehaviourUI() { ctor attach(owner: GameObjectUI, settings: StatusDef) {} }
implements Cleanable for Actor using actor {
 fn on_cleanup(reached: int) -> int {
    if let current = scenes.initial_instance(assets.lab) { if let component = current.ui_component("uparent") {
        let logged = Log.event(2, "test.cleanup.ui", "test", "ui retained"); return 0;
    } }
    return 17;
 }
}
declare struct Controller with Behaviour(pub mut ticks: int, pub mut target: optional SceneInstance) {
    ctor attach(owner: GameObject, settings: ControllerDef) { this.ticks = 0; this.target = none; }
}
implements Updatable for Controller using actor {
 fn on_update() {
    actor.ticks += 1;
    if actor.ticks == 1 { actor.target = scenes.initial_instance(assets.lab); }
    if let target = actor.target {
      if actor.ticks == 2 { target.unload(); }
      if actor.ticks == 20 { if target.state() == ScenePhase.Unloaded { let logged = Log.event(2, "test.unloaded", "test", "unloaded"); } }
    }
 }
}
"""
)
READY = (
    HEADER
    + """
[Behaviour(name="Controller")] rom ControllerDef {}
implements Enableable for Actor using actor { fn on_enable() -> int { let logged = Log.event(2, "test.enabled", "test", "enabled"); return 0; } }
declare struct Controller with Behaviour(pub mut ticks: int) {
    ctor attach(owner: GameObject, settings: ControllerDef) { this.ticks = 0; }
}
implements Updatable for Controller using actor {
 fn on_update() {
    actor.ticks += 1;
    if let target = scenes.initial_instance(assets.lab) {
      if actor.ticks == 10 { if target.state() == ScenePhase.Ready { let logged = Log.event(2, "test.ready", "test", "ready"); } }
      if actor.ticks == 30 { let accepted = target.activate(); }
    }
 }
}
"""
)


STOP_TIMEOUT = (
    HEADER
    + """
implements Enableable for Actor using actor { fn on_enable() -> int { let logged = Log.event(2, "test.enabled", "test", "enabled"); return 0; } }
implements Cleanable for Actor using actor { fn on_cleanup(reached: int) -> int { let logged = Log.event(2, "test.cleanup", "test", "cleanup"); return 1; } }
"""
)


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value), encoding="utf-8")


def prepare(root):
    project = root / "project"
    assets = project / "assets"
    (project / "src/game").mkdir(parents=True)
    write_json(
        project / "prometeu.json",
        {
            "name": "lab",
            "version": "1.0.0",
            "language": "pbs",
            "stdlib": "1",
            "target": "Game",
            "manifest_version": 2,
            "app_id": "12345678-1234-4234-8234-1234deadbeef",
            "identity_sha256": "a" * 64,
            "dependencies": [],
        },
    )
    shutil.copytree(
        ROOT / "studio/test-projects/beacon-workshop/assets/terrain", assets / "terrain"
    )
    write_json(
        assets / "room/asset.json",
        {
            "schema_version": 1,
            "asset_uuid": "baec0001-2026-4000-8000-000000000002",
            "name": "Lifecycle room",
            "type": "scene_bank",
            "preload": {"enabled": False},
            "output": {"format": "SCENE/tilemap_v1", "codec": "NONE"},
        },
    )
    write_json(
        assets / "room/scene-bank.pack-request.json",
        {
            "schema_version": 1,
            "format": "SCENE/tilemap_v1",
            "version": 1,
            "layers": [
                {
                    "active": True,
                    "glyph_asset_id": 100,
                    "tile_size": 32,
                    "parallax_factor_x": 1.0,
                    "parallax_factor_y": 1.0,
                    "width": 40,
                    "height": 24,
                    "tiles": [
                        {
                            "active": True,
                            "glyph_id": int(x in (0, 39) or y in (0, 23)),
                            "palette_id": 0,
                            "flip_x": False,
                            "flip_y": False,
                        }
                        for y in range(24)
                        for x in range(40)
                    ],
                }
            ],
        },
    )
    write_json(
        assets / ".prometeu/index.json",
        {
            "schema_version": 1,
            "next_asset_id": 101,
            "assets": [
                {"asset_id": 10, "root": "lab", "included_in_build": True},
                {"asset_id": 11, "root": "control", "included_in_build": True},
                {
                    "asset_id": 1,
                    "asset_uuid": "baec0001-2026-4000-8000-000000000002",
                    "root": "room",
                    "included_in_build": True,
                },
                {
                    "asset_id": 100,
                    "asset_uuid": "baec0001-2026-4000-8000-000000000004",
                    "root": "terrain",
                    "included_in_build": True,
                },
            ],
        },
    )
    for folder, scene in [("lab", "Lab"), ("control", "Control")]:
        write_json(
            assets / folder / "asset.json",
            {"type": "rom", "model": "SceneDef", "authoring": {"scene": scene}},
        )
    write_json(
        project / "scenes/Lab.json",
        {
            "gameObjects": [{"id": "actor", "name": "Actor", "behaviours": ["Actor"]}],
            "banks": [{"tilemap_uuid": "baec0001-2026-4000-8000-000000000002", "slot": 0}],
            "tilemaps": [{"slot": 0, "layer": 4, "x": 10, "y": 20}],
        },
    )
    write_json(
        project / "scenes/Control.json",
        {"gameObjects": [{"id": "controller", "name": "Controller", "behaviours": ["Controller"]}]},
    )
    (project / "src/game/mod.barrel").write_text(
        "pub struct Actor; pub rom ActorDef; pub struct Controller; pub rom ControllerDef;",
        encoding="utf-8",
    )
    cart = root / "cartridge"
    cart.mkdir()
    write_json(
        cart / "manifest.json",
        {
            "magic": "PMTU",
            "cartridge_version": 2,
            "app_id": "12345678-1234-4234-8234-1234deadbeef",
            "identity_sha256": "a" * 64,
            "title": "Scene lifecycle test",
            "app_version": "1.0.0",
            "app_mode": "Game",
            "capabilities": ["scene", "composer", "system", "asset", "log"],
        },
    )
    raw = (ROOT / "runtime/test-cartridges/stress-console/assets.pa").read_bytes()
    size = struct.unpack_from("<I", raw, 8)[0]
    offset = struct.unpack_from("<Q", raw, 12)[0]
    header = json.loads(raw[32 : 32 + size])
    header["preload"] = [{"asset_id": 100, "slot": 0}]
    encoded = json.dumps(header, separators=(",", ":")).encode()
    (cart / "assets.pa").write_bytes(
        struct.pack("<4sIIQIII", b"ASPA", 1, len(encoded), 32 + len(encoded), 0, 0, 0)
        + encoded
        + raw[offset:]
    )
    return project, cart


def run_case(
    root,
    project,
    cart,
    compiler,
    runtime,
    classpath,
    source,
    two,
    *,
    conflict=False,
    shared=False,
    hierarchy=False,
    ready=False,
    many=False,
    empty=False,
    dynamic=False,
    ui=False,
    multiple=False,
    missing_glyph=False,
):
    pack = cart / "assets.pa"
    raw = pack.read_bytes()
    header_len = struct.unpack_from("<I", raw, 8)[0]
    payload_offset = struct.unpack_from("<Q", raw, 12)[0]
    header = json.loads(raw[32 : 32 + header_len])
    header["preload"] = [] if missing_glyph else [{"asset_id": 100, "slot": 0}]
    encoded = json.dumps(header, separators=(",", ":")).encode()
    pack.write_bytes(
        struct.pack("<4sIIQIII", b"ASPA", 1, len(encoded), 32 + len(encoded), 0, 0, 0)
        + encoded
        + raw[payload_offset:]
    )
    (project / "src/game/main.pbs").write_text(source, encoding="utf-8")
    (project / "src/game/mod.barrel").write_text(
        "pub struct Actor; pub rom ActorDef;"
        + (" pub struct Controller; pub rom ControllerDef;" if two else "")
        + (" pub struct Status; pub rom StatusDef;" if ui else "")
        + (" pub struct Second; pub rom SecondDef;" if multiple else ""),
        encoding="utf-8",
    )
    control = {
        "gameObjects": [{"id": "controller", "name": "Controller", "behaviours": ["Controller"]}]
        if two
        else []
    }
    if conflict or shared:
        control["banks"] = [{"tilemap_uuid": "baec0001-2026-4000-8000-000000000002", "slot": 0}]
        control["tilemaps"] = [{"slot": 0, "layer": 4 if conflict else 5, "x": 0, "y": 0}]
    write_json(project / "scenes/Control.json", control)
    lab = json.loads((project / "scenes/Lab.json").read_text())
    lab["autoEnter"] = not ready
    lab["banks"] = (
        [] if empty else [{"tilemap_uuid": "baec0001-2026-4000-8000-000000000002", "slot": 0}]
    )
    lab["tilemaps"] = [
        {"slot": 0, "layer": layer, "x": 10, "y": 20}
        for layer in ([] if empty else range(8) if many else [4])
    ]
    lab["gameObjects"] = (
        [
            {
                "id": "parent",
                "name": "Parent",
                "behaviours": ["Actor"],
                "children": [{"id": "child", "name": "Child", "behaviours": ["Actor"]}],
            }
        ]
        if hierarchy
        else [{"id": "actor", "name": "Actor", "behaviours": ["Actor"]}]
    )
    if dynamic:
        lab["gameObjects"][0]["behaviours"].append("SpriteRenderer")
        lab["gameObjects"][0]["behaviourProperties"] = {
            "SpriteRenderer": {
                "tile": {"bank": "baec0001-2026-4000-8000-000000000004", "member": "floor"},
                "palette": {
                    "bank": "baec0001-2026-4000-8000-000000000004",
                    "member": "original:workshop",
                },
            }
        }
    if multiple:
        lab["gameObjects"][0]["behaviours"].append("Second")
    if ui:

        def ui_node(identifier, children):
            return {
                "id": identifier,
                "name": identifier,
                "x": 0,
                "y": 0,
                "width": 8,
                "height": 8,
                "anchor": "TOP_LEFT",
                "pivot": "TOP_LEFT",
                "behaviours": [
                    {
                        "id": "status",
                        "type": "Status",
                        "glyph": None,
                        "properties": {},
                        "references": {},
                        "vectors": {},
                    }
                ],
                "children": children,
            }

        lab["ui"] = [ui_node("uparent", [ui_node("uchild", [])])]
    else:
        lab.pop("ui", None)
    write_json(project / "scenes/Lab.json", lab)
    subprocess.run(
        [
            "java",
            "-cp",
            classpath,
            "SceneLifecycleProbe",
            str(project),
            str(compiler),
            str(cart / "program.pbx"),
            "ready" if ready else "two" if two else "one",
        ],
        check=True,
    )
    session = corpus.Session(runtime, root)
    try:
        session.event()
        session.call(
            "initialize",
            {
                "protocolVersion": {"major": 2, "minor": 0},
                "requiredCapabilities": [
                    "boot",
                    "advance",
                    "capture",
                    "get_state",
                    "get_fault",
                    "shutdown",
                    "log_read",
                ],
            },
        )
        session.call("boot", {"path": str(cart)})
        if ready:
            session.call("advance", {"frames": 25})
            before = session.call("capture")["data"]
            initial_events = session.call("get_logs", {"afterSequence": None, "limit": 256})[
                "events"
            ]
            assert any(event["name"] == "test.ready" for event in initial_events), initial_events
            assert not any(event["name"] == "test.enabled" for event in initial_events), (
                initial_events
            )
            advance = session.call("advance", {"frames": 95})
            assert before != session.call("capture")["data"], (
                "tilemap frame did not change after activation"
            )
        else:
            advance = session.call("advance", {"frames": 120})
        events = session.call("get_logs", {"afterSequence": None, "limit": 256})["events"]
        return advance, [(event["name"], event["message"]) for event in events]
    finally:
        session.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--compiler", type=Path, required=True)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument(
        "--host-stop", action="store_true", help="also run the local desktop-host STOP timeout test"
    )
    args = parser.parse_args()
    distribution, compiler, runtime = (
        path.resolve(strict=True) for path in (args.distribution, args.compiler, args.runtime)
    )
    with tempfile.TemporaryDirectory(prefix="prometeu-scene-lifecycle-") as temp:
        root = Path(temp)
        project, cart = prepare(root)
        classpath = f"{root}:{distribution / 'lib'}/*"
        subprocess.run(
            [
                "javac",
                "-cp",
                classpath,
                "-d",
                str(root),
                str(Path(__file__).with_name("SceneLifecycleProbe.java")),
            ],
            check=True,
        )
        advance, events = run_case(root, project, cart, compiler, runtime, classpath, HAPPY, True)
        names = [name for name, _ in events if name.startswith("test.")]
        assert advance["stop"] == "completed" and names == [
            "test.enabled",
            "test.disabled",
            "test.ready",
            "test.enabled",
            "test.active",
            "test.disabled",
            "test.unloaded",
            "test.enabled",
        ], (advance, names)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, HAPPY, True, shared=True
        )
        names = [name for name, _ in events if name.startswith("test.")]
        assert advance["stop"] == "completed" and names == [
            "test.enabled",
            "test.disabled",
            "test.ready",
            "test.enabled",
            "test.active",
            "test.disabled",
            "test.unloaded",
            "test.enabled",
        ], (advance, names)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, READY, True, ready=True
        )
        assert (
            advance["stop"] == "completed"
            and sum(name == "test.enabled" for name, _ in events) == 1
        ), (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, ENABLE_SUCCESS, False, many=True
        )
        assert (
            advance["stop"] == "completed"
            and sum(name == "test.enabled" for name, _ in events) == 1
        ), (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, ENABLE_SUCCESS, False, empty=True
        )
        assert (
            advance["stop"] == "completed"
            and sum(name == "test.enabled" for name, _ in events) == 1
        ), (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, HIERARCHY, False, hierarchy=True
        )
        messages = [
            message for name, message in events if name in ("test.enabled", "test.disabled")
        ]
        assert advance["stop"] == "completed" and messages == [
            "enabled parent",
            "enabled child",
            "disabled child",
            "disabled parent",
        ], (advance, messages)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, DYNAMIC, True, dynamic=True
        )
        names = [name for name, _ in events if name.startswith("test.")]
        assert advance["stop"] == "completed" and names == [
            "test.enabled",
            "test.enabled",
            "test.dynamic.active",
            "test.disabled",
        ], (advance, events)
        advance, events = run_case(root, project, cart, compiler, runtime, classpath, DYNAMIC, True)
        assert advance["stop"] == "faulted" and any(
            name == "scene.lifecycle.failed" and "dynamic behaviours" in message
            for name, message in events
        ), (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, UI_HIERARCHY, False, ui=True
        )
        messages = [
            message for name, message in events if name in ("test.ui.enabled", "test.ui.disabled")
        ]
        assert advance["stop"] == "completed" and messages == [
            "enabled uparent",
            "enabled uchild",
            "disabled uchild",
            "disabled uparent",
        ], (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, CLEANUP_LINKS, True, ui=True
        )
        names = [name for name, _ in events if name.startswith("test.")]
        assert advance["stop"] == "completed" and names == ["test.cleanup.ui", "test.unloaded"], (
            advance,
            events,
        )
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, CLEANUP_FAILURE, False, multiple=True
        )
        names = [name for name, _ in events]
        assert advance["stop"] == "faulted" and names.index("scene.lifecycle.failed") < names.index(
            "test.cleanup.first"
        ) < names.index("scene.cleanup.failed") < names.index("test.cleanup.second"), (
            advance,
            events,
        )
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, HAPPY, True, conflict=True
        )
        assert advance["stop"] == "faulted" and "tilemap reserve" in str(advance.get("fault")), (
            advance,
            events,
        )
        assert any(name == "tilemap.operation_failed" for name, _ in events), events
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, RESERVATION_ORDER, False
        )
        assert (
            advance["stop"] == "faulted"
            and "tilemap reserve" in str(advance.get("fault"))
            and not any(name == "test.reserve.succeeded" for name, _ in events)
        ), (advance, events)
        advance, events = run_case(
            root,
            project,
            cart,
            compiler,
            runtime,
            classpath,
            ENABLE_SUCCESS,
            False,
            missing_glyph=True,
        )
        assert advance["stop"] == "faulted" and "tilemap reserve" in str(advance.get("fault")), (
            advance,
            events,
        )
        assert any(
            name == "tilemap.operation_failed" and "glyph" in message.lower()
            for name, message in events
        ), events
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, FAILURE, False
        )
        names = [name for name, _ in events]
        assert (
            advance["stop"] == "faulted"
            and names.index("scene.lifecycle.failed") < names.index("test.cleanup")
            and names.count("test.cleanup") == 60
            and any(
                name == "scene.cleanup.timeout" and "actor Actor" in message
                for name, message in events
            )
        ), (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, ENABLE_FAILURE, False
        )
        assert advance["stop"] == "faulted" and any(
            name == "scene.activation.failed" and "on_enable" in message for name, message in events
        ), (advance, events)
        advance, events = run_case(
            root, project, cart, compiler, runtime, classpath, DISABLE_FAILURE, False
        )
        assert advance["stop"] == "faulted" and any(
            name == "scene.activation.failed" and "on_disable" in message
            for name, message in events
        ), (advance, events)
        if args.host_stop:
            advance, events = run_case(
                root, project, cart, compiler, runtime, classpath, STOP_TIMEOUT, False
            )
            assert advance["stop"] == "completed" and any(
                name == "test.enabled" for name, _ in events
            ), (advance, events)
            env = os.environ.copy()
            env["PROMETEU_SCENE_CLEANUP_CART"] = str(cart)
            subprocess.run(
                [
                    "cargo",
                    "test",
                    "-p",
                    "prometeu-host-desktop-winit",
                    "--test",
                    "studio_process",
                    "scene_cleanup_timeout_reports_fault_and_drains_logs",
                    "--",
                    "--ignored",
                ],
                cwd=ROOT / "runtime",
                env=env,
                check=True,
            )
        print(
            "Scene lifecycle: transitions, tilemap layer reuse, cleanup timeout and hook failure passed"
        )


if __name__ == "__main__":
    main()
