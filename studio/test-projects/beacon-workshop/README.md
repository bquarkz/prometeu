# Beacon Workshop

Guide a repair robot around a 1280×768 workshop, pulse three beacons and reach
the exit. Two independent maintenance drones patrol the room. Contact returns
the robot to its authored starting position; lit beacons remain lit. Start
restarts the match. The camera follows the robot and is clamped to the room.
Three Scene UI indicators stay fixed at the top right: each lights when its
beacon is activated and returns to its unlit state on restart.

Open the project in Studio and use Play. The project includes its own art,
animations, glyph bank and tilemap; it does not require an external ROM.

| Control | Action |
| --- | --- |
| D-pad | Move in eight directions |
| A | Pulse in the current facing direction |
| Start | Restart the match |

## Scene composition

`scenes/Beacon Workshop.json` authors the robot, two drones, three beacons,
exit, equipment rack, map, camera and director as GameObjects. The Scene loads the sprite glyph bank in graphics slot 0, the terrain glyph bank
in graphics slot 1, and the scene tilemap in tilemap slot 0 and enters automatically. The Studio Play bootstrap
constructs, links, prepares, updates, draws and cleans up the behaviours through
the Scene lifecycle. The director holds typed references to the actors in its
own Scene instance; it does not use a global room singleton.

`RobotActor` and each `DroneActor` own independent live movement and controller
state. The robot's input buffer is configured on its `RobotActor` component.
The beacon components retain separate activation state. `MapActor` binds the
room tilemap. `CameraActor` follows the robot by moving its GameObject, while
the core `Camera2D` behaviour supplies the compositor camera; their GameObjects are
visible in the Scene hierarchy. The director coordinates contacts, pulses, victory and restart after actor movement.
A presentation behaviour asks the actors to update their renderers after those interactions,
and a separate HUD behaviour draws the overlay.
Each beacon is an instance of the Terminal prefab. Its
`BeaconIndicatorUI` reads the linked `BeaconActor` and updates its linked
`GlyphUI` during the UI update.

Scene transforms set the positions of the robot, drones, beacons and exit and are
the authoritative positions during Play. Their authored SpriteRenderers also make
them visible in the Scene View. Animation changes their renderer images at runtime;
the temporary pulse uses a runtime-owned renderer. Restart selects a new seeded arrangement for the beacons and resets the
patrol routes. The equipment rack is a single 64×256 sprite drawn by a
`SpriteRenderer` on the rack GameObject. Its transform sets the world position
and shared collision bounds. The compositor applies the camera to all world sprites.
Positions, collision rules and the patrol graph are game-local;
they are not general-purpose physics. The source is under `src/game`.

## Assets

`tools/author_assets.py` creates the original pixel artwork, tilemap, palettes,
glyph bindings and animation definitions. The sprite bank retains its original glyph IDs,
including the legacy floor and wall entries; the terrain bank provides separate
tilemap glyphs with IDs 0 and 1. It uses Python's standard library
and no external art.

```sh
python3 tools/author_assets.py
python3 tools/author_assets.py --check
```

Animation factories are generated from the registered glyph bank. Preserve the
source generator when editing its generated assets. The PBS knowledge build
packages this project as the installed Beacon Workshop example.
