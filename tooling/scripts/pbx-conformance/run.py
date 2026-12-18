"""Build a production-loader harness without writing into the runtime checkout."""

import argparse
import hashlib
import json
import os
import pathlib
import platform
import subprocess
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument("--studio", type=pathlib.Path, required=True)
parser.add_argument("--runtime", type=pathlib.Path, required=True)
parser.add_argument(
    "--fixtures",
    type=pathlib.Path,
    default=pathlib.Path("prometeu-compiler/prometeu-build-pipeline/build/registry-conformance"),
    help="Fixture directory; relative paths resolve from --studio",
)
parser.add_argument(
    "--online", action="store_true", help="Allow Cargo to fetch uncached dependencies"
)
parser.add_argument(
    "--registry-only", action="store_true", help="Run synthetic typed Registry fixtures"
)
parser.add_argument(
    "--rom-only", action="store_true", help="Execute the two Studio-authored typed ROM cartridges"
)
parser.add_argument(
    "--animation-only", action="store_true", help="Run mandatory PBS core animation corpus"
)
parser.add_argument(
    "--result-only", action="store_true", help="Run mandatory PBS result return-group corpus"
)
parser.add_argument(
    "--catalog-only", action="store_true", help="Run the catalog admission and execution corpus"
)
parser.add_argument(
    "--memcard-only",
    action="store_true",
    help="Run PBS memcard through production Firmware/SystemOS (native, not installed process)",
)
parser.add_argument(
    "--lifecycle-only",
    action="store_true",
    help="Run PBS guest lifecycle VM and production firmware corpus",
)
parser.add_argument("--release", action="store_true", help="Execute an optimized runtime harness")
parser.add_argument("--set-only", action="store_true", help="Run mandatory PBS Set corpus")
parser.add_argument("--map-only", action="store_true", help="Run mandatory PBS Map/Keyval corpus")
parser.add_argument(
    "--stack-queue-only", action="store_true", help="Run mandatory PBS Stack/Queue corpus"
)
parser.add_argument(
    "--identity-hashing-only",
    action="store_true",
    help="Run mandatory neutral and PBS identity/hash corpus",
)
parser.add_argument(
    "--math-only", action="store_true", help="Run the complete PBS math corpus only"
)
parser.add_argument(
    "--random-only", action="store_true", help="Run the complete PBS Random corpus only"
)
parser.add_argument(
    "--generic-contracts-only",
    action="store_true",
    help="Run the mandatory generic-contract source corpus only",
)
parser.add_argument(
    "--linked-only", action="store_true", help="Run mandatory SDK Linked corpus only"
)
parser.add_argument(
    "--list-cursor-only", action="store_true", help="Run the mandatory SDK List/Cursor corpus only"
)
parser.add_argument(
    "--generic-structs-only",
    action="store_true",
    help="Run the mandatory generic-struct/function source corpus only",
)
args = parser.parse_args()
studio = args.studio.resolve(strict=True)
runtime = args.runtime.resolve(strict=True)
integration_tests = studio.parent / "integration-tests"
target = pathlib.Path(os.environ.get("CARGO_TARGET_DIR") or "target")
os.environ["CARGO_TARGET_DIR"] = str(
    (target if target.is_absolute() else runtime / target).resolve()
)
fixtures = args.fixtures if args.fixtures.is_absolute() else studio / args.fixtures
if not args.math_only:
    provider_vectors = runtime / "crates/console/prometeu-vm/tests/fixtures/random-conformance.tsv"
    consumer_vectors = (
        studio / "prometeu-architecture-tests/src/test/resources/random/random-conformance.tsv"
    )
    if provider_vectors.read_bytes() != consumer_vectors.read_bytes():
        raise SystemExit(
            "Random oracle differs from the selected provider; update provenance and requalify"
        )
provider_hash_vectors = runtime / "crates/console/prometeu-vm/tests/fixtures/hash-conformance.tsv"
consumer_hash_vectors = (
    studio / "prometeu-architecture-tests/src/test/resources/hash/hash-conformance.tsv"
)
if provider_hash_vectors.read_bytes() != consumer_hash_vectors.read_bytes():
    raise SystemExit("Hash oracle differs from selected provider")
print(subprocess.check_output(["rustc", "-Vv"], cwd=runtime, text=True).strip(), flush=True)
for source in [
    pathlib.Path(__file__),
    pathlib.Path(__file__).with_name("main.rs"),
    pathlib.Path(__file__).with_name("stack_queue.rs"),
    pathlib.Path(__file__).with_name("lifecycle.rs"),
    pathlib.Path(__file__).with_name("memcard.rs"),
    integration_tests / "src/test/java/p/studio/compiler/backend/irvm/PbsMemcardTest.java",
    studio
    / "prometeu-compiler/frontends/prometeu-frontend-pbs/src/main/resources/game/stdlib/1/sdk/mem/main.pbs",
    integration_tests / "src/test/java/p/studio/compiler/backend/irvm/PbsGuestLifecycleTest.java",
    integration_tests / "src/test/java/p/studio/compiler/backend/irvm/PbsStackQueueTest.java",
    integration_tests / "src/test/java/p/studio/compiler/backend/irvm/PbsRuntimeRandomTest.java",
    studio
    / "prometeu-compiler/frontends/prometeu-frontend-pbs/src/main/resources/game/stdlib/1/sdk/random/main.pbs",
]:
    print("sha256", source, hashlib.sha256(source.read_bytes()).hexdigest(), flush=True)
print(
    "studio",
    subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=studio, text=True).strip(),
    flush=True,
)
print(
    "runtime",
    subprocess.check_output(["git", "-C", str(runtime), "rev-parse", "HEAD"], text=True).strip(),
    flush=True,
)
print(
    "runtime working tree",
    subprocess.check_output(["git", "-C", str(runtime), "status", "--short"], text=True).strip()
    or "clean",
    flush=True,
)
for source in [
    integration_tests / "src/test/java/p/studio/compiler/backend/irvm/PbsListCursorTest.java",
    integration_tests / "src/test/java/p/studio/compiler/backend/irvm/PbsLinkedTest.java",
    studio
    / "prometeu-compiler/frontends/prometeu-frontend-pbs/src/main/resources/game/stdlib/1/sdk/collections/main.pbs",
    runtime / "crates/console/prometeu-vm/src/virtual_machine/array_copy.rs",
]:
    print("sha256", source, hashlib.sha256(source.read_bytes()).hexdigest(), flush=True)
print(
    "platform",
    platform.platform(),
    "limits=default",
    "capabilities=MEMCARD" if args.memcard_only else "capabilities=NONE",
    flush=True,
)
print("profile", "release" if args.release else "dev", "features=resource-diagnostics", flush=True)
for relative in [
    "Cargo.lock",
    "crates/console/prometeu-vm/tests/fixtures/numeric-conformance.tsv",
    "crates/console/prometeu-vm/tests/fixtures/random-conformance.tsv",
]:
    print(
        "sha256",
        relative,
        hashlib.sha256((runtime / relative).read_bytes()).hexdigest(),
        flush=True,
    )
for name in ["INTRINSICS.csv", "BUILTIN_CONSTANTS.csv"]:
    source = runtime.parent / "docs/specs" / name
    print("sha256", source, hashlib.sha256(source.read_bytes()).hexdigest(), flush=True)
with tempfile.TemporaryDirectory(prefix="pbx-conformance-") as directory:
    root = pathlib.Path(directory)
    manifest = '[package]\nname="studio-pbx-conformance"\nversion="0.1.0"\nedition="2024"\n[dependencies]\n'
    for crate in [
        "prometeu-bytecode",
        "prometeu-hal",
        "prometeu-vm",
        "prometeu-system",
        "prometeu-firmware",
        "prometeu-drivers",
    ]:
        features = ',features=["resource-diagnostics"]' if crate == "prometeu-vm" else ""
        manifest += (
            f"{crate}={{path={json.dumps(str(runtime / 'crates/console' / crate))}{features}}}\n"
        )
    manifest += 'serde_json="1.0.149"\njsonschema={version="0.33",default-features=false}\n'
    (root / "Cargo.toml").write_text(manifest)
    (root / "Cargo.lock").write_text((runtime / "Cargo.lock").read_text())
    (root / "src").mkdir()
    (root / "src/typed_rom.rs").write_bytes(
        pathlib.Path(__file__).with_name("typed_rom.rs").read_bytes()
    )
    (root / "src/main.rs").write_text(pathlib.Path(__file__).with_name("main.rs").read_text())
    (root / "src/stack_queue.rs").write_text(
        pathlib.Path(__file__).with_name("stack_queue.rs").read_text()
    )
    (root / "src/animation.rs").write_text(
        pathlib.Path(__file__).with_name("animation.rs").read_text()
    )
    (root / "src/result.rs").write_text(pathlib.Path(__file__).with_name("result.rs").read_text())
    (root / "src/memcard.rs").write_text(pathlib.Path(__file__).with_name("memcard.rs").read_text())
    (root / "src/lifecycle.rs").write_text(
        pathlib.Path(__file__).with_name("lifecycle.rs").read_text()
    )
    subprocess.run(
        [
            "cargo",
            "run",
            *(["--release"] if args.release else []),
            *([] if args.online else ["--offline"]),
            "--manifest-path",
            str(root / "Cargo.toml"),
            "--",
            str(fixtures.resolve()),
            str(runtime / "devtools/headless-protocol/response.schema.json"),
            *(["--registry-only"] if args.registry_only else []),
            *(["--rom-only"] if args.rom_only else []),
            *(["--animation-only"] if args.animation_only else []),
            *(["--result-only"] if args.result_only else []),
            *(["--catalog-only"] if args.catalog_only else []),
            *(["--memcard-only"] if args.memcard_only else []),
            *(["--lifecycle-only"] if args.lifecycle_only else []),
            *(["--stack-queue-only"] if args.stack_queue_only else []),
            *(["--map-only"] if args.map_only else []),
            *(["--set-only"] if args.set_only else []),
            *(["--identity-hashing-only"] if args.identity_hashing_only else []),
            *(["--math-only"] if args.math_only else []),
            *(["--random-only"] if args.random_only else []),
            *(["--generic-contracts-only"] if args.generic_contracts_only else []),
            *(["--generic-structs-only"] if args.generic_structs_only else []),
            *(["--list-cursor-only"] if args.list_cursor_only else []),
            *(["--linked-only"] if args.linked_only else []),
        ],
        cwd=runtime,
        check=True,
    )
