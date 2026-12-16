# Dummy Boy

Dummy Boy is a silent visual fixture. It clears the frame and draws a centered
square whose fill color cycles deterministically across frames. It requires only
the `gfx2d` capability and has no asset pack or audio commands.

From the runtime root:

```sh
cargo run -p pbxgen-dummy-boy
cargo run -p prometeu-host-desktop-winit -- --run test-cartridges/dummy-boy.pgc
cargo test -p pbxgen-dummy-boy
```

For the local console library, regenerate both distributable cartridges with
`python3 scripts/ship-test-cartridges.py` from the runtime root, then start the
desktop host with `--games-root test-cartridges`. The script uses the runtime
CLI's `ship` command and a deterministic placeholder cover.

Regeneration removes this fixture's obsolete `assets.pa` if present. The tests
check generator output, six visual frames and silent headless audio.

The musical workload lives in [Stress Console](../stress-console/README.md).
