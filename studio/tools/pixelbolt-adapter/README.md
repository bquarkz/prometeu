# Indexed image adapter for Pixelbolt 0.23.0

This client-side adapter renders whole `ImageLibrary.Bitmap` v1 images in memory.
It uses an existing local Pixelbolt 0.23.0 installation and Node 22 or later. It
does not create PNG files or access Studio projects. The client calls the Studio
MCP image tool to obtain the bitmap and revision, runs the adapter, then sends
the returned indexed frames as layers of a Studio image draft.

Run `node tools/pixelbolt-adapter/index.mjs /path/to/pixelbolt < input.json`.
The output is one JSON object with the producer, version and ordered frames;
errors are written to stderr and return a nonzero exit code. Input has this shape:

```json
{"bitmap":{"schemaVersion":1,"width":2,"height":1,"rgba8888":["00000000","FFFFFFFF"],"rows":[[0,1]]},"transparentIndex":0,"frames":[{"name":"base","durationMs":500,"ops":[{"op":"grid","x":0,"y":0,"rows":["ab"]}]},{"name":"mirror","durationMs":150,"from":"base","flipX":true,"ops":[]}]}
```

Palette positions map in order to `a-z`, `A-Z`, then `0-9`; at most 62 entries
are supported. Frame operations are limited to Pixelbolt grids and frame
inheritance or flips. The client builds frame recipes from the entire bitmap;
crop metadata is irrelevant. It must choose the correct transparent background
index and use explicit durations. Frame names and ordering are supplied by the
client. With a fully opaque palette the background index can be opaque; the
adapter rejects uncovered pixels when Pixelbolt renders them transparent.
Referenced Studio source IDs and pixel revisions belong in the draft's
provenance and layer metadata.

Each recipe is rendered twice, with actual colours and opaque unique index
markers. The adapter compares every visible output pixel with its marker-derived
palette entry. Incompatible blending, missing markers and ambiguous results fail
with the frame number and pixel coordinate. The adapter never reconstructs
indices by matching colours alone, so duplicate and reserved entries survive.
Some Pixelbolt operations and colours cannot be represented by this contract;
the client must correct the recipe or choose another compatible producer.

Run the synthetic verification with
`PIXELBOLT_ROOT=/path/to/pixelbolt node tools/pixelbolt-adapter/test.mjs`.
