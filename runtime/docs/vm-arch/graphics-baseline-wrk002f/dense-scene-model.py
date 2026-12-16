"""Reproduce the sprites256 cost-model check using the archived release receipts."""
from collections import Counter
import json
from pathlib import Path
from statistics import mean


DATA = Path(__file__).resolve().parent / "data"
CAMERAS = [(0, 0), (1, 3), (7, 7), (15, 17), (31, 33), (200, 100), (3, 5), (3, 5)]
WIDTH, HEIGHT, TILE = 640, 360, 16


def load(name):
    return json.loads((DATA / name).read_text())


def count_glyph(counts, path, x, y, glyph, flip_x, flip_y, copies=1):
    """Reconstruct visible row widths and source alpha from blit_replay::bank(kind=11)."""
    left, right = max(-x, 0), min(TILE, WIDTH - x)
    span = right - left
    for row in range(max(-y, 0), min(TILE, HEIGHT - y)):
        atlas_y = TILE * (glyph // 16) + (15 - row if flip_y else row)
        for column in range(left, right):
            atlas_x = TILE * (glyph % 16) + (15 - column if flip_x else column)
            index = (glyph * 17 + atlas_x * 7 + atlas_y * 11 + (atlas_x ^ atlas_y)) % 16
            alpha = "opaque"
            if index == 0:
                alpha = "transparent"
            elif index in (2, 3, 4):
                alpha = "partial"
            counts[path, flip_x, span, alpha] += copies


def reconstruct():
    counts = Counter()
    for cx, cy in CAMERAS:
        # blit_replay::packet emits sprites in screen coordinates.
        for i in range(256):
            count_glyph(counts, "sprite", i * 37 % 660 - 10, i * 53 % 380 - 10,
                        i % 4, i % 2 == 0, i % 3 == 0)
        # blit_replay::map uses the same cells on four independently drawn layers.
        active_tiles = 0
        for ty in range(cy // TILE, (cy + HEIGHT - 1) // TILE + 1):
            for tx in range(cx // TILE, (cx + WIDTH - 1) // TILE + 1):
                i = ty * 96 + tx
                if i % 17 == 0:
                    active_tiles += 1
                    count_glyph(counts, "tile", TILE * tx - cx, TILE * ty - cy,
                                (i * 37 + i // 19) % 256, i % 2 == 0, i % 3 == 0, copies=4)
        assert active_tiles > 0  # Each layer visits its first cache slot on each camera.
    return counts


def reconcile(counts, diagnostic):
    assert diagnostic["frames"] == len(CAMERAS)
    layers, sprites = diagnostic["layers"], diagnostic["sprites"]
    assert len(layers) == 4
    assert all(layer["fill_writes"] == layer["cache_writes"] == 0 for layer in layers)
    assert diagnostic["hits_unprepared"] == diagnostic["hits_prepared"] == diagnostic["bypasses"] == 0
    assert diagnostic["empty_misses"] + diagnostic["collisions"] == diagnostic["probes"]
    path_counts = Counter()
    full_width = Counter()
    nontransparent_sprites = 0
    for (path, flip, span, alpha), n in counts.items():
        path_counts[path] += n
        if span == TILE:
            full_width[flip, alpha] += n
        if path == "sprite" and alpha != "transparent":
            nontransparent_sprites += n
    assert path_counts["tile"] == sum(layer["indexed_writes"] for layer in layers)
    assert path_counts["sprite"] == sprites["logical_assignments"]
    assert nontransparent_sprites == sprites["nontransparent_pixels"]
    return path_counts, full_width


def indexed_time_us(cases, full_width):
    rows = {(c["reverse"], c["pattern"]): c for c in cases
            if c["op"] == "indexed" and c["opaque_destination"] and c["length"] == TILE}
    total_ns = 0.0
    for flip in (False, True):
        mixed = rows[flip, "mixed"]
        cost_ns = {}
        for alpha in ("opaque", "transparent"):
            case = rows[flip, alpha]
            cost_ns[alpha] = case["mean_ns"] / case["work_pixels"]
        # Linear mixture is a model assumption tested against the timed scene.
        cost_ns["partial"] = (
            mixed["mean_ns"] - mixed["source_transparent_pixels"] * cost_ns["transparent"]
            - mixed["source_opaque_pixels"] * cost_ns["opaque"]
        ) / mixed["source_partial_pixels"]
        total_ns += sum(full_width[flip, alpha] * cost for alpha, cost in cost_ns.items())
    return total_ns / (len(CAMERAS) * 1000)


def model_run(run, diagnostic, full_width):
    indexed = indexed_time_us(load(f"operators{run}.json")["cases"], full_width)
    probes = {c["scenario"]: c["mean_ns_per_probe"] for c in load(f"row-cache{run}.json")["cases"]
              if c["size"] == TILE and c["pattern"] == "mixed"}
    cold = len(CAMERAS) * len(diagnostic["layers"])
    cache = (cold * probes["cold"] + (diagnostic["empty_misses"] - cold) * probes["miss"]
             + diagnostic["collisions"] * probes["collision"]) / (len(CAMERAS) * 1000)
    fill = next(c["mean_ns"] / 1000 for c in load(f"effects{run}.json")["cases"]
                if c["operation"] == "fill" and c["affected_layers"] == 1)
    replay = load(f"replay-normal-host{run}.json")
    assert replay["variant"] == "normal" and replay["row_blender"] == "host"
    ns = next(s["ns"] for s in replay["measurements"] if s["scene"] == "sprites256")
    assert len(ns) == 240
    return indexed, cache, fill, indexed + cache + fill, mean(ns) / 1000


def main():
    receipt = load("layer-sprite-diagnostics.json")
    assert receipt["divergent_pixels"] == 0 and receipt["variant"] == "normal"
    diagnostic = next(s for s in receipt["diagnostics"] if s["scene"] == "sprites256")
    counts = reconstruct()
    paths, full_width = reconcile(counts, diagnostic)
    print("Eight packets, tile and sprite assignments:", paths["tile"], paths["sprite"])
    for flip in (False, True):
        print("Full-width reverse =", flip, "opaque, transparent, partial:",
              *(full_width[flip, alpha] for alpha in ("opaque", "transparent", "partial")))
    print("run  indexed_us  cache_us  clear_proxy_us  model_us  replay_mean_us")
    for run in range(3):
        print(run, *(f"{value:.3f}" for value in model_run(run, diagnostic, full_width)))


if __name__ == "__main__":
    main()
