# Sprite and animation

`@core:sprite` and `@core:animation` are ordinary PBS stdlib modules. Use
`make_sprite` or `animator_builder`; their private constructors are unavailable
to games. `src/animation.pbs` demonstrates a static sprite, Loop and Once clips,
external palette/position and two independent animators built from one builder.

Call `play` when the action changes and call `advance` to continue it. Repeating
`play` or `select`, including the current name, resets the cursor and phase.
Ticks are explicit game ticks; no timer runs inside Animator. Assignment aliases
the same animator; another `build` creates independent clips and playback.
A Once clip finishes after the last frame's full duration and retains its image.

For authored definitions, select a registered glyph bank in Studio Assets and
create animators/clips/frames. Save `animations.studio.json` through the editor
or task-authorized `studio_animation_update`. Glyph identity and fingerprints are
validated against the current bank. Drift blocks preview/build until explicit
prepare/apply rebind; review the proposed old/new bindings before applying it.
Palette, position and runtime bank slot are never persisted in this definition.

For bank UUID `12345678-1234-1234-1234-123456789abc` and animator ID `hero`:

```pbs
import { create_hero } from @app:generated/animations/b_12345678123412341234123456789abc;
import { Animator, AnimationError } from @core:animation;
import { Composer } from @sdk:composer;
import { Log } from @sdk:log;

declare struct HeroSlot(pub mut value: optional Animator) {
    ctor make() { this.value = none; }
}
declare global hero: HeroSlot = new HeroSlot.make();
declare global animation_failed: bool = false;

fn initialize_hero() -> result<AnimationError> {
    let value = create_hero(3)!;
    value.play("idle")!;
    hero.value = some(value);
    return ok(());
}
fn recover_initialization() -> result<AnimationError> {
    handle initialize_hero() { _ -> {
        animation_failed = true;
        let _emitted = Log.event(4, "example.animation.init_failed", "example.animation", "Unable to initialize hero animation");
        ok(())
    } };
    return ok(());
}
fn recover_frame() -> result<AnimationError> {
    if animation_failed { return ok(()); }
    if let value = hero.value {
        handle value.advance(1) { _ -> {
            animation_failed = true;
            let _emitted = Log.event(4, "example.animation.advance_failed", "example.animation", "Unable to advance hero animation");
            ok(())
        } };
        if animation_failed { return ok(()); }
        // Scene binding and bank-slot preload belong to project setup.
        let image = value.sprite();
        if Composer.emit_screen_sprite(image.glyph_id, 0, 32, 32, 1,
                                image.bank_id, false, false, 0) != 0 {
            animation_failed = true;
            let _emitted = Log.event(4, "example.animation.emit_failed", "example.animation", "Unable to emit hero sprite");
        }
    }
    return ok(());
}
[Init] fn init() -> void { recover_initialization(); }
[Frame] fn frame() -> void { recover_frame(); }
```

PBS requires `handle` inside a result-returning callable. The two recovery helpers
consume every domain error and always return `ok`; the required `void` hooks discard
only that already-recovered result. Do not discard a raw factory/update result or
try to propagate it from a `void` hook. The directly constructed holder avoids a
procedural factory or `none` expression in a global initializer.

The example above illustrates lifetime and error handling for the named authored
bank; it does not supply that bank or a complete scene. Construct once, retain the
same instance, advance explicitly during update and query its current sprite during
drawing. Change action clips only on transitions. Repeating a draw must not advance
time, and repeating `play` each frame restarts the animation.

For a complete project with original assets, input, composed body/tool animation,
two independent autonomous actors and a play/win/restart loop, use **Beacon Workshop**.
Its installed reference prefix is `pbs:example:game:1:beacon-workshop/`; start with
`README.md` and `distribution.json`. Its canonical editable source is Studio's
`test-projects/beacon-workshop`. The build projects that source into the installed
corpus, including the registered banks and authored animation definitions.

The virtual module is reproducible and read-only. Its CodeLens opens the original
JSON field in Studio. A changed definition invalidates older source revisions;
navigate again to obtain the current definition. Existing projects without a
sidecar publish no animation factories. Compilation with included definitions
requires the configured Packer layout resolver.

Result calls preserve a typed status plus the complete payload. Use `!` to
propagate the same declared error, or `handle` for a selected recovery/remapping.
Neither catches VM traps. See PBS specification chapter 27 for errors, bounds,
state transitions, ownership and the zero-allocation playback contract.
