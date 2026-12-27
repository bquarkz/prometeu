"""Build the per-run quality report from available coverage reports."""

import html
import json
from pathlib import Path
import sys
import urllib.parse
import xml.etree.ElementTree as ET


def coverage_counts(run):
    def runtime():
        data = json.loads((run / "runtime-coverage/summary.json").read_text())
        lines = data["data"][0]["totals"]["lines"]
        return int(lines["covered"]), int(lines["count"])

    def studio():
        root = ET.parse(run / "studio-unit-jacoco.xml").getroot()
        lines = root.find("counter[@type='LINE']")
        covered = int(lines.attrib["covered"])
        return covered, covered + int(lines.attrib["missed"])

    result = {}
    for name, read in (("Runtime", runtime), ("Studio", studio)):
        try:
            covered, total = read()
            if covered < 0 or total < covered:
                raise ValueError("invalid line counts")
            result[name] = (covered, total)
        except (
            OSError,
            ValueError,
            KeyError,
            IndexError,
            TypeError,
            AttributeError,
            ET.ParseError,
        ):
            result[name] = None
    return result


def overall_coverage(counts):
    if any(counts.get(name) is None or counts[name][1] == 0 for name in ("Runtime", "Studio")):
        return None
    covered = sum(counts[name][0] for name in ("Runtime", "Studio"))
    total = sum(counts[name][1] for name in ("Runtime", "Studio"))
    return (covered, total) if total else None


def generate(run, studio, manifest):
    del studio  # Kept for callers that pass the selected Studio checkout.
    esc = html.escape
    counts = coverage_counts(run)

    def link(path, label):
        return f'<a href="{esc(urllib.parse.quote(path, safe="/"), quote=True)}">{esc(label)}</a>'

    body = [
        '<!doctype html><html lang="en"><meta charset="utf-8"><title>Quality report</title>',
        "<style>body{font:16px system-ui;max-width:1100px;margin:2em auto;padding:0 1em}table{border-collapse:collapse}td,th{padding:.35em .8em;border:1px solid #aaa;text-align:left}</style>",
        f"<h1>Quality report</h1><p>Status: {esc(manifest.get('status', 'UNKNOWN'))} · Run {esc(run.name)} · {link('manifest.json', 'Manifest')}</p><h2>Unit line coverage</h2>",
        "<table><tr><th>Product</th><th>Covered / executable</th><th>Coverage</th><th>Report</th></tr>",
    ]
    for name, target in (
        ("Runtime", "runtime-coverage/html/index.html"),
        ("Studio", "studio-coverage/index.html"),
    ):
        if counts[name] is not None:
            covered, total = counts[name]
            percentage = f"{covered * 100 / total:.2f}%" if total else "N/A"
            count_text = f"{covered} / {total}"
        else:
            count_text, percentage = "Unavailable", "N/A"
        report_link = link(target, "HTML") if (run / target).is_file() else "Unavailable"
        body.append(
            f"<tr><td>{name}</td><td>{count_text}</td><td>{percentage}</td><td>{report_link}</td></tr>"
        )
    overall = overall_coverage(counts)
    if overall is None:
        body.append("<tr><td>Overall</td><td>Unavailable</td><td>N/A</td><td>—</td></tr>")
    else:
        covered, total = overall
        body.append(
            f"<tr><td>Overall</td><td>{covered} / {total}</td><td>{covered * 100 / total:.2f}%</td><td>—</td></tr>"
        )
    body.append(
        "</table><p>Overall coverage combines covered and executable lines from Runtime and Studio unit reports; it does not measure other project files or integration-test coverage.</p><h2>Integration and verification invocations</h2><ul>"
    )
    for step in manifest.get("steps", []):
        evidence = step.get("junit", step.get("rust", {}))
        body.append(
            f"<li>{link(Path(step['log']).name, step['name'])}: {esc(step['status'])} {esc(json.dumps(evidence, ensure_ascii=False))}</li>"
        )
    body.append("</ul></html>")
    (run / "index.html").write_text("\n".join(body), encoding="utf-8")


def latest_verify(reports):
    """Find the most recently completed real verify, including failures."""
    candidates = []
    for path in reports.glob("*/manifest.json"):
        try:
            manifest = json.loads(path.read_text(encoding="utf-8"))
            if (
                manifest.get("target") == "verify"
                and manifest.get("status") in ("PASSED", "FAILED")
                and manifest.get("dryRun") is False
            ):
                candidates.append((path.stat().st_mtime_ns, str(path), manifest))
        except (OSError, ValueError, TypeError, AttributeError):
            continue
    if not candidates:
        return None
    _, path, manifest = max(candidates, key=lambda item: (item[0], item[1]))
    return Path(path), manifest


def main():
    from configuration import Configuration, Failure

    try:
        config = Configuration()
        latest = latest_verify(config.reports)
        if latest is None:
            raise Failure(f"No completed verify found in {config.reports}")
        path, manifest = latest
        generate(path.parent, config.studio, manifest)
        print(f"VERIFY: {manifest['status']}")
        print(f"HTML report: {path.parent / 'index.html'}")
        print(f"Manifest: {path}")
    except (Failure, OSError, ValueError, KeyError) as error:
        print(f"Could not generate quality report: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
