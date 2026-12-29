# Host ABI and Syscalls

Domain: host ABI structure
Function: normative

This chapter defines the structural ABI between the PVM and the host environment.

It focuses on:

- syscall identity;
- load-time resolution;
- instruction-level call semantics;
- metadata shape;
- argument and return-slot contract.

Operational policies such as capabilities, fault classes, determinism, GC interaction, budgeting, and blocking are split into a companion chapter.

Debug tooling and certification are host-owned concerns. This chapter therefore excludes general-purpose guest-visible debug syscalls from the canonical public ABI.

## 1 Design Principles

The syscall ABI follows these rules:

1. **Stack-based ABI**: arguments and return values are passed through VM slots.
2. **Canonical identity**: host services are named by stable `(module, name, version)`.
3. **Load-time resolution**: symbolic host bindings are resolved before execution.
4. **Metadata-driven execution**: arity and result shape come from syscall metadata.
5. **Not first-class**: syscalls are callable but not ordinary function values.
6. **Status-first operational policy**: across syscall domains, operationally observable failure must surface through explicit `status` values, while only structural violations fault as `Trap` and only internal invariant breaks escalate as `Panic`.

## 2 Canonical Syscall Identity

Syscalls are identified by a canonical triple:

```
(module, name, version)
```

Example:

```
("gfx2d", "draw_line", 1)
("audio", "play", 2)
("composer", "emit_screen_sprite", 1)
("composer", "emit_hud_glyph", 1)
("composer", "set_background", 1)
```

This identity is:

- language-independent;
- toolchain-stable;
- used for linking and capability gating.

Input queries are VM-owned intrinsic calls in v1 and are outside the syscall identity space.

Cartridge boot is also outside the guest syscall identity space. A cartridge,
Shell app, or other userland guest must not declare or call `system.run_cart`.
Direct cartridge boot is a host/system boot-profile entrypoint, not an
app-callable syscall.

Syscall identity is transport, not the conceptual boundary for runtime
profiles. `Game` and `System` may both use syscall transport internally or at
their ABI edge, but that does not make their public authoring surfaces the same
ABI. `System` APIs, when exposed to PBS or other guest languages, belong to a
dedicated `System` profile ABI and stdlib/framework.

`system.has_cart` v1 is retired and has no compatibility alias. Syscall ID `0x0001` is permanently reserved and MUST NOT resolve or be reused. A PBX importing and invoking the retired identity is rejected during loading with `UnknownSyscall`, before guest execution. Remove the dependency and recompile the cartridge to migrate.

## 3 Syscall Resolution

PBX, Prometeu Bytecode Executable, is the runtime executable bytecode format.
Its canonical file magic is `PBX\0`. The former PBS-prefixed magic is not valid
for PBX artifacts: PBS names a frontend language, while PBX names the executable
artifact accepted by the runtime. This distinction is required because Prometeu
bytecode can be produced by multiple frontends.

The host maintains a registry:

```
(module, name, version) -> syscall_id
```

At load time:

1. the cartridge declares required syscalls by canonical identity;
2. bytecode encodes host-backed call sites as `HOSTCALL <sysc_index>`;
3. the loader validates and resolves those identities;
4. the loader rewrites `HOSTCALL <sysc_index>` into `SYSCALL <id>`;
5. the executable image uses only numeric syscall ids at runtime.

Raw `SYSCALL <id>` is not valid in a PBX pre-load artifact and must be rejected there.

## 4 Syscall Instruction Semantics

Pre-load artifact form:

```
HOSTCALL <sysc_index>
```

Final executable form:

```
SYSCALL <id>
```

Where:

- `<sysc_index>` indexes the program-declared syscall table;
- `<id>` is the final numeric host syscall id.

Execution steps:

1. the VM looks up syscall metadata by `<id>`;
2. the VM ensures the argument contract is satisfiable;
3. the syscall executes in the host environment;
4. the syscall produces exactly the declared `ret_slots`.

The execution result must respect the canonical runtime boundary defined with [`16a-syscall-policies.md`](16a-syscall-policies.md):

- successful or operationally rejected execution returns values in the declared stack shape;
- `Trap` is reserved for structural ABI misuse or invalid call shape;
- `Panic` is reserved for runtime/host invariant failure.

## 5 Syscall Metadata Table

Each syscall is defined by metadata.

Conceptual structure:

```
SyscallMeta {
    id: u32
    module: string
    name: string
    version: u16
    arg_slots: u8
    ret_slots: u8
    capability: CapabilityId
    may_allocate: bool
    cost_hint: u32
}
```

Fields:

| Field          | Description                                      |
| -------------- | ------------------------------------------------ |
| `id`           | Unique numeric syscall identifier                |
| `module`       | Canonical module name                            |
| `name`         | Canonical syscall name                           |
| `version`      | ABI version of the syscall                       |
| `arg_slots`    | Number of input stack slots                      |
| `ret_slots`    | Number of return stack slots                     |
| `capability`   | Required capability                              |
| `may_allocate` | Whether the syscall may allocate VM heap objects |
| `cost_hint`    | Expected cycle cost                              |

The loader uses this table to resolve identities and validate declared ABI shape.

## 6 Arguments and Return Values

Syscalls use the same slot-oriented argument/return philosophy as ordinary calls.

### Argument passing

Arguments are pushed before the syscall.

Example:

```
push a
push b
SYSCALL X
```

### Return values

After execution, the syscall leaves exactly `ret_slots` values on the stack.

Composite results use multiple stack slots rather than implicit hidden structures.

Return shape must also follow the transversal status-first policy in [`16a-syscall-policies.md`](16a-syscall-policies.md):

- when a syscall exposes operational failure, `status:int` is the canonical first return slot;
- operations with observable operational failure paths must expose that explicit `status:int` return;
- operations with no real operational error path may remain `void` (`ret_slots = 0`);
- if extra payload is returned together with `status`, the payload must follow the leading status slot in the declared stack shape;
- stack shape remains strict in both cases and must match syscall metadata exactly.

### MEMCARD game surface (`mem`, v1)

The game surface requires `memcard` capability and an admitted RAM snapshot.
Its native host owns disk IO through `MemcardStorage`; guest code only accesses
its own logical slots. Payload transport is bounded `Array<Int32>` with checked
byte values, never hex strings or retained guest heap references.

`mem.bootstrap()` invokes the Registry MemcardBoot role at the producer's explicit
post-initialization gate. Ordinary domain calls use an opaque session context,
status-first results and one retained asynchronous request. See the complete
[ABI table and storage contract](08-save-memory-and-memcard.md#guest-abi).

### Structured logging (`log`, v1)

The LOG capability authorizes these operations. The
[structured logging contract](11c-structured-logging.md) specifies validation,
rendering, producer quotas and native retention.

| Identity | Name | Arguments | Result |
| --- | --- | --- | --- |
| 0x5003 | emit | level, event JSON string | bool, true if admitted |
| 0x5004 | enabled | level | bool, true if the level is enabled |
| 0x5005 | encode_field | key, scalar kind, scalar value | string, one escaped member of a properties object |
| 0x5006 | encode_event | name, category, template, tag, Array<String> of encoded fields | string, complete guest packet |

`enabled` observes level admission and does not reserve a place in the frame
quota. `emit` checks the quota and size before decoding and acknowledges only
atomic event admission. The optional JSON tag defaults to zero. Pure encoding
helpers produce bounded strings without observing or emitting logs, and return
an empty string for invalid input. Field kinds in encoder order are string,
int32, int64, uint64 (signed long bit carrier), float64, boolean and null
(dummy zero). The wire encoding of uint64 uses its unsigned decimal value.
The event encoder accepts a typed string array, including the PBS carrier that
packs present string elements as Dynamic values. Array length and encoded bytes
are bounded before copying. The encoder assembles the field fragments and
`emit` validates the complete packet, including property types, key uniqueness,
template references and aggregate scalar data.

### Play shutdown coordination (`system`, v1)

The Game profile uses the `SYSTEM` capability for the optional Studio Play
shutdown handshake. All fields are integer slots.

| ID | Call | Returns |
| --- | --- | --- |
| `0x0010` | `system.play_register()` | `0` on first registration, `1` on duplicate |
| `0x0011` | `system.play_stop_requested()` | `1` after the host requests cleanup, otherwise `0` |
| `0x0012` | `system.play_report_stop(outcome)` | `0` when accepted, `1` for invalid value or phase |

After registering, the guest checks for a stop request at frame entry before
dispatching gameplay. Once requested, it advances its cleanup across as many
frames as needed within the host deadline. It reports outcome `1` for completed
cleanup or `2` for failure. The host can advance cleanup frames while Play is
paused and observes the terminal outcome after the current guest frame returns.

The Studio host checks persistent save readiness before making the request. A
refusal during that check leaves the guest resumable. After the request, failure
or timeout is terminal and the host releases the VM, audio and asset resources
before publishing the terminal diagnostic. A cartridge without registration
uses the legacy immediate guest shutdown after save preflight.

### Asset surface (`asset`, v1)

The asset runtime surface also follows the status-first ABI shape.

Canonical operations in v1 are:

- `asset.load(asset_id, slot) -> (status, handle)`
- `asset.status(handle) -> status`
- `asset.commit(handle) -> status`
- `asset.cancel(handle) -> status`
- `asset.backlog_info() -> (status, pending_count, active_handle, active_asset_id, active_bank_type, active_slot, active_progress)`
- `asset.backlog_position(handle) -> (status, state, position, progress)`
- `asset.backlog_move(handle, new_position) -> status`
- `asset.backlog_promote(handle) -> status`
- `asset.backlog_demote(handle) -> status`
- `asset.target_status(bank_type, slot) -> (status, asset_id, handle, state, position, progress)`
- `0x600B` `asset.acquire(asset_id, slot) -> (status, lease)`
- `0x600C` `asset.lease_status(lease) -> (status, state, position, progress)`
- `0x600D` `asset.lease_commit(lease) -> status`
- `0x600E` `asset.release(lease) -> status`

Lease operations use the existing `ASSET` capability and apply to the Game
profile. See [Asset Management](15-asset-management.md) for lease ownership,
residency policy and status values.

For `asset.load`:

- `asset_id` is a signed 32-bit runtime identity;
- `slot` is the target slot index;
- bank kind is resolved from `asset_table` by `asset_id`, not supplied by the caller.

Asset handles represent stable bank slot targets. A handle can be queried even
when its slot has no resident asset or active request. Internally the handle
state separates resident `slot_state` from current `request_state`.

The asset backlog is keyed by `bank_type/slot`. New requests for the same target
supersede older requests for that target. `superseded` is an operational status,
not a structural trap.

`asset.backlog_promote(handle)` and `asset.backlog_demote(handle)` are
convenience operations over backlog movement. They do not introduce a second
ordering model.

### Bank diagnostics surface (`bank`, v1)

The public bank contract is bounded:

- `bank.info(bank_type) -> (used_slots, total_slots)` is the only surviving public bank diagnostic shape in v1;
- `bank.info` exists only as a cheap deterministic operational summary aligned with the slot-first bank telemetry contract from [`15-asset-management.md`](15-asset-management.md);
- `bank.slot_info` is host/debug tooling surface and is not part of the canonical public guest ABI;
- JSON-on-the-wire bank inspection payloads are not valid public ABI;
- `bank.info` returns stack values, not textual structured payloads.

### Render surfaces (`composer`, `gfx2d`, `gfxui`, v1)

Logical render production is separate from render implementation. Public
render syscalls mutate app-mode-specific domain buffers. They do not directly
publish a framebuffer and do not call host presentation APIs.

The [render worker](../../../runtime/crates/console/prometeu-hal/src/render_worker.rs) implements the ownership and publication model.

The canonical flow is:

```text
domain buffers during logical frame
-> RenderManager closes buffers
-> RenderSubmission snapshot
-> render surface / implementation consumes submission
-> RGBA8888 surface publication
```

`RenderSubmission` is a typed closed snapshot containing `frame_id`, `app_mode`,
and exactly one packet: `Game2DFramePacket` for `AppMode::Game` or
`ShellUiFramePacket` for `AppMode::Shell`. Producers may mutate domain buffers
before closure only. Once `RenderManager` closes a submission, producers MUST
NOT mutate it. Backpressure is latest-complete-submission-wins; the runtime
MUST NOT expose an unbounded submission queue as part of the ABI.

Render API and syscall names MUST NOT encode RGB565 or any other pixel format
suffix.

#### Game 2D primitive surface (`gfx2d`, v1)

The `gfx2d` module is a Game profile primitive surface. It is limited to Game
2D primitive commands and does not own tilemap, camera, sprites, HUD, or frame
orchestration.

Canonical operations in v1 include:

- `gfx2d.clear(color) -> void`
- `gfx2d.fill_rect(x, y, w, h, color) -> void`
- `gfx2d.draw_line(x0, y0, x1, y1, color) -> void`
- `gfx2d.draw_circle(x, y, radius, color) -> void`
- `gfx2d.draw_disc(x, y, radius, color) -> void`
- `gfx2d.draw_square(x, y, size, color) -> void`
- `gfx2d.draw_text(x, y, text, color) -> void`

#### Shell UI primitive surface (`gfxui`, v1)

The `gfxui` module is a Shell profile primitive surface. It contains Shell UI
primitive commands only. Widget and layout policy belongs in Shell/UI code or
stdlib code, not in the host/render-surface implementation.

Canonical operations in v1 include primitive shapes equivalent to the subset
needed by Shell UI:

- `gfxui.clear(color) -> void`
- `gfxui.fill_rect(x, y, w, h, color) -> void`
- `gfxui.draw_line(x0, y0, x1, y1, color) -> void`
- `gfxui.draw_circle(x, y, radius, color) -> void`
- `gfxui.draw_disc(x, y, radius, color) -> void`
- `gfxui.draw_square(x, y, size, color) -> void`
- `gfxui.draw_text(x, y, text, color) -> void`

Rules:

- `color` arguments are packed RGBA8888 values using RGBA channel order.
- RGB565 raw values are not a public ABI contract.
- `Gfx*565` syscall names and `gfx*.*_565` canonical identities are not valid
  current ABI.
- The runtime framebuffer exposed across the host boundary is RGBA8888, not
  `u16` RGB565.
- The old primitive `gfx.*` ABI is not the canonical render domain. PBS stdlibs
  may expose ergonomic high-level names, but generated host bindings must map
  to `gfx2d.*` in Game mode or `gfxui.*` in Shell mode.
- Render packets and public render syscalls MUST NOT expose fade fields or fade
  controls.

### Composition surface (`composer`, v1)

The canonical frame-orchestration public ABI uses module `composer`.

The `composer` module is a game profile surface. It is not inherited by
`System` profile apps as their public UI/composition API.

`composer` owns Game 2D high-level frame composition: tilemap binding, camera,
sprites, HUD, and Game 2D frame orchestration. It closes into a
`Game2DFramePacket` through `RenderManager`; it does not publish or present a
framebuffer directly.

Canonical operations in v1 are:

- `composer.bind_tilemap_bank(tilemap_bank_slot) -> (status)`
- `composer.unbind_tilemap_bank() -> (status)`

`tilemap_bank_slot` selects a resident TilemapBank slot in the range `0..15`;
it is independent of the cold asset's `AssetId`. Binding selects the resource
for all four backgrounds. Sprite emission and the sprite-only frame path remain
available without a bound TilemapBank. The former `bind_scene`/`unbind_scene`
host identities are not compatibility aliases.
- `composer.set_camera(x, y) -> void`
- `composer.emit_world_sprite(glyph_id, palette_id, x, y, layer, bank_id, flip_x, flip_y, priority) -> (status)`
- `composer.emit_screen_sprite(glyph_id, palette_id, x, y, layer, bank_id, flip_x, flip_y, priority) -> (status)`

World coordinates use the final camera at frame close; screen coordinates remain fixed. Syscall 0x1104 is retired and requires recompilation.

For mutating composer operations:

- `status` is a `ComposerOpStatus` value;
- `bind_tilemap_bank`, `unbind_tilemap_bank`, `emit_world_sprite`, and `emit_screen_sprite` are status-returning;
- `set_camera` remains `void` in v1;
- no caller-provided sprite index or `active` flag is part of the canonical contract.
- no fade level, fade color, or transition control is part of the canonical
  composer ABI.

Fatal boundary clarification for `bind_tilemap_bank`:

- `bind_tilemap_bank` remains status-returning for ordinary orchestration-domain rejection such as unresolved target tilemap slot;
- missing glyph dependencies inside a resident tilemap are not accepted as passive `ComposerOpStatus` outcomes;
- if tilemap activation or later composition detects an unresolved tilemap glyph dependency, runtime MUST escalate that condition as a fatal machine error with clear logging.

## 7 Syscalls as Callable Entities (Not First-Class)

Syscalls behave like call sites, not like first-class guest values.

This means:

- syscalls can be invoked;
- syscalls cannot be stored in variables;
- syscalls cannot be passed as function values;
- syscalls cannot be returned as closures.

Only user-defined functions and closures are first-class.

## 8 Relationship to Other Specs

- [`16a-syscall-policies.md`](16a-syscall-policies.md) defines operational policies layered on top of this ABI.
- [`15-asset-management.md`](15-asset-management.md) defines asset-domain semantics behind some syscall families.
- [`08-save-memory-and-memcard.md`](08-save-memory-and-memcard.md) defines persistent save-domain semantics.
- [`02a-vm-values-and-calling-convention.md`](02a-vm-values-and-calling-convention.md) defines the slot/call philosophy reused by the syscall ABI.

## Program Registry integration

Native boundaries MUST respect the [Registry typed-value and ownership contract](02c-program-registry-and-pbx-v0.md): exact carriers and complete groups, generational reference validation, string provenance and preallocation quotas. Existing SYSC binding errors remain structured and separate from Registry errors. Input consists of 54 VM-owned fixed queries, never endpoint objects or host syscalls.

## Fn Execution Boundary

Typed Fn callbacks execute as ordinary guest calls on the single VM context. Boot remains physical FunctionId 0; preparation requires an empty capture environment and existing argument checks. FRAME_SYNC preserves context for next-PC resumption; successful last-root RET completes entry and leaves rooted results before threshold GC. No native callback registration, retention or reentry API is introduced; raw HeapRef/ValueSnapshot copies do not establish guest roots or authorize cross-session imports. Syscalls remain non-first-class.

The `audio` and `music` modules both require the AUDIO capability. Their staged
commands, numeric ranges, costs and audio-time semantics are defined in the
[audio peripheral](05-audio-peripheral.md) and [bank/ABI tables](05a-audio-bank-format.md).

### Scene activation host bindings

Version 1 of `scene_arena` exposes the following scene-capability bindings. Reference arguments are native scene references; boolean results follow the status slot and are false on failure.

| ID | Name | Arguments | Returns |
| --- | --- | --- | --- |
| 0x702C | entity_active_request | entity, bool | status |
| 0x702D | entity_active_publish | arena | status |
| 0x702E | entity_active_admit | entity | status |
| 0x702F | entity_active_local_read | entity | status, bool |
| 0x7030 | entity_active_effective_read | entity | status, bool |
| 0x7031 | entity_active_retired_read | entity | status, bool |
| 0x7032 | entity_belongs | arena, entity | status, bool |

Requests stage local activation for publication. Admission applies the requested state for a dynamically admitted entity. The existing `entity_set_active` binding retains its immediate behavior.

### Virtual camera queue host bindings

Version 1 of `camera_queue` requires the Scene capability and owns a per-session collection of virtual camera registrations. It does not modify the compositor. Names are observation metadata and are not identity; their combined UTF-8 length is limited to 4096 bytes. Entity references and registration tokens are valid only in their owning session.

| ID | Name | Arguments | Returns |
| --- | --- | --- | --- |
| 0x7033 | register | entity, i32 priority, scene name, object name, i32 scene instance | status, i64 registration |
| 0x7034 | unregister | i64 registration | status |
| 0x7035 | set_priority | i64 registration, i32 priority | status |
| 0x7036 | selected | none | status, entity reference |

Priorities are integers from 0 to 100. Invalid priorities, duplicate owners, invalid references, capacity and resource failures leave queue contents unchanged. A successful registration receives a new monotonic order; changing priority does not change it. The highest priority wins; the existing selection retains control on a tie, otherwise the earliest registration wins. `selected` returns status 1 with null when empty, and status 2 with null for an invalid selected entity. Queue changes never call `composer.set_camera`. The managed Scene lifecycle registers eligible behaviours and applies the selected world position between update and blit.
