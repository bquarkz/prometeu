# Studio protocol test vectors

These protocol 3.0 vectors mirror `devtools/studio-protocol/fixtures` in
`prometeu-runtime`. Keep both copies identical when changing the protocol.

`pause.hex` checks the control header; `rgba.hex` checks frame metadata and pixels.
`log-events.json` mirrors the canonical Runtime `devtools/log-events/events.json`
for typed scalar and template conformance. The hex fixtures are fixed reference bytes, independent of the Java encoder under test.
Studio unit tests load these resources from the classpath so a standalone checkout
does not need a sibling runtime repository. Cross-repository qualification belongs
to `prometeu-tooling`.
