#!/usr/bin/env python3
"""Paired protocol-level timing of optimized Java and Rust corpus PBX."""
import argparse
import hashlib
import importlib.util
import json
import platform
from pathlib import Path
import random
import shutil
import statistics
import subprocess
import time

spec = importlib.util.spec_from_file_location('corpus', Path(__file__).with_name('run.py'))
corpus = importlib.util.module_from_spec(spec)
spec.loader.exec_module(corpus)


def measure(runtime, cartridge, work, warmup, samples, frames, capture=False):
    work.mkdir(parents=True)
    session = corpus.Session(runtime, work)
    observations = []
    try:
        hello = session.event()
        assert hello['type'] == 'hello' and hello['protocolVersion']['major'] == 2
        required = ['boot', 'advance', 'get_state', 'get_fault', 'shutdown']
        if capture:
            required.append('capture')
        session.call('initialize', {'protocolVersion': {'major': 2, 'minor': 0}, 'requiredCapabilities': required})
        session.call('boot', {'path': str(cartridge)})
        for i in range(warmup + samples):
            start = time.monotonic_ns()
            result = session.call('advance', {'frames': frames})
            elapsed = time.monotonic_ns() - start
            if result.get('stop') != 'completed' or result.get('completed') != frames:
                raise RuntimeError(f'Incomplete execution: {result}')
            observations.append({'warmup': i < warmup, 'elapsedNs': elapsed, 'frames': frames})
        fault = session.call('get_fault')
        state = session.call('get_state')
        fault_value = fault.get('fault') if isinstance(fault, dict) and 'fault' in fault else fault
        if fault_value is not None:
            raise RuntimeError(f'Fault: {fault}')
        frame = session.call('capture') if capture else None
        if frame is not None:
            frame['dataSha256'] = hashlib.sha256(frame.pop('data').encode()).hexdigest()
        return {'capture': frame, 'samples': observations, 'state': {k: v for k, v in state.items() if k != 'pc'},
                'medianBatchNs': statistics.median(x['elapsedNs'] for x in observations if not x['warmup'])}
    finally:
        session.close()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for option in ('corpus-output', 'rust-emitter', 'runtime-headless', 'output'):
        p.add_argument('--' + option, type=Path, required=True)
    p.add_argument('--case', required=True)
    p.add_argument('--origin', choices=['checkout', 'installed'], default='checkout')
    p.add_argument('--warmup', type=int, default=2)
    p.add_argument('--samples', type=int, default=10)
    p.add_argument('--frames', type=int, default=60)
    p.add_argument('--seed', type=int, default=1234)
    a = p.parse_args()
    if a.warmup < 0 or a.samples < 1 or a.frames < 1:
        p.error('warmup must be nonnegative, samples and frames positive')
    root, emitter, runtime = (x.resolve(strict=True) for x in (a.corpus_output, a.rust_emitter, a.runtime_headless))
    output = a.output.resolve()
    if output.exists() or output == root or root in output.parents:
        p.error('output must be a new directory outside corpus evidence')
    summary = json.loads((root / 'summary.json').read_text())
    if not summary.get('passed') or summary.get('executionCount') != 108:
        p.error('a complete passing 108-execution corpus is required')
    if not any(e['origin'] == a.origin and e['caseId'] == a.case and e['variant'] == 'optimized' for e in summary['execution']):
        p.error('case is not an optimized execution in the corpus summary')
    artifacts = root / 'artifacts' / a.origin / a.case / 'optimized'
    java = (artifacts / 'program.pbx').resolve(strict=True)
    envelope = (artifacts / 'irbackend.pb').resolve(strict=True)
    manifest = (artifacts / 'manifest.json').resolve(strict=True)
    output.mkdir(parents=True)
    for name in ('java', 'rust'):
        cart = output / name
        cart.mkdir()
        shutil.copyfile(manifest, cart / 'manifest.json')
    shutil.copyfile(java, output / 'java/program.pbx')
    subprocess.run([str(emitter), str(envelope), str(output / 'rust/program.pbx')], check=True, timeout=120)
    order = ['java', 'rust']
    random.Random(a.seed).shuffle(order)
    observations = {name: measure(runtime, output / name, output / (name + '-execution'), a.warmup, a.samples, a.frames) for name in order}
    if observations['java']['state'] != observations['rust']['state']:
        raise RuntimeError('Runtime states differ; timing is not comparable')
    corpus.write(output / 'report.json', {'case': a.case, 'origin': a.origin, 'order': order,
        'platform': platform.platform(), 'corpusSummarySha256': corpus.sha(root / 'summary.json'),
        'runtimeSha256': corpus.sha(runtime), 'emitterSha256': corpus.sha(emitter),
        'envelopeSha256': corpus.sha(envelope), 'manifestSha256': corpus.sha(manifest),
        'javaPbxSha256': corpus.sha(java), 'rustPbxSha256': corpus.sha(output / 'rust/program.pbx'),
        'scriptSha256': corpus.sha(__file__), 'results': observations})
    print(json.dumps({k: v['medianBatchNs'] for k, v in observations.items()}, indent=2))


if __name__ == '__main__':
    main()
