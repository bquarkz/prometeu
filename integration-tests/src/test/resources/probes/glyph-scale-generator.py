"""Generate an editable Pong-based asset scale fixture using only the Python standard library."""
import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import shutil
import struct
import tempfile
import uuid
import zlib


SEED = None
NAMESPACE = uuid.UUID("61f53f88-8e3c-4bd0-8aa2-eb401606538c")
# One transparent and three opaque colors shared by every sheet of a tile size.
FAMILIES = (
    (8, "terrain", "tileset", ("00000000", "256054FF", "56AE73FF", "E2CA75FF")),
    (16, "actors", "sprites", ("00000000", "353D71FF", "9667BEFF", "F2AE86FF")),
    (32, "interface", "ui", ("00000000", "31465FFF", "51A6C3FF", "D6E4EEFF")),
)


def identity(key):
    return str(uuid.uuid5(NAMESPACE, key))


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, separators=(",", ":")) + "\n", encoding="utf-8")


def png(rows, colors):
    def chunk(tag, payload):
        return (struct.pack(">I", len(payload)) + tag + payload
                + struct.pack(">I", zlib.crc32(tag + payload)))

    palette = [bytes.fromhex(color) for color in colors]
    header = struct.pack(">2I5B", len(rows[0]), len(rows), 8, 3, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"PLTE", b"".join(color[:3] for color in palette))
            + chunk(b"tRNS", bytes(color[3] for color in palette))
            + chunk(b"IDAT", zlib.compress(b"".join(b"\x00" + row for row in rows)))
            + chunk(b"IEND", b""))


@dataclass
class Sheet:
    id: str
    crops: list
    rows: list
    tile: int

    def crop_png(self, index, colors):
        crop = self.crops[index]
        x, y = crop["column"] * self.tile, crop["row"] * self.tile
        return png([row[x:x + self.tile] for row in self.rows[y:y + self.tile]], colors)


def make_sheet(project, family, number, tile, colors):
    path = f"sources/{family}/sheet_{number:02}.png"
    source_id = identity(path)
    side = 256
    columns = side // tile
    rows = [bytearray(side) for _ in range(side)]
    crops = []
    for index in range(columns * columns):
        col, row = index % columns, index // columns
        crops.append(dict(id=identity(f"{path}/{index}"), column=col, row=row, width=0, height=0))
        pattern = (index + (number + 1) * 1024) * 2654435761
        for y in range(1, tile - 1):
            for x in range(1, tile - 1):
                bit = (pattern >> ((x + 5*y) % 31)) & 1
                rows[row*tile + y][col*tile + x] = 1 + ((x + y + bit + index) % 3)
    image = project / path
    image.parent.mkdir(parents=True, exist_ok=True)
    image.write_bytes(png(rows, colors))
    bitmap = dict(schemaVersion=1, width=side, height=side, rgba8888=colors,
                  rows=[list(row) for row in rows])
    write_json(project / "assets/.library" / (source_id + ".json"),
               dict(id=source_id, path=path, width=side, height=side, tileSize=tile, crops=crops,
                    recipe=dict(importer="png", version=1, mode="grid", cellWidth=tile, cellHeight=tile),
                    bitmap=bitmap))
    return Sheet(source_id, crops, rows, tile)


def make_bank(project, address, specialization, tile, colors, selection, locked):
    bank = project / "assets" / address
    bank.mkdir(parents=True)
    artifacts, links, slots = [], [], {}
    capacity = (256 // tile)**2
    for index, (sheet, crop_index) in enumerate(selection):
        crop_id = sheet.crops[crop_index]["id"]
        key = identity(f"{address}/{crop_id}")
        filename = f"lib-{sheet.id}-{crop_id}.png"
        content = sheet.crop_png(crop_index, colors)
        (bank / filename).write_bytes(content)
        artifacts.append(dict(artifact_id=key, index=index, file=filename,
                              fingerprint=hashlib.sha256(content).hexdigest()))
        links.append(dict(sourceId=sheet.id, cropId=crop_id, path=filename))
        slots[key] = (index * 7) % capacity

    schemas, variants, palettes = [], [], []
    for offset, group in enumerate(("primary", "accent")):
        members = artifacts[offset::2]
        if not members:
            continue
        variant = identity(f"{address}/{group}/night")
        schemas.append(dict(schema_id=group, status="ok", version=1,
                            material_indices={str(i): "#" + color for i, color in enumerate(colors)},
                            artifact_bindings=[dict(artifact_id=a["artifact_id"], fingerprint=a["fingerprint"])
                                               for a in members]))
        night = (colors[0], colors[2], colors[3], colors[1])
        variants.append(dict(palette_id=variant, name="Night", schema_id=group, version=1,
                             colors=["#" + color for color in night]))
        for palette_id, values in ((f"original:{group}", colors), (variant, night)):
            signed = [int.from_bytes(bytes.fromhex(c), "big", signed=True) for c in values]
            palettes.append(dict(index=len(palettes), palette_id=palette_id, palette=dict(rgba8888=signed)))

    write_json(bank / "asset.json", dict(
        schema_version=2, asset_uuid=identity(address), name=Path(address).name, type="glyph_bank",
        preload=dict(enabled=False), output=dict(format="GLYPH/indexed_v1", codec="NONE",
        metadata=dict(tile_size=f"{tile}x{tile}", specialization={"tileset": "tilemap", "sprites": "sprite", "ui": "ui"}[specialization]), pipeline=dict(palettes=palettes)),
        artifacts=artifacts, glyph_slots=[a["artifact_id"] for a in artifacts],
        palette_slots=[p["palette_id"] for p in palettes]))
    write_json(bank / "glyph-material.json", dict(schema_version=1, schemas=schemas, palettes=variants))
    write_json(bank / "studio.asset.json", dict(schema_version=1, glyph_bank_specialization=specialization))
    write_json(bank / "glyph-atlas.studio.json", dict(version=1, slots=slots))
    write_json(bank / "library-glyphs.studio.json", links)
    if locked:
        write_json(bank / "bank-lock.studio.json", dict(version=1, locked=True))


def generate(project):
    project.mkdir()
    for folder in ("src", "scenes", "prefabs", "sources", "assets"):
        shutil.copytree(SEED / folder, project / folder,
                        ignore=shutil.ignore_patterns("cache.json", "local", ".DS_Store"))
    signals = project / "assets/signals/asset.json"
    signals_manifest = json.loads(signals.read_text())
    signals_manifest["output"]["metadata"]["specialization"] = "sprite"
    write_json(signals, signals_manifest)
    config = json.loads((SEED / "prometeu.json").read_text())
    write_json(project / "prometeu.json", config)
    registry = project / "assets/.prometeu/index.json"
    catalog = json.loads(registry.read_text())
    for tile, family, specialization, colors in FAMILIES:
        sheets = [make_sheet(project, family, i, tile, colors) for i in range(20)]
        for number, sheet in enumerate(sheets):
            address = f"lab/{family}/atlas_{number:02}"
            count = {8: 96, 16: 48, 32: 16}[tile] * (1 + number % 3)
            selection = [(sheet, i) for i in range(count)]
            if tile == 8 and number == 0:
                selection = [(other, i) for other in sheets[:8] for i in range(96)]
            make_bank(project, address, specialization, tile, colors, selection, number == 9)
            catalog["assets"].append(dict(asset_id=catalog["next_asset_id"], asset_uuid=identity(address),
                                          root=address, included_in_build=number == 1))
            catalog["next_asset_id"] += 1
    write_json(registry, catalog)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    SEED = args.seed.resolve()
    destination = args.output.resolve()
    if destination.exists():
        parser.exit(1, f"Project already exists at {destination}. Choose a new --output directory.\n")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
        staging = Path(temp) / "project"
        generate(staging)
        staging.rename(destination)
    print(destination)
