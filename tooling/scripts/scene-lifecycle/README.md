# Scene lifecycle local test

This focused test compiles authored Scenes through the installed Studio frontend
and the supplied Rust compiler, then runs them on the supplied headless runtime.
It uses temporary projects and reads the Beacon terrain sources and stress-test
asset pack without modifying either project.

Prepare the Studio distribution and native binaries, then run from the repository
root:

```sh
tooling/.venv/bin/python tooling/scripts/scene-lifecycle/run.py \
  --distribution studio/prometeu-app/build/install/prometeu-app \
  --compiler runtime/target/release/prometeu \
  --runtime runtime/target/release/prometeu-headless
```

Pass `--host-stop` to also run the desktop host's real-process STOP test. It
requires local loopback sockets and Cargo. The checks cover activation and
reactivation, Ready without tilemap drawing, zero and eight bindings, hierarchy
and dynamic objects, UI activation, cleanup ordering, reuse and conflicts of a
layer, missing glyph, hook failure and the 60-frame cleanup timeout. This is a
focused local test, not the repository `verify` gate.
