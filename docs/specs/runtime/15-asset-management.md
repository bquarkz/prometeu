# Asset Management

Domain: asset runtime surface
Function: normative

This chapter defines the runtime-facing asset model of PROMETEU.

## 1 Scope

PROMETEU asset management is bank-centric.

Assets are:

- cold bytes stored in the cartridge;
- described by cartridge metadata;
- materialized into host-managed banks;
- separate from VM heap ownership.

This chapter describes the runtime contract currently visible in the codebase. It is not a full tooling pipeline specification.

## 2 Core Principles

1. asset residency is explicit;
2. asset memory belongs to the machine, not to the VM heap;
3. banks and slots are hardware/runtime concepts;
4. loading and activation are explicit operations;
5. asset memory does not participate in GC.

## 3 Cartridge Asset Artifact

The runtime currently consumes one primary cartridge asset artifact:

- `assets.pa`: autocontained asset artifact.

`assets.pa` carries, inside the same binary:

- fixed binary prelude;
- JSON header;
- payload bytes.

The JSON header carries:

- `asset_table`: metadata entries describing asset content;
- `preload`: optional initial residency requests consumed during cartridge initialization.

This chapter describes the runtime-facing asset contract. It does not define the Studio packer workflow or the shipper pipeline that publishes the cartridge.

### 3.1 `assets.pa` v1 envelope

`assets.pa` v1 is structured as:

```text
[fixed binary prelude]
[json header]
[binary payload region]
```

The fixed 32-byte prelude, including field offsets and loader checks, is
defined in the [cartridge contract](../cartridge/13-cartridge.md#6-assets-and-preload).

### 3.2 Header and payload contract

The runtime loads:

- `asset_table` from the JSON header and keeps it live during cartridge execution;
- `preload` from the JSON header and consumes it only during boot.

Payload bytes are addressed from the payload region using offsets relative to `payload_offset`, not relative to the start of the whole file.

## 4 Asset Table

Current runtime-facing asset metadata includes:

```text
AssetEntry {
  asset_id
  asset_name
  bank_type
  offset
  size
  decoded_size
  codec
  metadata
}
```

This table describes content identity and storage layout, not live residency.

`asset_id` is the stable runtime-facing asset identity and uses 32-bit signed integer semantics compatible with Java `int`.

`offset` is relative to the start of the payload region inside `assets.pa`.

`size` is the serialized byte count stored in the payload region.

`decoded_size` is the byte count of the materialized runtime bank after decode, not necessarily the same as the serialized payload size.

`codec` identifies the generic transformation pipeline applied to the serialized payload slice before the asset becomes a resident bank.

`codec` does not define the bank-specific serialized layout itself. Specialized banks may still have normative decode rules even when `codec = NONE`.

### 4.1 `GLYPH` asset contract in v1

Published banks use `codec = NONE` and root metadata `version: 1`,
`specialization` (`sprite`, `ui`, or `tilemap`), `tile_size`, `glyph_count`,
`pixel_count`, `palette_count`, and informative `palette_authored`. Sprite and
UI banks set `tile_size` to zero; tilemap banks use a fixed square size of 8,
16, 32, 64, or 128 pixels. The number of resident palettes is 1 through 64.

The payload consists of `glyph_count` records followed by `pixel_count` bytes
and `palette_count` palettes of 24 RGBA8888 entries. Each 12-byte record is
little-endian `id:u16, width:u16, height:u16, reserved:u16, offset:u32`.
Record IDs are dense and equal their zero-based directory indices. The runtime
indexes an array of independently owned glyph pixel buffers directly by ID.
Dimensions are positive
multiples of 8; tilemap records must match their bank's square size. Offsets
start at zero and exactly concatenate each glyph's row-major indexed pixels.
Every index is 0 through 23 and total pixels must not exceed 262,144. The
reserved field is zero. Both `size` and `decoded_size` equal the payload length.
The decoder rejects malformed metadata, directories, indices, and truncated
payloads before a bank is installed. Tilemap composition requires a
Tilemap-specialized bank of the layer's size.

Palette indices are ordinary indices. Transparency is represented by the alpha
channel of the resolved RGBA8888 palette entry. A palette ID must be lower than
the referenced resident bank's `palette_count`.

Internal unversioned sheet fixtures with `width` and `height` remain readable:
they contain packed u4 pixels and 16-color RGBA8888 palettes. This fixture layout
is not the published V1 contract. Explicit versions other than 1 are rejected.

For the current transition window `RAW` is a deprecated alias of `NONE`; newly
published material uses `NONE`.

### 4.2 `TILEMAP` asset contract in v1

A TilemapBank contains exactly one tilemap layer. Its composition layer and fixed world origin belong to a runtime binding, not to the bank. Studio authoring concepts and their lifecycles remain outside this type.
The native bank tag is `TILEMAP` and the payload magic is `TMAP`; old `SCENE` and
`SCNE` identities are not aliases. Existing sources and cartridges must be rebuilt
with the coordinated SDK and Packer. The serialized field layout remains version 1.

For `BankType::TILEMAP`, the v1 runtime-facing contract is:

- `codec = NONE`
- payload magic is `TMAP`
- payload version is `1`
- layer count is fixed at `1`
- each layer carries its own glyph dependency
- the glyph dependency is serialized as canonical `AssetId` using signed 32-bit little-endian width
- the payload MUST describe cold asset dependencies only and MUST NOT encode runtime glyph slot topology

Even with `codec = NONE`, `TILEMAP` still has a bank-specific binary contract. The serialized layout is normative and distinct from any transient runtime residency state.

#### 4.2.1 Layer Header Layout

Each tilemap layer header is:

1. `flags: u8`
2. `glyph_asset_id: i32` (little-endian)
3. `tile_size: u8`
4. `reserved: u16`
5. `parallax_x: f32`
6. `parallax_y: f32`
7. `width: u32`
8. `height: u32`
9. `tile_count: u32`
10. `reserved: u32`

This makes the canonical per-layer header size `32` bytes.

Normative rules:

- `glyph_asset_id` MUST be interpreted as the cold identity of the glyph dependency for that layer;
- `glyph_asset_id` MUST NOT be interpreted as a runtime slot id;
- each layer MUST own exactly one glyph dependency reference;
- no shared dependency table exists in this contract;
- `tile_count` MUST equal `width * height`;
- header and layer reserved bytes MUST be zero; layer flags use only bit 0;
- each four-byte tile record uses bits 0..2 for active, flip X and flip Y, followed by palette u8 and glyph u16 little-endian; other flag bits are invalid;
- zero dimensions are permitted if `tile_count` is zero; both decoding paths reject truncation and trailing bytes;
- decoded size is 16 bytes plus the native Tile size per cell.

#### 4.2.2 Runtime Binding Semantics

`TILEMAP` assets do not own runtime residency.

Therefore:

- the runtime MUST resolve tilemap glyph dependencies through runtime-owned residency state;
- the runtime MUST maintain a runtime-owned mapping from committed glyph `AssetId` to glyph slot;
- tilemap bind and tilemap draw MUST consult runtime residency, not serialized slot topology;
- a missing tilemap glyph dependency is not a passive asset-status condition.

If a tilemap glyph dependency cannot be resolved:

- `reserve_tilemap` MUST fail as a fatal machine error with clear logging;
- draw/composition MUST fail as a fatal machine error with clear logging;
- runtime MUST NOT continue tilemap composition after the missing dependency is detected.

### 4.3 Decoding validation and physical payload completeness

Complete-buffer/reader decoding and resumable decoding MUST use the same driver
format authority for glyph layout, audio bank/sample descriptors and PCM conversion, and tilemap
headers, layers, tile ranges and decoded-size validation. Execution mode MUST NOT
change acceptance or semantic bank output for the same declared asset slice.

Every byte of the declared slice MUST be physically available. A short file read
MUST fail; it must not publish a partial sound or accept a physically complete
tilemap whose byte length is shorter than the declared asset size. This applies
including a missing byte in any audio header, descriptor or sample payload.
Audio payloads follow the versioned [audio bank format](05a-audio-bank-format.md); malformed frame counts and unpaired PCM bytes are rejected.

The shared worker retains resumable state and reads at most 4096 payload bytes
per decode step. Tilemap header and layer steps read their fixed headers; tile
steps use complete tile records. Audio preparation separately yields after at
most 4096 PCM bytes, one bounded IMA block, or 64 metadata/clock records. PCM
steps end on complete channel frames. Save work takes priority at the next safe
step. Cancellation
and target generation are checked before continuing and before staging a
complete bank; frame-boundary publication remains separate from decoding.

The conformance corpus checks explicit outputs and refusal outcomes across
buffer, reader, legacy load and resumable entry points. It covers empty supported
forms, chunk edges, palettes, truncated and trailing data, metadata, declared
sizes, tilemap ranges and nonfinite parallax. Audio reserved bytes must be zero;
audio codecs and payload versions are defined in the audio bank format.

### 4.4 Audio banks

`SOUNDS` uses SBNK and `MUSIC` uses MBNK as defined in
[Audio banks and sequences](05a-audio-bank-format.md). Outer codec is NONE;
individual samples select PCM16_LE or IMA_ADPCM_WAV4. Complete validation and
PCM16 materialization precede commit. Audio `decoded_size` counts canonical
metadata/tables plus decoded PCM; actual allocation overhead is separate telemetry.
A single MusicBank is self-contained and has no external asset dependencies.
Replacement/unload invalidates its previous instance and stops its audio users;
last-owner destruction remains outside the callback.

## 5 Banks and Slots

The current runtime exposes bank types:

- `GLYPH`
- `SOUNDS` (16 SoundBank slots)
- `MUSIC` (16 independent MusicBank slots)
- `TILEMAP`

Assets are loaded into explicit slots identified by slot index at the public ABI boundary.

The runtime resolves bank context from `asset_table` using `asset_id`.

Internally, the runtime may still use a bank-qualified slot reference such as:

```text
SlotRef { bank_type, index }
```

That internal representation is derived from the resolved `AssetEntry`, not supplied by the caller.

### 5.1 Canonical Bank Telemetry

The canonical visible bank telemetry contract is exposed by `AssetManager`.

The per-bank summary is slot-first and uses this shape:

```text
BankTelemetry {
  bank_type
  used_slots
  total_slots
}
```

Rules:

- the visible contract MUST NOT expose byte-oriented bank occupancy as the canonical summary;
- canonical bank names are `GLYPH`, `SOUNDS`, `MUSIC` and `TILEMAP`;
- detailed occupancy inspection remains host-owned and slot-based through slot references, not bank byte totals;
- public runtime specs MUST NOT treat `bank.slot_info` or JSON bank inspection payloads as the long-term guest ABI;
- any residual byte accounting MAY exist internally, but it is not part of the visible bank telemetry contract.



Guest bank selectors use GLYPH=0, SOUNDS=1, TILEMAP=2, MUSIC=3.

## 6 Load Lifecycle

The runtime asset manager exposes a staged lifecycle:

- `PENDING`
- `LOADING`
- `READY`
- `COMMITTED`
- `CANCELED`
- `ERROR`

High-level flow:

1. request load of an asset into a slot;
2. resolve the asset entry from live `asset_table`;
3. open the payload slice in `assets.pa`;
4. perform read/decode/materialization work;
5. mark the load `READY`;
6. explicitly `commit`;
7. activate the resident asset in the slot.

The canonical payload paths are:

- `ROM -> open_slice -> CODEX/decode -> Bank`
- `ROM -> open_slice -> temporary in-memory blob -> CODEX/decode -> Bank`

`open_slice` is the runtime-facing concept for opening a limited view over a payload slice. The runtime must not require the whole `assets.pa` payload to remain resident in RAM as its baseline operating mode.

`OP_MODE` selects between direct slice consumption and temporary materialization in memory.

For v1:

- `OP_MODE` is derived from `codec`/CODEX;
- explicit per-asset hinting is not part of the baseline contract.
- `GLYPH` with `codec = NONE` may still stage in memory before bank installation for bank-specific validation and decoding.
- during the migration window, runtime may accept legacy `RAW` as an alias of `NONE`.

The runtime does not treat asset installation as implicit side effect.

## 7 Residency and Ownership

Asset banks are host/runtime-owned memory.

Therefore:

- VM heap does not own asset residency;
- GC does not scan asset bank memory;
- shutting down a cartridge can release bank residency independently of VM heap behavior.
- the runtime must not keep the full `assets.pa` payload resident in RAM as a baseline requirement.

## 8 Bank Telemetry and Inspection Boundary

The runtime may maintain bank and slot statistics such as:

- total bytes;
- used bytes;
- free bytes;
- inflight bytes;
- slot occupancy;
- resident asset identity per slot.

These metrics support host-owned debugging, telemetry, and certification-oriented inspection.

Only bounded operational summaries belong to the public runtime contract.

Detailed per-slot inspection is valid for host tooling and runtime internals, but it must not be treated as a general guest-visible debug convenience API.

## 9 Preload

`preload` is stored in the JSON header of `assets.pa`.

The normative preload shape is:

```text
PreloadEntry {
  asset_id
  slot
}
```

These preload entries are consumed during cartridge initialization so the asset manager can establish initial residency before normal execution flow.

Validation rules:

- `preload` is resolved by `asset_id`, not by `asset_name`;
- every `preload.asset_id` must exist in the same `asset_table`;
- no two preload entries may resolve to the same `(bank_type, slot)` pair;
- legacy preload keyed by `asset_name` is invalid for the current contract.

Lifecycle rule:

- `preload` is boot-time input only;
- it does not need to remain live after initialization completes.

Bootstrap rule:

- invalid preload is a structural cartridge error and must fail cartridge bootstrap before normal execution begins.

## 10 Relationship to Other Specs

- [`13-cartridge.md`](../cartridge/13-cartridge.md) defines the cartridge package and the requirement that `assets.pa` carries its own asset header.
- [`16-host-abi-and-syscalls.md`](16-host-abi-and-syscalls.md) defines the syscall boundary used to manipulate assets.
- [`03-memory-stack-heap-and-allocation.md`](03-memory-stack-heap-and-allocation.md) defines the distinction between VM heap memory and host-owned memory.

## 11 Syscall Surface and Status Policy

`asset` follows status-first policy.

Fault boundary:

- `Trap`: structural ABI misuse (type/arity/capability/shape mismatch);
- `status`: operational failure;
- `Panic`: internal invariant break only.

### 11.1 MVP syscall shape

- `asset.load(asset_id, slot) -> (status:int, handle:int)`
- `asset.status(handle) -> status:int`
- `asset.commit(handle) -> status:int`
- `asset.cancel(handle) -> status:int`

Rules:

- `handle` is returned when `load` status is `OK`;
- `handle` represents a stable bank slot target, not a worker thread;
- a known handle remains queryable even when the slot is empty, has no active
  request, or has a superseded request;
- failed `load` returns `handle = 0`;
- `commit` and `cancel` must not be silent no-op for unknown/invalid handle state.
- `asset.load` resolves the target bank type from `asset_table` using `asset_id`;
- public callers must not supply `asset_name` or `bank_type` to `asset.load`;
- slot validation and residency/lifecycle rejection remain in `asset` status space and are not delegated to `bank`.

#### Managed slot leases

- `asset.acquire(asset_id, slot) -> (status, lease)` resolves the bank family
  from the asset table and returns a distinct, positive lease for every
  successful acquisition. Users of the same asset, family and slot share
  its physical request and subsequent resident contents.
- `asset.lease_status(lease) -> (status, state, position, progress)` reports
  the leased request generation using the same fields as backlog position.
- `asset.lease_commit(lease) -> status` queues publication of a ready request
  at the next frame boundary. It succeeds idempotently once the same request
  has been committed, including when another lease initiated the commit.
- `asset.release(lease) -> status` removes one acquisition. Releasing an
  unknown or already released lease succeeds without changing any slot.
  Poll and commit of a released lease return `UNKNOWN_HANDLE`. Lease IDs
  are not reused by the same asset manager, including across cartridge resets.

Legacy reads may inspect leased targets. Legacy load, commit, cancel, backlog
reordering and direct audio unload return `SLOT_RESERVED (7)` while that target
has a lease. Acquisition of a different asset for the target returns the same
status. Unreserved targets retain their legacy behavior.

Releasing the final lease cancels an uncommitted request and invalidates queued
publication. For committed glyph and tilemap banks, the slot contents may
remain resident until replacement or cartridge shutdown. For committed sound
and music banks, the slot is uninstalled immediately. Audio commands that
already acquired a bank reference retain the normal audio-engine lifetime.
Cartridge shutdown clears both physical residency and all outstanding leases.

### 11.2 Async work lane and backlog

Asset loading uses the runtime async work lane. This lane is separate from the
VM/main lane and separate from the render worker lane.

The asset async lane is serial:

- it executes at most one active asset job at a time;
- it keeps an ordered backlog of pending requests;
- it must not create one OS thread per `asset.load` request.

Asset requests are keyed by the target `bank_type/slot`.

Rules:

- each `bank_type/slot` has at most one current request;
- a newer request for the same `bank_type/slot` supersedes the previous request;
- if the previous request is queued, it is removed from the backlog;
- if the previous request is active, the lane should cancel cooperatively when
  the current phase supports cheap cancellation;
- if active work cannot stop cheaply, it may finish, but the result must be
  discarded when its generation no longer matches the target request generation;
- if the target already contains the requested `asset_id` as a valid resident
  asset, `asset.load` returns a ready handle without adding a backlog entry.

The effective backlog size is bounded by the sum of targetable bank slots,
because only one current request can exist per `bank_type/slot`. The runtime
does not expose a guest-visible `queue_full` status for the normal asset
backlog path.

### 11.3 Handle state

An asset handle observes one stable bank slot target. Its observable state has
two parts:

```text
handle:
  bank_type
  slot

slot_state:
  loaded_asset_id
  resident_state
  slot_generation

request_state:
  requested_asset_id
  request_generation
  state
  backlog_position
  progress
```

`slot_state` describes what is currently resident in the target slot.
`request_state` describes the current or most recent request for that target.

Mutating operations such as commit, cancel, promote, demote, and move must act
on the current request generation. They must not accidentally mutate a newer
request through an older handle view.

### 11.4 Backlog inspection and ordering

The asset backlog surface may expose these status-first operations:

- `asset.backlog_info() -> (status, pending_count, active_handle, active_asset_id, active_bank_type, active_slot, active_progress)`
- `asset.backlog_position(handle) -> (status, state, position, progress)`
- `asset.backlog_move(handle, new_position) -> status`
- `asset.backlog_promote(handle) -> status`
- `asset.backlog_demote(handle) -> status`
- `asset.target_status(bank_type, slot) -> (status, asset_id, handle, state, position, progress)`

`asset.backlog_promote(handle)` is a shortcut for moving a queued request to
position `1`, the first pending position after the active job.

`asset.backlog_demote(handle)` is a shortcut for moving a queued request to the
end of the pending backlog.

### 11.5 Progress and telemetry

Asset progress uses integer progress, not floating point. The preferred scale is
`0..10000`.

The initial phase model is:

```text
queued -> 0
read   -> 0..4000
decode -> 4000..9000
stage  -> 9000..10000
ready  -> 10000
```

If a phase cannot report internal progress, it keeps the previous progress mark
and advances at phase completion. The runtime must not invent false precision
for non-linear decode phases.

Minimum telemetry:

- current backlog depth;
- target/request position;
- active job progress;
- jobs submitted;
- jobs completed;
- jobs failed;
- jobs canceled;
- jobs superseded;
- job duration;
- percentiles by `bank_type`;
- lightweight percentiles or small-window samples by `asset_id`.

Percentiles are updated when a job closes, not inside the inner decode loop.

### 11.6 Minimum status tables

`asset.load` request statuses:

- `0` = `OK`
- `3` = `ASSET_NOT_FOUND`
- `5` = `SLOT_INDEX_INVALID`
- `6` = `BACKEND_ERROR`
- `7` = `SLOT_RESERVED`

`asset.status` lifecycle statuses:

- `0` = `PENDING`
- `1` = `LOADING`
- `2` = `READY`
- `3` = `COMMITTED`
- `4` = `CANCELED`
- `5` = `ERROR`
- `6` = `UNKNOWN_HANDLE`
- `7` = `QUEUED`
- `8` = `ACTIVE`
- `9` = `SUPERSEDED`
- `10` = `EMPTY`
- `11` = `INVALID`
- `12` = `BACKEND_UNAVAILABLE`

`asset.commit` and `asset.cancel` operation statuses:

- `0` = `OK`
- `1` = `UNKNOWN_HANDLE`
- `2` = `INVALID_STATE`
- `3` = `SUPERSEDED`
- `7` = `SLOT_RESERVED`
