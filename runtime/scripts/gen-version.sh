#!/bin/bash
# Get version from git tag or fallback to Cargo.toml version
VERSION=$(git describe --tags --abbrev=0 2>/dev/null || grep -m 1 '^version =' crates/tools/prometeu-cli/Cargo.toml | cut -d '"' -f 2 || echo "0.1.0")
if ! printf '%s\n' "$VERSION" | cmp -s - VERSION.txt; then
    printf '%s\n' "$VERSION" > VERSION.txt
fi
echo "Generated VERSION.txt with version $VERSION"
