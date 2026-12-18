#!/usr/bin/env python3
"""Compile the experimental PBS with the existing integration-test compiler harness."""

from pathlib import Path
import os, struct, subprocess, sys

root = Path(__file__).resolve().parents[2]
studio = root / "studio"
modules = sorted(studio.glob("**/build/classes/java/main"))
resources = sorted(studio.glob("**/build/resources/main"))
test_classes = studio / "prometeu-architecture-tests/build/classes/java/test"
libs = studio / "prometeu-app/build/install/prometeu-app/lib/*"
cache = Path.home() / ".gradle/caches/modules-2/files-2.1"
junit = sorted(
    p
    for group in (
        "org.junit.jupiter/junit-jupiter-api",
        "org.junit.platform/junit-platform-commons",
        "org.opentest4j/opentest4j",
        "org.apiguardian/apiguardian-api",
    )
    for p in (cache / group).glob("**/*.jar")
    if not p.name.endswith(("-sources.jar", "-javadoc.jar"))
)
classpath = ":".join(str(p) for p in [test_classes, *modules, *resources, *junit, libs])
out = Path(sys.argv[1]).resolve()
out.mkdir(parents=True, exist_ok=True)
subprocess.run(
    [
        "javac",
        "-cp",
        classpath,
        "-d",
        str(out),
        str(Path(__file__).with_name("CompileFixture.java")),
    ],
    check=True,
)
subprocess.run(
    [
        "java",
        "-cp",
        str(out) + ":" + classpath,
        "p.studio.compiler.backend.irvm.CompileFixture",
        str(
            Path(sys.argv[2]).resolve()
            if len(sys.argv) > 2
            else root / "runtime/test-cartridges/native-residency/fixture.pbs"
        ),
        str(out),
    ],
    check=True,
)
compiler = os.environ.get("PROMETEU_RUST_BACKEND_EXECUTABLE")
if not compiler:
    raise SystemExit("Set PROMETEU_RUST_BACKEND_EXECUTABLE to the Rust compiler executable")
pbx = out / "resident.pbx"
subprocess.run(
    [
        compiler,
        "compile",
        "--input",
        str(out / "resident.pb"),
        "--output",
        str(pbx),
        "--profile",
        "core-v1",
    ],
    check=True,
)

# Replace the unique test marker in the CODE section while retaining offsets.
data = bytearray(pbx.read_bytes())
if data[:4] != b"PBX\0":
    raise ValueError("invalid PBX header")
(count,) = struct.unpack_from("<I", data, 8)
sections = [struct.unpack_from("<III", data, 32 + i * 12) for i in range(count)]
code_sections = [(offset, length) for kind, offset, length in sections if kind == 2]
if len(code_sections) != 1:
    raise ValueError("expected one CODE section")
offset, length = code_sections[0]
if offset + length > len(data):
    raise ValueError("invalid CODE section bounds")
code = data[offset : offset + length]
marker = struct.pack("<HI", 0x17, 314159)
matches = [i for i in range(len(code) - 11) if code[i : i + 6] == marker]
if len(matches) != 1 or code[matches[0] + 6 : matches[0] + 8] != b"\x43\x00":
    raise ValueError("expected exactly one test safepoint marker")
start = offset + matches[0]
data[start : start + 12] = b"\x80" + bytes(11)
pbx.write_bytes(data)
