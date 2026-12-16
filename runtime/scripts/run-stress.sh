#!/bin/bash
set -e

cargo run -p pbxgen-stress
cargo run -p prometeu-host-desktop-winit --release -- --run test-cartridges/stress-console