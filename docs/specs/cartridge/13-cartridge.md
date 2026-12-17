# Cartridges

Domain: cartridge package
Function: normative

This chapter defines the cartridge contract consumed by the current runtime.

## 1 Scope

A cartridge is the distributable unit loaded by firmware/runtime.

In the current implementation, the supported dev/runtime form is a directory containing:

- `manifest.json`
- `program.pbx`
- optional `assets.pa`

The runtime also loads PGC v1 distribution cartridges as specified below.
`.pmc` identifies a memory card, not a Game cartridge.

## 2 Cartridge Metadata

The version 2 cartridge metadata contract requires the following manifest fields:

```json
{
  "magic": "PMTU",
  "cartridge_version": 2,
  "app_id": "12345678-1234-4234-8234-0123456789ab",
  "identity_sha256": "647bcb732019762a10794db9ff524d83b07c4193e52fed5af7e2c848a6be992c",
  "title": "My Game",
  "app_version": "1.0.0",
  "app_mode": "Game"
}
```

Additional manifest-supported fields include:

- `capabilities`: an optional array of unique lowercase names; omission means no capabilities
- `memcard_slots`: a count in 1..64, required exactly when the memcard capability is declared

The accepted capability names are `scene`, `none`, `system`, `gfx`,
`composer`, `gfx2d`, `gfxui`, `audio`, `fs`, `memcard`, `log`, `asset`,
`bank`, and `all`. Unknown or duplicate names are rejected. `input` is not
a manifest capability. `all` includes `memcard` and `asset`, so it also
requires `memcard_slots` and a valid `assets.pa`.

## 3 Required Fields

Required manifest fields:

- `magic`
- `cartridge_version`
- `app_id`
- `identity_sha256`
- `title`
- `app_version`
- `app_mode`

Current required file payloads:

- `program.pbx`

Optional file payloads:

- `assets.pa`

## 4 Runtime Validation Rules

A conforming version 2 loader validates:

- `magic == "PMTU"`
- `cartridge_version == 2`
- manifest parse validity
- capability normalization
- memcard capability and slot-count consistency
- presence of `program.pbx`
- when `Asset` capability is declared, presence of valid `assets.pa` before asset bootstrap

If validation fails, cartridge loading is rejected before execution.

## 4.1 Persistent title identity

**Title identity v1** is the pair of a complete UUIDv4 and a persistent SHA-256
digest. The scheme version is independent of the enclosing project, cartridge,
card image, catalog and transport protocol versions. Version 1 of the identity
scheme does not mean UUIDv1 or version 1 of a cartridge. No additional identity
version field is serialized: the enclosing format selects this scheme.

The identity owner is the Studio project-creation flow. It generates an offline
UUIDv4 once and stores it with a SHA-256 digest in versioned `prometeu.json`.
Project identity format uses integral `manifest_version: 2`, `app_id` and
`identity_sha256`. The optional creation phrase is hashed as its exact UTF-8 bytes:
no trim, Unicode normalization, case conversion, newline insertion or terminator.
An empty field uses 32 locally generated cryptographically random seed bytes as
SHA-256 input. Persist only the UUID and digest; neither phrase nor seed is needed
or distributed. The phrase is a creation input, not editable title metadata.

`app_id` is exactly 36 lowercase ASCII characters in canonical UUID text form
`xxxxxxxx-xxxx-4xxx-[89ab]xxx-xxxxxxxxxxxx`. It represents all 16 bytes, in textual
hex-pair order (network order), independent of host integer endianness. UUID version
must be 4 and variant must be RFC 4122. `identity_sha256` is exactly 64 lowercase
ASCII hex digits representing 32 bytes in digest output order. Numeric IDs, upper
case, braces, shortened UUID groups, whitespace and truncated digests are invalid.
The digest is stable title consistency data, not a build hash or proof of ownership.

Opening, editing code/assets/name/version/platform, building and copying the whole
project preserve the pair exactly. A new independent title starts as a new project.
Shipper validates the stored pair and project format before publishing a cartridge;
it never derives, repairs, adopts or regenerates missing identity. It copies both
values unchanged to the version 2 cartridge manifest. Missing/malformed fields
produce an identity diagnostic and stop packaging without publishing invalid output.

The native CLI prepares the directory-cartridge manifest with
`prometeu prepare-cartridge`, consuming the existing project identity and
Packer tables. `prometeu ship` publishes a prepared build as a PGC through the
native cartridge writer and loader. Preparing the directory build remains a
separate operation because Studio Play consumes it directly. Studio owns project
selection, build orchestration, user-facing events and publication configuration.

Cartridge version is checked before decoding version-specific identity fields.
Version 1 and unknown versions produce an unsupported-version diagnostic before
execution or any save admission. No 32-bit derivation, truncation, suffix lookup,
legacy save import or conversion is supported. Refusal preserves source files.

All runtime library, firmware selection, process/task/session, debugger, log,
automation and host DTO boundaries carry the complete UUID. Public JSON `app_id`
and `appId` fields use the canonical string; absent/non-app identity is JSON null,
not numeric zero. Internal shell ownership may use an explicit absence but cannot
serialize a synthetic game UUID. The digest accompanies cartridge/session identity
through save admission and card reconciliation. Guest slot indices, context/request
IDs and the `mem` ABI retain their existing types. Physical cardId is independent.
Protocol schemas/producers/consumers must be updated together; a numeric identity
is not an alternate encoding. See [save identity rules](../runtime/08-save-memory-and-memcard.md).
The debugger protocol uses major version 2 for UUID-string handshake and state
fields; version 1 numeric-identity clients are incompatible. Headless uses 2.0
and Play uses 4.0. These wire versions do not change PBX or the guest ABI.
Shared producer/consumer vectors are [title-identity-v1.json](fixtures/title-identity-v1.json).

## 5 App Mode and Boot Protocol

`app_mode` controls firmware launch behavior:

- `Game`
- `Shell`

These values are case-sensitive. `System` is the conceptual system profile
discussed below; the current manifest spelling for that profile is `Shell`.
PGC distribution cartridges must declare `Game`.

`app_mode` is the runtime profile discriminator. No separate manifest `target`
field participates in profile selection.

Cartridge boot is protocol-driven, not manifest-driven.

The executable entrypoint of a valid cartridge is always `func_id = 0`.

This means:

- `manifest.json` does not select the callable to execute;
- firmware/runtime loads the cartridge and starts execution from `func_id = 0`;
- nominal exports may exist for linking or introspection, but they do not hold boot authority.

A cartridge declaring memcard support also supplies the unique Registry role 3
`MemcardBoot(context: Int64) -> Int32` binding, with no captures and a nonzero
FunctionId. Its producer emits the explicit `mem.bootstrap` boundary after its
initialization and before its first frame. The runtime prepares the selected
persistent or memory-only snapshot and asset preload before this optional hook;
normal frame execution waits for successful bootstrap and registration. See
[Save Memory and Memcard](../runtime/08-save-memory-and-memcard.md) for admission, the guest
contract, and publication semantics.

## 5.1 Runtime Profiles

`Game` and `System` are distinct runtime profiles.

`Game` cartridges use the game pipeline. The game profile owns the public game
surfaces for frame composition, GFX, game input, banks, sprites, and
memory-card-style persistence.

`System` cartridges use a Runtime/Hub pipeline dedicated to system UI and app
hosting. The system profile must not inherit the game stdlib or game ABI as its
public authoring surface. In particular, `System` must not expose
`FrameComposer`, `Gfx`, game `Input`, banks, sprites, or game memory cards as
public profile APIs.

Future `System` APIs may be transported through syscalls, but syscall transport
does not define the conceptual ABI boundary. The author-facing contract for
system apps is a dedicated `System` profile ABI and stdlib/framework.

The following contracts are intentionally deferred from this cartridge chapter:

- complete WindowManager design;
- component tree and lifecycle semantics;
- rich invalidation and transitions;
- public PBS `System` ABI;
- multitasking and scheduler semantics;
- detailed `System` filesystem semantics.

The positive filesystem contract for `System` remains owned by the dedicated
filesystem discussion/spec work. The only profile rule fixed here is negative:
`System` does not use game memory cards as its public storage model.

## 6 Assets and Preload

`assets.pa` is the runtime-facing asset artifact consumed by the current runtime.

`assets.pa` v1 is an autocontained binary with:

- fixed binary prelude;
- JSON header;
- binary payload region.

The fixed prelude is 32 bytes. Integers are little-endian:

| Offset | Field |
| --- | --- |
| 0 | Four-byte magic `ASPA` |
| 4 | `schema_version` (u32, 1) |
| 8 | `header_len` (u32) |
| 12 | `payload_offset` (u64) |
| 20 | `flags` (u32) |
| 24 | `reserved` (u32) |
| 28 | `header_checksum` (u32) |

The JSON header begins at byte 32 and ends at `payload_offset`; the loader
checks the magic, version and bounds. Current writers set the final three
fields to zero; the loader does not validate them.

The JSON header carries:

- `asset_table`
- `preload`

`asset_table` and `preload` are therefore no longer the primary runtime contract of `manifest.json`.

Native preparation includes `assets_pa_sha256` when `assets.pa` exists: exactly
64 lowercase hexadecimal digits containing the SHA-256 of the entire file.
This optional field binds a prepared manifest to the asset bytes used by native
shipping; it does not change the runtime asset format. Native shipping verifies
the fingerprint against the bytes it packages and rejects missing or malformed
identity for builds with packer sidecars. Independent cartridges without a
fingerprint or sidecars remain supported. A lock file alone does not establish
that a build is managed: shipping also creates it for independent builds. If
all sidecars and the fingerprint are removed, the build cannot be distinguished
from an independent cartridge.

`preload` is structurally validated as part of `assets.pa` bootstrap:

- each preload entry is `{ asset_id, slot }`;
- `asset_id` uses 32-bit signed integer semantics;
- each `preload.asset_id` must resolve to an entry in the same `asset_table`;
- no two preload entries may claim the same `(bank_type, slot)` pair once `bank_type` is resolved from `asset_table`.

Runtime lifecycle:

- `asset_table` is loaded from `assets.pa` and remains live while the cartridge is running;
- `preload` is loaded from `assets.pa`, consumed during cartridge initialization, and may be discarded after boot;
- payload bytes are resolved from the payload region using offsets relative to `payload_offset`.

Runtime loading policy:

- cartridges without `assets.pa` remain valid when `Asset` capability is not declared;
- cartridges that declare `Asset` capability must provide valid `assets.pa`;
- `assets.pa` with invalid preload references or preload slot clashes is structurally invalid;
- failure must occur as early as cartridge bootstrap, before preload execution.

## 7 Runtime Forms

### Directory form

This is the working runtime/dev form used by the current loader.

Directory cartridges are also the only form discovered by the v1 local Home
games library. When a host provides `--games-root <dir>`, discovery scans only
immediate child directories under that root. Each child directory is a candidate
cartridge.

For the v1 Home games library:

- a candidate must have a valid `manifest.json`;
- the manifest must declare `app_mode: "Game"`;
- the library retains the loaded manifest data, `title`, `app_id`,
  `app_version`, the internal cartridge path, and discovery metadata;
- the library entry identity is the input to the SystemOS Game switch target;
- `app_id` is the complete UUID identity used to distinguish same-Game resume from
  different-Game destructive replacement;
- invalid candidates are logged or reported as diagnostics and omitted from the
  Home list;
- valid non-Game cartridges are omitted from the Game library.

Discovery reads metadata for cataloging. It does not replace the normal
cartridge loader used when firmware starts the selected cartridge.

Selecting a discovered Game from Home is not cartridge self-execution and is not
guest-controlled. The cartridge path is consumed by firmware/SystemOS, which
owns same-Game resume, different-Game replacement, failure recovery, and VM
session creation policy.

### PGC v1 distribution form

This contract specifies the `.pgc` Game cartridge. All integers are unsigned and little-endian. For a file
of length `N`, the prefix is `[0, 512)`, the payload is `[512, N - 36)`, and
the footer occupies the last 36 bytes.

| Bytes | Field |
| --- | --- |
| 0–3 | Magic `50 47 43 00` |
| 4–5 | Envelope version, `1` |
| 6 | Content profile, `1` for player or `2` for collection |
| 7 | Zero |
| 8–15 | Total physical length `N` as u64 |
| 16–255 | Five 48-byte section descriptors |
| 256–495 | Five reserved descriptors, all zero |
| 496–499 | Positive minimum machine revision as u32 |
| 500–511 | Reserved, all zero |

Descriptors identify the manifest, PBX, `assets.pa`, collection information,
and cover in that order. Each contains an absolute u64 offset, a u64 length,
and the 32-byte SHA-256 digest of the section. An absent section has a fully
zero descriptor. A present section has positive length. Present sections cover
the payload exactly, without overlaps or gaps. Writers emit descriptor order;
readers accept physical permutations. Readers check arithmetic and bounds
before reads or allocation, and all asset references remain within the asset
section, including deferred reads. Assigning meaning to reserved bytes requires
a new envelope version.

Both profiles retain the build's manifest, PBX and assets bytes. Assets are
required when the Asset capability is declared and are validated whenever
present. The collection profile requires information and cover sections. The
player profile omits them. Collection information begins with 32 bytes of
informational flags, followed by a UTF-8 JSON object of at most 4096 bytes
containing only nonempty `developer` and `description` strings, each exactly
once. Writers zero the flags and serialize the keys in that order. Readers
accept either key order and ignore unknown informational bits. The title comes
from the manifest. The cover is exactly 192 × 256 opaque RGB8 pixels, top to
bottom and left to right, with channels in R, G, B order.

The footer contains a raw SHA-256 digest followed by a little-endian CRC-32C.
Both cover `[0, N - 36)`. CRC-32C uses reflected polynomial `0x82F63B78`,
initial value and final XOR `0xFFFFFFFF`. ASCII `123456789` yields
`0xE3069283`.

The full console checks both global integrity fields in one background pass
before offering Play. Admission applies to the actual local edition and must
be invalidated on removal or replacement. The player profile may skip the
global scan while still validating structure, compatibility and used content.
The primary error precedence is access or I/O, media identification and envelope
version, structure, global integrity, machine compatibility, then content in
descriptor order. Structural conflicts use the lowest involved descriptor index.
Unknown envelope versions are rejected before interpreting the v1 map. A
recoverable section is exposed only when its version is recognized, its complete
descriptor and unambiguous range are available, and its digest and content are
valid. Envelope, manifest, Game and machine revisions are independent.

## 8 Relationship to Other Specs

- [`12-firmware-pos-and-prometeuhub.md`](../runtime/12-firmware-pos-and-prometeuhub.md) defines how firmware consumes cartridge metadata.
- [`14-boot-profiles.md`](../runtime/14-boot-profiles.md) defines cartridge selection at boot.
- [`15-asset-management.md`](../runtime/15-asset-management.md) defines the `assets.pa` envelope, asset table semantics, preload lifecycle, and residency semantics.

## Program Registry integration

Program payloads MUST use the PBX v0 envelope and mandatory sections defined in [Program Registry and PBX v0](../runtime/02c-program-registry-and-pbx-v0.md#pbx-v0-encoding). The file limit is 64 MiB and Code is limited to 32 MiB. Unsupported versions are rejected; runtime examples are regenerated rather than converted by a compatibility loader. The existing func_id = 0 boot authority is unchanged.

## Fn Execution Boundary

Typed Fn callbacks execute as ordinary guest calls on the single VM context. Boot remains physical FunctionId 0; preparation requires an empty capture environment and existing argument checks. FRAME_SYNC preserves context for next-PC resumption; successful last-root RET completes entry and leaves rooted results before threshold GC. No native callback registration, retention or reentry API is introduced; raw HeapRef/ValueSnapshot copies do not establish guest roots or authorize cross-session imports. Syscalls remain non-first-class.
