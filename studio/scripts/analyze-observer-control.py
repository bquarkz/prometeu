#!/usr/bin/env python3
"""Validate one immutable observer-control directory; failed controls block the matrix."""

import argparse
import collections
import csv
import hashlib
import importlib.util
import json
from PIL import Image
from pathlib import Path


def rows(path, delimiter):
    with path.open(newline="") as stream:
        return list(csv.DictReader(stream, delimiter=delimiter))


def pixel_distance(a, b):
    if a.size != b.size:
        raise ValueError('Calibration/frame dimensions differ')
    return sum(abs(x-y) for pa,pb in zip(a.convert('RGB').getdata(), b.convert('RGB').getdata()) for x,y in zip(pa,pb))


def focus_failures(control, cell, abort):
    """The first reached slot may latch loss; all remaining slots stay aborted."""
    failures = []
    reason = control.split('-')[0] + '_focus_lost'
    stopped = int(abort.get('atNs', '0'))
    prefix = [r for r in cell if int(r['input']) <= 10]
    tail = sorted((r for r in cell if int(r['input']) > 10), key=lambda r: int(r['input']))
    if abort.get('reason') != reason or stopped <= 0:
        failures.append('owned abort reason and positive latch time')
    if not any(int(r['keyDispatch']) for r in prefix) or any(
            r['outcome'] == 'focus_lost' or r['outcome'].startswith('aborted_') for r in prefix):
        failures.append('focus control reaches injection after input10')
    if len(tail) != 89 or any(int(r['keyDispatch']) or int(r['accepted']) for r in tail):
        failures.append('89 undispatched/unaccepted remainder slots')
    # Loss can arrive between slots (all aborted), or while checking the next
    # slot (one focus_lost followed by aborted). Neither representation is loss.
    if tail and (tail[0]['outcome'] not in ('focus_lost', 'aborted_' + reason)
                 or any(r['outcome'] != 'aborted_' + reason for r in tail[1:])):
        failures.append('first loss slot and owned aborted remainder')
    if any(int(r['keyDispatch']) >= stopped for r in cell if int(r['keyDispatch'])):
        failures.append('zero keys at or after focus latch')
    return failures


def analyze(root):
    process = json.loads((root / "process.json").read_text())
    control = process["control"]
    session = root / "sessions/observer/pbs"
    required = [root / "cell.csv", session / "captures.tsv", session / "attempt-schedule.tsv"]
    missing = [str(p) for p in required if not p.exists()]
    if missing:
        return {'control': control, 'passed': False, 'failures': ['setup/incomplete output: ' + ', '.join(missing)],
                'slots': len(rows(root / 'cell.csv', ',')) if (root / 'cell.csv').exists() else 0,
                'plannedSlots': 100, 'outcomes': {'setup_incomplete': 1}, 'captures': 0, 'dispatched': 0,
                'positiveCaptures': 0, 'maxNativeMs': None,
                'inputs': {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in root.rglob('*')
                           if p.is_file() and 'corpus' not in p.relative_to(root).parts}}
    cell = rows(root / "cell.csv", ",")
    captures = rows(session / "captures.tsv", "\t")
    schedule = rows(session / "attempt-schedule.tsv", "\t")
    audit = rows(session / "positive-audit.tsv", "\t") if (session / "positive-audit.tsv").exists() else []
    failures = []
    spec = importlib.util.spec_from_file_location('raw_observer', Path(__file__).with_name('analyze-observer-session.py'))
    raw = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(raw)
    try:
        raw.analyze(root, True)
    except ValueError as error:
        failures.append('raw structure: ' + str(error))


    def check(value, description):
        if not value:
            failures.append(description)

    check(len(cell) == 100 and {int(r["input"]) for r in cell} == set(range(100)), "100 unique planned slots")
    check(len({r["actionId"] for r in cell}) == 100, "unique action IDs")
    ids = {r["actionId"] for r in cell}
    check(all(r["actionId"] in ids for r in captures + schedule), "capture ownership")
    check(all(int(c["end"]) >= int(c["start"]) for c in captures), "native intervals")
    check(all(int(r["keyDispatch"]) == 0 for r in cell if r["outcome"].startswith("aborted")), "no aborted dispatch")
    if control in ("stage-focus", "editor-focus"):
        check(process["returncode"] == 1, "expected abort exit1")
        abort = dict(line.split('=', 1) for line in (session / 'abort.txt').read_text().splitlines())
        failures.extend(focus_failures(control, cell, abort))
    else:
        check(process["returncode"] == 0, "process exit0")
        check(len(captures) == 300, "three native attempts per slot")
        if control == "negative":
            check(all(c["matched"] == "false" for c in captures), "stable image has zero positives")
            check(all(int(r["keyDispatch"]) == int(r["accepted"]) == 0 for r in cell), "idle has no edits")
        if control in ("positive", "delay", "omission"):
            sent = [r for r in cell if int(r["keyDispatch"])]
            check(bool(sent), "at least one known change")
            baselines = rows(session / 'control-baseline.tsv', '\t')
            before = {r['actionId']: r for r in baselines}
            check(len(before) == len(baselines), 'unique baseline capture per action')
            check(all(r['actionId'] in before and before[r['actionId']]['matched'] == 'false'
                      and int(before[r['actionId']]['end']) <= int(r['keyDispatch']) for r in sent),
                  'native negative frame before each controlled edit')
            positives = [Image.open(p).convert('RGB') for p in (session/'edit-bank-100').glob('positive-*.png')]
            negatives = [Image.open(p).convert('RGB') for p in (session/'edit-bank-100').glob('negative-*.png')]
            check(bool(positives) and bool(negatives), 'native known-state reference images available')
            for row in sent:
                baseline = before.get(row['actionId'])
                if baseline is None: continue
                lower = int(baseline['start'])
                upper = None
                for frame in [r for r in captures if r['actionId'] == row['actionId']]:
                    path = session/'control-frames'/('frame-%03d-%s.png' % (int(row['input']),frame['attempt']))
                    picture = Image.open(path).convert('RGB')
                    p = min(pixel_distance(picture, reference) for reference in positives)
                    n = min(pixel_distance(picture, reference) for reference in negatives)
                    truth = p <= int(frame['contrast']) // 4 and p < n
                    check(truth == (frame['matched'] == 'true') and p == int(frame['positiveDistance'])
                          and n == int(frame['negativeDistance']), 'independent pixel replay agrees with native classifier')
                    if upper is None:
                        if truth: upper = int(frame['end'])
                        else: lower = int(frame['start'])
                check(lower == int(row['negativeStart']) and (upper or 0) == int(row['paint'])
                      and (upper is None or lower <= upper),
                      'fixed visual bounds/censoring reconstruct native frames')
                known_positive = upper
                for frame in [r for r in audit if r['actionId'] == row['actionId']]:
                    picture = Image.open(session/'control-frames'/('audit-%03d-%s.png' % (int(row['input']),frame['attempt']))).convert('RGB')
                    p = min(pixel_distance(picture, reference) for reference in positives)
                    n = min(pixel_distance(picture, reference) for reference in negatives)
                    truth = p <= int(frame['contrast']) // 4 and p < n
                    check(truth == (frame['matched'] == 'true') and p == int(frame['positiveDistance'])
                          and n == int(frame['negativeDistance']), 'independent audit pixel replay')
                    check(int(frame['end']) >= int(frame['start']) >= int(frame['queued']) >= int(frame['deadline']),
                          'audit timing brackets')
                    if truth and known_positive is None: known_positive = int(frame['end'])
                check(known_positive is not None and int(row['accepted']) <= known_positive
                      and 0 <= known_positive-int(row['keyDispatch']) <= 3_000_000_000,
                      'known change observed by fixed probe or separate qualification audit within3s')
                baseline_image = Image.open(session/'control-frames'/('baseline-%03d.png' % int(row['input']))).convert('RGB')
                check(min(pixel_distance(baseline_image, reference) for reference in negatives)
                      < min(pixel_distance(baseline_image, reference) for reference in positives), 'known pre-edit native image is negative')
            check(all(int(r['ack']) > 0 and r['ackOutcome'] in ('exact', 'coalesced') for r in sent), 'durable ACK for controlled edits')
            check(all(int(r["accepted"]) > 0 for r in sent), "known edits accepted")
            check(all(r["correctness"] == "ok" for r in cell), "exact cumulative text")
        if control == "omission":
            omitted = [r for r in cell if r["outcome"] == "intentional_omission"]
            check([int(r["input"]) for r in omitted] == [10, 30, 50, 70, 90], "five known omissions")
            check(all(int(r["keyDispatch"]) == int(r["accepted"]) == int(r['ack']) == 0 for r in omitted), "omissions not dispatched/ACKed")
        if control == "delay":
            injected = [r for r in schedule if int(r["injectedStart"])]
            check(len(injected) == 5, "five injected delays")
            delayed_ids = {r['actionId'] for r in injected}
            check(all(int(r['paint']) - max(int(r['keyDispatch']), int(r['negativeStart'])) >= 200_000_000
                      for r in cell if r['actionId'] in delayed_ids and int(r['keyDispatch'])),
                  'injected probe delay widens visual uncertainty by at least 200ms')
            check(all(200_000_000 <= int(r["injectedEnd"]) - int(r["injectedStart"]) <= 250_000_000
                      and int(r["nativeStart"]) >= int(r["queued"]) >= int(r["injectedEnd"]) for r in injected), "delay isolated from native time")
    return {"control": control, "passed": not failures, "failures": failures, "slots": len(cell),
            "outcomes": dict(collections.Counter(r["outcome"] for r in cell)), "captures": len(captures),
            "dispatched": sum(bool(int(r["keyDispatch"])) for r in cell),
            "positiveCaptures": sum(c["matched"] == "true" for c in captures),
            "maxNativeMs": max(((int(c["end"]) - int(c["start"])) / 1e6 for c in captures), default=None),
            "inputs": {str(p): hashlib.sha256(p.read_bytes()).hexdigest()
                       for p in [root / "cell.csv", root / "process.json", session / "captures.tsv", session / "attempt-schedule.tsv", session / "control-baseline.tsv", session / "abort.txt", session / "observer-freeze.txt", session / "host.txt"] + ([session / "positive-audit.tsv"] if (session / "positive-audit.tsv").exists() else []) + list((session/'control-frames').glob('*.png')) + list((session/'edit-bank-100').glob('*.png'))}}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    result = analyze(parser.parse_args().root)
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if result["passed"] else 1)
