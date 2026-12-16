#!/bin/bash
set -euo pipefail

if [ "$#" -ne 0 ]; then
    echo "local-dist.sh no longer accepts cargo-dist arguments; use make -C tooling build-runtime and PROMETEU_RUNTIME_TARGET." >&2
    exit 2
fi
echo "local-dist.sh is deprecated; delegating to tooling build-runtime." >&2
exec make -C "$(dirname "$0")/../../tooling" build-runtime
