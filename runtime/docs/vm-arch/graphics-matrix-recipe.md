# Repeatable graphics matrix recipe

Run this from the workspace root with a **new absolute output directory outside
the checkout**, an existing preserved oracle directory and the actual packed
cartridge directory. The script refuses an existing output path; it never records
or overwrites an oracle. Review the commands and ensure exclusive measurement
conditions before running. It stops on the first failure and retains partial
results; a partial directory is not a successful collection. The optional
visible desktop run requires explicit `RUN_DESKTOP=yes`, an available GUI and
any required permission. Default `RUN_DESKTOP=no` does not open a window.
`blit_residency` invokes `ps`; if denied by the sandbox, the collection stops
and the raw error remains, rather than treating an empty report as a result.

```bash
#!/usr/bin/env bash
set -eu
: "${RUN_DIR:?set a new absolute output path outside the checkout}"
: "${CARTRIDGE:?set the packed cartridge directory}"
: "${ORACLE:?set the preserved replay oracle directory}"
RUN_DESKTOP=${RUN_DESKTOP:-no}
case "$RUN_DIR" in /*) ;; *) echo 'RUN_DIR must be absolute' >&2; exit 1;; esac
case "$RUN_DESKTOP" in yes|no) ;; *) echo 'RUN_DESKTOP must be yes or no' >&2; exit 1;; esac
[ -z "${CARGO_TARGET_DIR:-}" ] && [ -z "${CARGO_BUILD_TARGET:-}" ] || {
  echo 'use the default host target and target directory for this recipe' >&2; exit 1;
}
[ -d "$CARTRIDGE" ] && [ -d "$ORACLE" ] || { echo 'missing cartridge or oracle' >&2; exit 1; }
python3 - "$RUN_DIR" <<'PY'
import pathlib, sys
root = pathlib.Path.cwd().resolve()
run = pathlib.Path(sys.argv[1]).resolve()
if run == root or root in run.parents:
    raise SystemExit('RUN_DIR must be outside the checkout')
PY
mkdir "$RUN_DIR"
RUN_DIR=$(cd "$RUN_DIR" && pwd -P)
CARTRIDGE=$(cd "$CARTRIDGE" && pwd -P)
ORACLE=$(cd "$ORACLE" && pwd -P)
export RUN_DIR CARTRIDGE ORACLE

# Build the release executables before freezing provenance. Do not mix the
# raster-diagnostics feature into these timing builds.
(cd runtime && cargo build --release -p prometeu-drivers --example graphics_measure --example effects_measure)
(cd runtime && cargo build --release -p prometeu-host-headless --features raster-measure \
  --example graphics_headless_measure --example blit_replay --example raster_operator_measure \
  --example row_cache_measure --example row_cache_spatial --example blit_residency \
  --example glyph_layout_measure --example sprite_emit_measure --example resource_close_measure)
if [ "$RUN_DESKTOP" = yes ]; then
  (cd runtime && cargo build --release -p prometeu-host-desktop-winit --example desktop_measure)
fi

# Capture tracked and non-ignored untracked source bytes, plus all packed
# cartridge and oracle bytes. Symlinks are recorded as links in source and
# rejected in the input trees; ignored build outputs are not source inputs.
cat > "$RUN_DIR/provenance.py" <<'PY'
import hashlib, json, os, pathlib, platform, subprocess, sys
root = pathlib.Path.cwd().resolve()
out = pathlib.Path(sys.argv[1])
cart, oracle = (pathlib.Path(os.environ[k]) for k in ('CARTRIDGE', 'ORACLE'))
def digest_file(p):
    h = hashlib.sha256()
    with p.open('rb') as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()
def tree(p):
    result = {}
    for f in sorted(p.rglob('*')):
        if f.is_symlink():
            raise SystemExit('input symlink requires an explicit frozen copy: ' + str(f))
        if f.is_file():
            result[str(f.relative_to(p))] = digest_file(f)
    return result
names = subprocess.check_output(['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard'], cwd=root).split(b'\0')
sources = {}
for raw in sorted(set(filter(None, names))):
    name = os.fsdecode(raw)
    p = root / name
    if p.is_symlink():
        sources[name] = {'symlink': os.readlink(p)}
    elif p.is_file():
        sources[name] = {'sha256': digest_file(p), 'mode': p.stat().st_mode & 0o777}
    elif p.exists():
        raise SystemExit('non-file tracked source requires explicit handling: ' + name)
    else:
        sources[name] = {'missing': True}
bindir = root / 'runtime/target/release/examples'
executables = ['graphics_measure','effects_measure','graphics_headless_measure','blit_replay',
               'raster_operator_measure','row_cache_measure','row_cache_spatial','blit_residency',
               'glyph_layout_measure','sprite_emit_measure','resource_close_measure']
if os.environ.get('RUN_DESKTOP') == 'yes':
    executables.append('desktop_measure')
record = {'head': subprocess.check_output(['git','rev-parse','HEAD'], cwd=root, text=True).strip(),
          'status': subprocess.check_output(['git','status','--porcelain=v1'], cwd=root, text=True),
          'sources': sources, 'cartridge': tree(cart), 'oracle': tree(oracle),
          'executables': {x: digest_file(bindir / x) for x in executables},
          'platform': platform.platform(), 'machine': platform.machine(), 'processor': platform.processor(),
          'rustc': subprocess.check_output(['rustc','-vV'], text=True),
          'cargo': subprocess.check_output(['cargo','--version'], text=True),
          'rustflags': os.environ.get('RUSTFLAGS'), 'cargo_encoded_rustflags': os.environ.get('CARGO_ENCODED_RUSTFLAGS'),
          'rustup_toolchain': os.environ.get('RUSTUP_TOOLCHAIN'),
          'cargo_build_target': os.environ.get('CARGO_BUILD_TARGET'),
          'profile': 'release', 'features': ['raster-measure for headless replay and operators'],
          'desktop_requested': os.environ.get('RUN_DESKTOP') == 'yes'}
out.write_text(json.dumps(record, sort_keys=True, indent=2) + '\n')
PY
export RUN_DESKTOP
python3 "$RUN_DIR/provenance.py" "$RUN_DIR/before.json"

controlled() {
  name=$1
  iteration=$2
  case "$name" in
    full)               python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --output "$RUN_DIR/$name-$iteration" ;;
    incremental)        python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --incremental --output "$RUN_DIR/$name-$iteration" ;;
    no-map)             python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --no-tilemap --output "$RUN_DIR/$name-$iteration" ;;
    mixed-full)         python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --mixed --output "$RUN_DIR/$name-$iteration" ;;
    mixed-incremental)  python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --mixed --incremental --output "$RUN_DIR/$name-$iteration" ;;
    mixed-no-map)       python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --mixed --no-tilemap --output "$RUN_DIR/$name-$iteration" ;;
    beacon)             python3 tooling/scripts/graphics-measure.py --no-build --frames 600 --cartridge "$CARTRIDGE" --output "$RUN_DIR/$name-$iteration" ;;
    *) return 1 ;;
  esac
}
for i in 0 1 2; do
  if [ "$i" = 1 ]; then
    order='beacon mixed-no-map mixed-incremental mixed-full no-map incremental full'
  else
    order='full incremental no-map mixed-full mixed-incremental mixed-no-map beacon'
  fi
  for name in $order; do controlled "$name" "$i"; done
done

# Paired controls use the same packets and preserved oracle. The copy interval
# is distinct from composition; copy and measure each validate pixels first.
replay() {
  variant=$1
  blender=$2
  mode=$3
  iteration=$4
  if [ "$blender" = scalar ]; then scalar=1; else scalar=; fi
  (cd runtime && env -u BLIT_SCENE -u BLIT_SET -u BLIT_UNUSED_CAPACITY -u BLIT_SCALAR \
    BLIT_EXTENDED=1 BLIT_VARIANT="$variant" BLIT_SAMPLES=240 ${scalar:+BLIT_SCALAR=1} \
    ./target/release/examples/blit_replay "$mode" "$ORACLE") \
    > "$RUN_DIR/replay-$mode-$variant-$blender-$iteration.json"
}
for i in 0 1 2; do
  if [ "$i" = 1 ]; then pairs='normal:host normal:scalar control:host control:scalar';
  else pairs='control:scalar control:host normal:scalar normal:host'; fi
  for pair in $pairs; do
    variant=${pair%:*}; blender=${pair#*:}
    replay "$variant" "$blender" measure "$i"
    replay "$variant" "$blender" copy "$i"
  done
done
for i in 0 1 2; do
  if [ "$i" = 1 ]; then order='row_cache_spatial row_cache_measure effects_measure raster_operator_measure';
  else order='raster_operator_measure effects_measure row_cache_measure row_cache_spatial'; fi
  for executable in $order; do
    case "$executable" in
      row_cache_measure|row_cache_spatial) arg='measure 100' ;;
      *) arg=100 ;;
    esac
    (cd runtime && ./target/release/examples/"$executable" $arg) > "$RUN_DIR/$executable-$i.json"
  done
done
for case_name in dense sparse sparse-v1; do
  case "$case_name" in dense) set --;; sparse) set -- sparse;; sparse-v1) set -- sparse v1;; esac
  (cd runtime && ./target/release/examples/glyph_layout_measure "$@") > "$RUN_DIR/glyph-$case_name.json"
done
(cd runtime && ./target/release/examples/sprite_emit_measure) > "$RUN_DIR/sprite-emit.jsonl"
for mode in default delayed retention; do
  case "$mode" in default) set --;; delayed) set -- --delayed;; retention) set -- --retention;; esac
  (cd runtime && ./target/release/examples/resource_close_measure "$@") > "$RUN_DIR/close-$mode.jsonl"
done
(cd runtime && ./target/release/examples/blit_residency) > "$RUN_DIR/residency.json" 2> "$RUN_DIR/residency.stderr"

# Desktop is never implicit. It needs a visible surface; incomplete samples
# return a nonzero exit. These are API times, not physical scanout.
if [ "$RUN_DESKTOP" = yes ]; then
  for i in 0 1 2; do
    (cd runtime && PROMETEU_GRAPHICS_METRICS="$RUN_DIR/desktop-$i.json" \
      ./target/release/examples/desktop_measure "$CARTRIDGE" 60 samples) \
      > "$RUN_DIR/desktop-$i.stdout" 2> "$RUN_DIR/desktop-$i.stderr"
  done
fi
python3 "$RUN_DIR/provenance.py" "$RUN_DIR/after.json"
python3 - "$RUN_DIR/before.json" "$RUN_DIR/after.json" <<'PY'
import json, sys
a, b = (json.load(open(p)) for p in sys.argv[1:])
for key in ('head', 'sources', 'cartridge', 'oracle', 'executables', 'rustflags', 'cargo_encoded_rustflags', 'rustup_toolchain', 'cargo_build_target'):
    if a[key] != b[key]:
        raise SystemExit('provenance changed during collection: ' + key)
print('provenance unchanged; preserve both manifests')
PY
```

The controlled and Beacon programs themselves discard 120 warmup frames and
retain 600; the replay uses 120 warmups and 240 samples per case. Operator
and effect examples retain their own documented warmups. `row_cache_measure`
and `row_cache_spatial` reject timing mode in diagnostic builds. Run the
separate diagnostic recipes in [raster diagnostics](raster-diagnostics.md) and
[row cache measurement](row-cache-measurement.md) **after** the timing series;
they rebuild the executable with additional counters, so record those diagnostic
binary hashes separately and never treat their timings as reference data.

The manifest hashes source files visible to Git (including non-ignored untracked
files), packed inputs and the actual executables. It does not record ignored
source inputs, symlink targets, CPU governor, temperature, display visibility or
physical power state: freeze relevant ignored inputs separately and record the
observable host/thermal conditions manually. Check the `before.json`/`after.json`
and each exit status before interpreting results. Run the final project quality
gate separately on the delivered state; this recipe does not perform it.
