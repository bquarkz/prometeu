"""Build the per-run quality report from available coverage reports."""

import html
import json
from pathlib import Path
import urllib.parse
import xml.etree.ElementTree as ET


def generate(run, studio, manifest):
    del studio  # Kept for callers that pass the selected Studio checkout.
    esc = html.escape

    def link(path, label):
        return f'<a href="{esc(urllib.parse.quote(path, safe="/"), quote=True)}">{esc(label)}</a>'

    def runtime_counts():
        data = json.loads((run / "runtime-coverage/summary.json").read_text())
        lines = data["data"][0]["totals"]["lines"]
        return int(lines["covered"]), int(lines["count"])

    def studio_counts():
        root = ET.parse(run / "studio-unit-jacoco.xml").getroot()
        lines = root.find("counter[@type='LINE']")
        covered = int(lines.attrib["covered"])
        return covered, covered + int(lines.attrib["missed"])

    body = [
        '<!doctype html><html lang="en"><meta charset="utf-8"><title>Quality report</title>',
        "<style>body{font:16px system-ui;max-width:1100px;margin:2em auto;padding:0 1em}table{border-collapse:collapse}td,th{padding:.35em .8em;border:1px solid #aaa;text-align:left}</style>",
        f"<h1>Unit line coverage</h1><p>Run {esc(run.name)} · {link('manifest.json', 'Manifest')}</p>",
        "<table><tr><th>Product</th><th>Covered / executable</th><th>Coverage</th><th>Report</th></tr>",
    ]
    for name, counts, target in (
        ("Runtime", runtime_counts, "runtime-coverage/html/index.html"),
        ("Studio", studio_counts, "studio-coverage/index.html"),
    ):
        try:
            covered, total = counts()
            if covered < 0 or total < covered:
                raise ValueError("invalid line counts")
            percentage = f"{covered * 100 / total:.2f}%" if total else "N/A"
            count_text = f"{covered} / {total}"
        except (
            OSError,
            ValueError,
            KeyError,
            IndexError,
            TypeError,
            AttributeError,
            ET.ParseError,
        ):
            count_text, percentage = "Unavailable", "N/A"
        report_link = link(target, "HTML") if (run / target).is_file() else "Unavailable"
        body.append(
            f"<tr><td>{name}</td><td>{count_text}</td><td>{percentage}</td><td>{report_link}</td></tr>"
        )
    body.append("</table><h2>Integration and verification invocations</h2><ul>")
    for step in manifest.get("steps", []):
        evidence = step.get("junit", step.get("rust", {}))
        body.append(
            f"<li>{link(Path(step['log']).name, step['name'])}: {esc(step['status'])} {esc(json.dumps(evidence, ensure_ascii=False))}</li>"
        )
    body.append("</ul></html>")
    (run / "index.html").write_text("\n".join(body), encoding="utf-8")
