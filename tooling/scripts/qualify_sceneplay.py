#!/usr/bin/env python3
"""Qualify generated native ScenePlay for one exact installed bundle.

Runs one focused installed-process test; publishes only into the supplied Studio
build output. Capacity qualification
must already exist for the same three executable hashes.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

from qualify import identities, sha, prepare_resources

ABI = 'scene-arena-v1-generated-link'
TEST_CLASS = 'p.studio.app.runtime.SceneAbiQualificationTest'
TEST_METHOD = 'qualifiesAuthoredNativeSceneOnSelectedRuntime'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--studio', required=True, type=Path)
    parser.add_argument('--runtime', required=True, type=Path)
    parser.add_argument('--resources', type=Path)
    args = parser.parse_args()
    studio = args.studio.resolve(strict=True)
    runtime = args.runtime.resolve(strict=True)
    resources = prepare_resources(studio, args.resources)
    catalog_path = resources / 'asset-capacity/catalog.json'
    original = catalog_path.read_bytes()
    catalog = json.loads(original)
    if catalog['schemaVersion'] not in (1, 2):
        raise ValueError('Unsupported catalog schema')
    executables = identities(runtime)
    matches = [b for b in catalog['profiles'] if b['executables'] == executables]
    if len(matches) != 1:
        raise ValueError('Exactly one capacity-qualified bundle is required')
    bundle = matches[0]
    for item in bundle['profile']['evidence']:
        if sha((resources / item['evidencePath']).read_bytes()) != item['evidenceSha256']:
            raise ValueError('Capacity evidence integrity mismatch')
    if not {'glyph', 'scene', 'sound'}.issubset(bundle['profile']['limits']):
        raise ValueError('Capacity qualification must cover glyph, scene and sound')
    existing = bundle.get('nativeSceneAbi')
    if existing is not None:
        evidence = (resources / existing['evidencePath']).read_bytes()
        record = json.loads(evidence)
        if (existing['version'] != ABI or sha(evidence) != existing['evidenceSha256']
                or record.get('abi') != ABI or record.get('executables') != executables
                or record.get('capacityProfileId') != bundle['profile']['profileId']):
            raise ValueError('Existing Scene ABI evidence is invalid')
        print(f"Scene ABI already qualified: {bundle['profile']['profileId']}")
        return
    evidence_root = resources / 'asset-capacity/evidence'
    bundle_id = sha(json.dumps(executables, sort_keys=True, separators=(',', ':')).encode())
    result_path = evidence_root / f'scene-arena-{bundle_id}.json'
    pbx_path = evidence_root / f'scene-arena-{bundle_id}.pbx'
    junit_path = evidence_root / f'scene-arena-{bundle_id}.xml'
    manifest_path = evidence_root / f'scene-arena-{bundle_id}-manifest.json'
    if any(p.exists() for p in (result_path, pbx_path, junit_path, manifest_path)):
        raise ValueError('Scene evidence already exists; preserve it')
    with tempfile.TemporaryDirectory(prefix='scene-abi-') as tmpdir:
        tmp = Path(tmpdir)
        env = os.environ.copy()
        env['PROMETEU_SCENE_ABI_EVIDENCE'] = str(tmp / 'captured')
        junit_file = studio / f'prometeu-app/build/test-results/sceneAbiQualificationTest/TEST-{TEST_CLASS}.xml'
        junit_file.unlink(missing_ok=True)
        subprocess.run([str(studio / 'gradlew'), ':prometeu-app:sceneAbiQualificationTest',
            '--tests', f'{TEST_CLASS}.{TEST_METHOD}', f'-PstudioRuntimeInstall={runtime}',
            f'-PstudioQualificationResources={resources}',
            '--no-daemon', '--console=plain', '--rerun-tasks'], cwd=studio, env=env, check=True)
        junit = junit_file.read_bytes()
        suite = ET.fromstring(junit)
        if (suite.get('tests') != '1' or any(int(suite.get(k, '0')) for k in ('failures', 'errors', 'skipped'))
                or not any(c.get('name', '').startswith(TEST_METHOD + '(') for c in suite.findall('testcase'))):
            raise ValueError('ScenePlay integration test did not pass exactly once')
        pbx = (tmp / 'captured/program.pbx').read_bytes()
        manifest = (tmp / 'captured/manifest.json').read_bytes()
        if (not all(symbol in pbx for symbol in (b'scene_arena', b'loading_epoch', b'renderer_create', b'paint'))
                or not {'scene', 'composer'}.issubset(json.loads(manifest)['capabilities'])):
            raise ValueError('Generated native ScenePlay was not exercised')
        if identities(runtime) != executables:
            raise ValueError('Runtime changed during test')
        if catalog_path.read_bytes() != original:
            raise ValueError('Catalog changed during test; do not overwrite')
        record = {'schemaVersion': 1, 'abi': ABI, 'executables': executables,
            'capacityProfileId': bundle['profile']['profileId'],
            'test': f'{TEST_CLASS}.{TEST_METHOD}', 'junitSha256': sha(junit),
            'programSha256': sha(pbx), 'manifestSha256': sha(manifest),
            'scope': 'authored ScenePlay linkage and visible sprite on the exact capacity-qualified runtime'}
        data = (json.dumps(record, indent=2) + '\n').encode()
        bundle['nativeSceneAbi'] = {'version': ABI,
            'evidencePath': f'asset-capacity/evidence/{result_path.name}', 'evidenceSha256': sha(data)}
        final_catalog = (json.dumps(catalog, indent=2) + '\n').encode()
        created = []
        staged = None
        try:
            for path, content in ((result_path, data), (pbx_path, pbx), (junit_path, junit), (manifest_path, manifest)):
                with path.open('xb') as output:
                    created.append(path)
                    output.write(content)
            with tempfile.NamedTemporaryFile(dir=catalog_path.parent, prefix='.scene-catalog-', delete=False) as output:
                staged = Path(output.name)
                output.write(final_catalog)
            if identities(runtime) != executables or catalog_path.read_bytes() != original:
                raise ValueError('Runtime or catalog changed before publication')
            staged.replace(catalog_path)
            staged = None
        except BaseException:
            for path in created:
                path.unlink(missing_ok=True)
            if staged is not None:
                staged.unlink(missing_ok=True)
            raise
        print(f'Qualified {ABI} for {bundle["profile"]["profileId"]}')



if __name__ == '__main__':
    main()
