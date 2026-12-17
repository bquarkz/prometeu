#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
"$ROOT/studio/gradlew" -p "$ROOT/studio" :prometeu-app:prepareDevClasspath -PprometeuDevVersion=true
exec "$ROOT/studio/gradlew" -p "$ROOT/integration-tests" test "$@"
