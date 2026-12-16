#!/usr/bin/env python3
"""Time two PBXs in copies of the same complete headless cartridge directory."""
import argparse
import importlib.util
import json
from pathlib import Path
import platform
import random
import shutil

spec = importlib.util.spec_from_file_location('benchmark_runtime', Path(__file__).with_name('benchmark-runtime.py'))
bench = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bench)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for option in ('cartridge', 'java-pbx', 'rust-pbx', 'runtime-headless', 'output'):
        p.add_argument('--' + option, type=Path, required=True)
    p.add_argument('--warmup', type=int, default=2)
    p.add_argument('--samples', type=int, default=10)
    p.add_argument('--frames', type=int, default=60)
    p.add_argument('--seed', type=int, default=1234)
    a = p.parse_args()
    if a.warmup < 0 or a.samples < 1 or a.frames < 1:
        p.error('warmup must be nonnegative, samples and frames positive')
    cart, java, rust, runtime = (x.resolve(strict=True) for x in (a.cartridge, a.java_pbx, a.rust_pbx, a.runtime_headless))
    output = a.output.resolve()
    if output.exists() or output == cart or cart in output.parents:
        p.error('output must be a new directory outside the cartridge')
    output.mkdir(parents=True)
    inputs = {'java': java, 'rust': rust}
    order = list(inputs)
    random.Random(a.seed).shuffle(order)
    results = {}
    for name in order:
        target = output / name
        shutil.copytree(cart, target)
        shutil.copyfile(inputs[name], target / 'program.pbx')
        results[name] = bench.measure(runtime, target, output / (name + '-execution'), a.warmup, a.samples, a.frames, capture=True)
    if results['java']['state'] != results['rust']['state']:
        raise RuntimeError('Runtime states differ; timing is not comparable')
    if results['java']['capture'] != results['rust']['capture']:
        raise RuntimeError('Captured frames differ; timing is not comparable')
    report = {'schemaVersion': 1, 'platform': platform.platform(), 'order': order, 'seed': a.seed,
              'runtimeSha256': bench.corpus.sha(runtime), 'inputs': {n: {'path': str(f), 'sha256': bench.corpus.sha(f)} for n, f in inputs.items()},
              'cartridge': str(cart), 'cartridgeFiles': {str(f.relative_to(cart)): bench.corpus.sha(f) for f in sorted(cart.rglob('*')) if f.is_file()},
              'scriptSha256': bench.corpus.sha(__file__), 'measurementScriptSha256': bench.corpus.sha(Path(__file__).with_name('benchmark-runtime.py')),
              'results': results}
    (output / 'report.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: v['medianBatchNs'] for k, v in results.items()}, indent=2))


if __name__ == '__main__':
    main()
