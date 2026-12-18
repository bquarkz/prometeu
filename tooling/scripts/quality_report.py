"""Build the per-run quality report from frozen unit coverage evidence."""

import html
import json
from fractions import Fraction
from pathlib import Path
import urllib.parse
import xml.etree.ElementTree as ET

RUNTIME = {
    "vm/core": 18,
    "bytecode": 8,
    "asset/bank": 8,
    "system/fs": 7,
    "system/runtime": 6,
    "system/os": 5,
    "firmware": 4,
    "hal/core": 5,
    "drivers/core": 5,
    "host-dependent": 3,
    "system/core": 2,
    "system/programs": 1,
    "host/headless": 1,
    "tooling": 1,
    "dev/test-support": 1,
}
STUDIO = {
    "Compiler": 11,
    "Packer and asset contracts": 6,
    "Studio core and API": 4,
    "JavaFX": 2,
    "Other Studio": 2,
}


def studio_group(module):
    parts = module.split("/")
    if parts[0] == "prometeu-compiler":
        return "Compiler"
    if parts[0] in ("prometeu-packer", "prometeu-asset-contracts"):
        return "Packer and asset contracts"
    if parts[0] in ("prometeu-studio-core", "prometeu-studio-api"):
        return "Studio core and API"
    if parts[0] == "prometeu-studio-ui-javafx":
        return "JavaFX"
    return "Other Studio"


def studio_counts(studio, xml):
    sources = {}
    for path in studio.glob("**/src/main/java/**/*.java"):
        relative = path.relative_to(studio).as_posix()
        module, source = relative.split("/src/main/java/", 1)
        sources.setdefault(source, []).append(module)
    root = ET.parse(xml).getroot()
    groups = {name: [0, 0] for name in STUDIO}
    modules = {}
    module_sources = {}
    for package in root.findall("package"):
        for source in package.findall("sourcefile"):
            name = package.attrib["name"] + "/" + source.attrib["name"]
            owners = sources.get(name, [])
            if len(owners) != 1:
                raise ValueError(f"Ambiguous or missing Studio source {name}: {owners}")
            counter = source.find("counter[@type='LINE']")
            if counter is None:
                continue
            covered, missed = int(counter.attrib["covered"]), int(counter.attrib["missed"])
            module = owners[0]
            module_sources.setdefault(module, []).append(
                (
                    name,
                    package.attrib["name"].replace("/", ".")
                    + "/"
                    + source.attrib["name"]
                    + ".html",
                )
            )
            item = modules.setdefault(module, [0, 0])
            group = groups[studio_group(module)]
            for totals in (item, group):
                totals[0] += covered
                totals[1] += missed
    total = root.find("counter[@type='LINE']")
    if total is None or [sum(v[i] for v in groups.values()) for i in range(2)] != [
        int(total.attrib["covered"]),
        int(total.attrib["missed"]),
    ]:
        raise ValueError("Studio module line counts do not reconcile with consolidated JaCoCo")
    return groups, modules, module_sources


def score(rows):
    result = Fraction()
    for name, weight, covered, total in rows:
        if total <= 0 or covered < 0 or covered > total:
            raise ValueError(f"Invalid line counts for {name}: {covered}/{total}")
        result += Fraction(weight * covered, total)
    return result


def generate(run, studio, manifest):
    audit = json.loads((run / "runtime-domain-audit.json").read_text())["domains"]
    if set(audit) != set(RUNTIME):
        raise ValueError("Runtime domains differ from fixed report weights")
    groups, modules, module_sources = studio_counts(studio, run / "studio-unit-jacoco.xml")
    rows = [
        ("Runtime: " + n, w, audit[n]["lines_covered"], audit[n]["lines_count"])
        for n, w in RUNTIME.items()
    ]
    rows += [("Studio: " + n, w, groups[n][0], sum(groups[n])) for n, w in STUDIO.items()]
    total = score(rows)
    esc = html.escape

    def link(path, label):
        return f'<a href="{esc(urllib.parse.quote(path, safe="/"), quote=True)}">{esc(label)}</a>'

    body = [
        '<!doctype html><html lang="en"><meta charset="utf-8"><title>Quality report</title>',
        "<style>body{font:16px system-ui;max-width:1100px;margin:2em auto;padding:0 1em}table{border-collapse:collapse}td,th{padding:.35em .8em;border:1px solid #aaa;text-align:left}details{margin:.5em 0}</style>",
        f"<h1>Unit coverage weighted by impact: {float(total):.2f} / 100</h1>",
        f"<p>Run {esc(run.name)} · {link('manifest.json', 'Manifest')} · {link('runtime-coverage/html/index.html', 'Runtime coverage')} · {link('studio-coverage/index.html', 'Studio coverage')}</p>",
        "<p>Informational score: weight × covered lines / executable lines. Integration has no weight.</p>",
        "<table><tr><th>Area</th><th>Weight</th><th>Covered / executable</th><th>Coverage</th><th>Contribution</th></tr>",
    ]
    for name, weight, covered, count in rows:
        body.append(
            f"<tr><td>{esc(name)}</td><td>{weight}</td><td>{covered} / {count}</td><td>{covered * 100 / count:.2f}%</td><td>{weight * covered / count:.2f}</td></tr>"
        )
    body.append("</table>")
    for label, subset in [("Runtime", rows[: len(RUNTIME)]), ("Studio", rows[len(RUNTIME) :])]:
        body.append(f"<p>{label} subtotal: {float(score(subset)):.2f}</p>")
    body.append("<h2>Runtime domains</h2>")
    llvm_files = {}
    for path in (run / "runtime-coverage/html/coverage").rglob("*.rs.html"):
        parts = path.as_posix().split("/crates/", 1)
        if len(parts) == 2:
            llvm_files.setdefault("crates/" + parts[1][:-5], []).append(
                path.relative_to(run).as_posix()
            )
    for name in RUNTIME:
        body.append(f"<details><summary>{esc(name)}</summary><ul>")
        for source in audit[name]["files"]:
            matches = llvm_files.get(source, [])
            if len(matches) != 1:
                raise ValueError(f"Missing or ambiguous LLVM HTML for {source}")
            body.append(f"<li>{link(matches[0], source)}</li>")
        body.append("</ul></details>")
    body.append("<h2>Studio modules</h2><ul>")
    for name, (covered, missed) in sorted(modules.items()):
        body.append(
            f"<li><details><summary>{esc(name)} ({esc(studio_group(name))}): {covered} / {covered + missed}</summary><ul>"
        )
        for source, target in module_sources[name]:
            if not (run / "studio-coverage" / target).is_file():
                raise ValueError(f"Missing JaCoCo HTML for {source}")
            body.append(f"<li>{link('studio-coverage/' + target, source)}</li>")
        body.append("</ul></details></li>")
    body.append("</ul><h2>Integration and verification invocations</h2><ul>")
    for step in manifest["steps"]:
        evidence = step.get("junit", step.get("rust", {}))
        body.append(
            f"<li>{link(Path(step['log']).name, step['name'])}: {esc(step['status'])} {esc(json.dumps(evidence, ensure_ascii=False))}</li>"
        )
    body.append("</ul></html>")
    (run / "index.html").write_text("\n".join(body), encoding="utf-8")
