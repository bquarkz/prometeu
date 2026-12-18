#!/usr/bin/env python3
"""Reuse a captured walker bundle's bank, preloading it for the resident PBS."""

import json, shutil, struct, sys
from pathlib import Path

walker, pbx, out = map(Path, sys.argv[1:])
out.mkdir(parents=True, exist_ok=False)
for name in ("asset_table.json", "asset_table_metadata.json"):
    shutil.copyfile(walker / name, out / name)
shutil.copyfile(pbx, out / "program.pbx")
manifest = json.loads((walker / "manifest.json").read_text())
manifest["capabilities"] = ["scene", "composer"]
manifest["preload"] = [{"asset_id": 1, "slot": 0}]
(out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
(out / "preload.json").write_text(json.dumps(manifest["preload"]) + "\n")
data = (walker / "assets.pa").read_bytes()
length = struct.unpack_from("<I", data, 8)[0]
offset = struct.unpack_from("<Q", data, 12)[0]
header = json.loads(data[32 : 32 + length])
header["preload"] = manifest["preload"]
encoded = json.dumps(header, separators=(",", ":")).encode()
prefix = bytearray(data[:32])
struct.pack_into("<I", prefix, 8, len(encoded))
struct.pack_into("<Q", prefix, 12, 32 + len(encoded))
(out / "assets.pa").write_bytes(prefix + encoded + data[offset:])
