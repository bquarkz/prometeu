#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
"$ROOT/studio/gradlew" -p "$ROOT/studio" :prometeu-app:prepareDevClasspath -PprometeuDevVersion=true
"$ROOT/studio/gradlew" -p "$ROOT/integration-tests" test exportInteropFixture "$@"
export IRBACKEND_JAVA_FIXTURE="$ROOT/integration-tests/build/interop-fixtures"
exec cargo test --locked --manifest-path "$ROOT/integration-tests/irbackend/Cargo.toml" --test interop -- --include-ignored
