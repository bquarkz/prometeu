#!/bin/bash
# Write the release product version to the SDK metadata file.
set -euo pipefail
VERSION=$(cat ../product-version.txt)
test -n "$VERSION"
if ! printf '%s\n' "$VERSION" | cmp -s - VERSION.txt; then
    printf '%s\n' "$VERSION" > VERSION.txt
fi
echo "Generated VERSION.txt with version $VERSION"
