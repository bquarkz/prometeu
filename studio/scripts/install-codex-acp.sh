#!/bin/bash
set -euo pipefail

# Explicit, per-user installation. Never modifies system Node/npm, Codex login or project files.
studio_state_root="${STUDIO_STATE_ROOT:-$HOME/.prometeu-studio}"
studio_adapter_version=2.9.0
studio_node="${STUDIO_NODE_BIN:-}"
if [ -z "$studio_node" ]; then
    for studio_candidate in "$(command -v node 2>/dev/null || true)" /opt/homebrew/bin/node "$HOME"/.nvm/versions/node/v*/bin/node; do
        [ -x "$studio_candidate" ] || continue
        if "$studio_candidate" -e 'process.exit(Number(process.versions.node.split(".")[0]) >= 22 ? 0 : 1)' >/dev/null 2>&1; then
            studio_node="$studio_candidate"; break
        fi
    done
fi
if [ -z "$studio_node" ] || ! "$studio_node" -e 'process.exit(Number(process.versions.node.split(".")[0]) >= 22 ? 0 : 1)' >/dev/null 2>&1; then
    echo 'A working Node.js 22+ is required. Set STUDIO_NODE_BIN to its absolute executable.' >&2; exit 1
fi
studio_node_dir="$(cd "$(dirname "$studio_node")" && pwd)"
studio_node="$studio_node_dir/$(basename "$studio_node")"
studio_install="$studio_state_root/agents/codex-acp/$studio_adapter_version"
studio_entry="$studio_install/node_modules/@agentclientprotocol/codex-acp/dist/index.js"
studio_package="$studio_install/node_modules/@agentclientprotocol/codex-acp/package.json"
studio_existing_version=""
if [ -f "$studio_package" ]; then
    studio_existing_version="$("$studio_node" -p 'require(process.argv[1]).version' "$studio_package")"
fi
if [ "$studio_existing_version" != "$studio_adapter_version" ] || [ ! -f "$studio_entry" ]; then
    studio_npm="${STUDIO_NPM_CLI:-$studio_node_dir/../lib/node_modules/npm/bin/npm-cli.js}"
    if [ ! -f "$studio_npm" ]; then echo 'npm CLI not found beside Node. Set STUDIO_NPM_CLI to npm-cli.js.' >&2; exit 1; fi
    PATH="$studio_node_dir:$PATH" "$studio_node" "$studio_npm" install --prefix "$studio_install" \
        "@agentclientprotocol/codex-acp@$studio_adapter_version" --registry=https://registry.npmjs.org \
        --ignore-scripts --no-audit --no-fund
fi
studio_codex="${STUDIO_CODEX_BIN:-$(command -v codex 2>/dev/null || true)}"
if [ -n "$studio_codex" ]; then
    case "$("$studio_codex" --version 2>/dev/null || true)" in
        'codex-cli 0.171.'*) ;;
        *) studio_codex="" ;;
    esac
fi
mkdir -p "$studio_state_root/bin"
studio_launcher="$studio_state_root/bin/codex-acp"
if [ -e "$studio_launcher" ] && [ "$(sed -n '2p' "$studio_launcher")" != '# Prometeu managed ACP launcher' ]; then
    echo "Refusing to replace an unmanaged launcher: $studio_launcher" >&2; exit 1
fi
studio_temporary="$(mktemp "$studio_state_root/bin/.codex-acp.XXXXXX")"
trap 'if [ -n "$studio_temporary" ]; then rm -f "$studio_temporary"; fi' EXIT
{
    printf '#!/bin/bash\n# Prometeu managed ACP launcher\n'
    printf 'export PATH=%q:"$PATH"\n' "$studio_node_dir"
    if [ -n "$studio_codex" ]; then printf 'export CODEX_PATH=%q\n' "$studio_codex"; else printf 'unset CODEX_PATH\n'; fi
    printf 'exec %q %q "$@"\n' "$studio_node" "$studio_entry"
} > "$studio_temporary"
chmod 700 "$studio_temporary"
mv -f "$studio_temporary" "$studio_launcher"
studio_temporary=""
# Preserve an explicit global choice. Never import settings from an arbitrary project.
"$studio_node" - "$studio_state_root/ai-settings.json" "$studio_launcher" <<'JS'
const fs = require('node:fs');
const [file, executable] = process.argv.slice(2);
try { fs.writeFileSync(file, JSON.stringify({executable, arguments: []}, null, 2) + '\n', {flag: 'wx', mode: 0o600}); }
catch (error) { if (error.code !== 'EEXIST') throw error; }
JS
printf 'Installed Codex ACP %s: %s\n' "$studio_adapter_version" "$studio_launcher"
printf 'Node: %s\n' "$studio_node"
if [ -n "$studio_codex" ]; then printf 'Reusing Codex: %s\n' "$studio_codex"; else printf 'Using the adapter package compatible Codex dependency.\n'; fi
