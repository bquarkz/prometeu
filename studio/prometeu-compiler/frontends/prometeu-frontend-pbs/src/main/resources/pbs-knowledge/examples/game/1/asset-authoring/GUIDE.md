# Shared glyph and scene authoring

Use the existing Assets workspace or the current-task `studio_assets_*` tools.
Both call the same authoring, reference analysis, packer and publication service.
Sound authoring and capacity qualification are deferred.

## Inspect, preview, publish

1. Obtain a fresh human grant and `studio_control_acquire`. Every tool below
   requires the current `projectRoot` and `taskId`.
2. Query `studio_assets_catalog`, `studio_assets_inspect`,
   `studio_assets_artifacts`, `studio_assets_dependencies` and
   `studio_assets_budget`. Catalog accepts `offset` and `limit` (maximum 1024).
3. Freeze the complete `revision` from `studio_assets_revision`. Use that exact
   object as `request.expectedRevision` in `studio_assets_preview`.
4. Review `files` (including both hashes), affected assets, producer diagnostics,
   conflicts and `affectedReferences`. Preview stages bytes without publishing.
5. Commit only a ready/no-op preview using `studio_assets_commit` with its
   `batchId`, exact `expectedRevision` and a fresh `clientRequestId`.
6. Recover a lost response using `studio_assets_result`. Retry the same request
   with identical parameters; changing parameters under a request ID conflicts.
   Cancellation after the durable commit marker cannot undo publication.

A human uses the PNG picker to authorize an external source. A task may use a
project-contained input with its exact SHA-256, or an opaque grant already issued
for this project. Caller-supplied external paths are never a grant.

## Create a glyph bank from an existing project PNG

The following is the `request` body for `studio_assets_preview`. Replace `REVISION`
with the queried object and `PNG_SHA256` with the exact bytes of `art/red.png`.
The placeholders are instructional; they are not valid submitted values.

```json
{
  "expectedRevision": "REVISION",
  "mutations": [
    {"kind":"create","changeId":"bank","relativeRoot":"sprites","name":"sprites","family":"GLYPH_BANK","outputFormat":"GLYPH_INDEXED_V1","outputCodec":"NONE","preload":true},
    {"kind":"update_contract","changeId":"geometry","bank":"asset:root:sprites","preload":true,"outputCodec":"NONE","codecFields":{},"metadataFields":{"tile_size":"16x16"}},
    {"kind":"import","changeId":"source","source":{"projectRelativePath":"art/red.png","externalGrantId":null,"sha256":"PNG_SHA256"},"bank":"asset:root:sprites","destination":"red.png"},
    {"kind":"compose_palettes","changeId":"palette","bank":"asset:root:sprites","palettes":[{"index":0,"rgba8888":[4278190335]}]},
    {"kind":"compose_bank","changeId":"selection","bank":"asset:root:sprites","selectedPaths":["red.png"]}
  ],
  "rebinds": [],
  "ownership": []
}
```

After publication, query the assigned asset identity and its artifacts. Subsequent
requests should use those returned identities. Importing identical bytes is a
no-op; appending selected paths retains earlier identities and indices. Reorder,
removal, content/size and layout changes require reference analysis. A rejected
preview lists the exact animation/scene/metadata uses. Query
`studio_assets_artifacts` with its `batchId` to inspect candidate targets, then
submit a fresh preview request with explicit `rebinds` covering every affected use.
Targets remain stable across amended previews. No automatic rebind is inferred.

## Compose a scene

Create a `SCENE_BANK` with `outputFormat: "SCENE_TILED_V1"`. A `compose_tilemap`
mutation supplies exactly four layers. An active layer names its glyph bank,
tileSize, nonnegative parallax factors, width/height and exactly width*height
tiles. Active tiles name the stable `{bank, artifactId}` returned by the artifact
query, plus `paletteId`, `flipX` and `flipY`. Inactive tiles use `artifact: null`.
Inactive layers remain present. The shared scene service emits the canonical
request; callers never write the packer request file or invent glyph indices.
A draft scene may exist without accepted composition, but its missing canonical
request still blocks cartridge publication.

## Read the correct budget

Per-bank glyph content and global residency are separate. For each bank type,
inspect existing banks, declared build selection, effective final preloads (with
actual slots and dependencies), and potential dynamic banks. Scene layers and
logical maps do not allocate another bank. A scene's cold glyph dependencies must
be in the pack set; they do not become automatic preloads.

The shipped macOS arm64 profile qualifies 16 glyph and 16 scene preloads with
actual 16/17 process evidence and exact dispatcher/headless/desktop hashes.
Unknown or changed executables never inherit these limits from a version string.
Known excess fails before replacing the previous cartridge. Potential dynamic
excess is a warning, not proof of simultaneous residency. Unqualified builds may
be inspected, but managed headless/desktop starts require a matching known profile
and unchanged qualified cartridge bytes. Sound has no published limit here.

## Declare ownership without executing a generator

`ownership` entries name owner, an existing project-relative `outputPath`, a
human-readable producer, dependency bank identities and `stale`. Query the graph
with `studio_assets_dependencies`. Changes to dependency/output hashes mark an
output stale. This declaration never runs scripts, generators or transitive
regeneration. Regeneration requires explicit internal authoring mutations and a
new reviewed batch.
