"""Build the LOD HD Player v0.1.6-beta Full-ZIP release and its latest.json.

Inputs are the exact published Player v0.1.5 ZIP and the staged v0.1.6 folder
produced by stage_player_v016.py. Build and stage the engine first.
"""
import argparse
import json
import zipfile
from pathlib import Path

import build_player_v014 as previous
from build_player_v013 import CATALOG, TOOL, require, sha
from stage_player_v016 import jar_commit

BASE_SHA = 'a4a61835ca31fce75ff84e8cf19433b162e52ea8cf5fdf0aa29b86a1d6c8404a'
BASE_RELEASE = 'sc-hd-player-v0.1.5-beta'
VERSION = '0.1.6-beta'
SUMMARY = ('Recalibrated battle and field models for all nine playable characters, '
           'walk and run corrections, and custom battle weapons.')


def build(base_path, stage, output, *, scenery=False):
    version, summary, base_sha, base_release = VERSION, SUMMARY, BASE_SHA, BASE_RELEASE
    if scenery:
        version = '0.1.7-beta'
        summary = 'Optional offline field background configuration and preserved scenery preferences.'
        base_sha = '4717d10e50852bcc77e75c0659d0b27683e975d35d6741f47158bb649970ca6d'
        base_release = 'sc-hd-player-v0.1.6-beta'
    require(sha(base_path) == base_sha, f'Expected the exact published {base_release} ZIP')
    require('severed_chains_windows' not in str(output.resolve()).casefold(), 'Refusing the protected installation')
    header = json.loads((stage / 'BUILD.json').read_bytes())
    commit = previous.git('rev-parse', '--verify', f"{header['engine']}^{{commit}}")
    engine_inputs = ('src/main', 'build.gradle', 'settings.gradle', 'gradle')
    require(not previous.git('status', '--porcelain', '--', *engine_inputs), 'Commit engine inputs before packaging')
    require(not previous.git('diff', '--name-only', commit, 'HEAD', '--', *engine_inputs),
            'Stage an engine build matching the current source and build inputs')
    runtime = stage / 'runtime'
    lock_path = runtime / 'runtime-lock.json'
    lock = json.loads(lock_path.read_bytes())
    engine = lock['classpath'][0]
    jar = runtime / engine['path']
    require(engine['role'] == 'engine' and engine['path'] == f'lod-game-{commit}.jar'
            and engine['component'] == commit and sha(jar) == engine['sha256'] == header['jar_sha256']
            and sha(lock_path) == header['runtime_lock_sha256'], 'Staged engine or runtime lock differs from BUILD.json')
    require(jar_commit(jar) == commit, 'The staged jar was not built from the commit it is labelled with')
    catalog = json.loads(CATALOG.read_bytes())
    sources = {}

    def add(path, source, expected=None):
        digest = sha(source)
        require(expected is None or digest == expected, f'Wrong staged hash for {path}')
        rows[path] = dict(path=path, bytes=source.stat().st_size, kind='object', sha256=digest)
        sources[digest] = source

    with zipfile.ZipFile(base_path) as base:
        index = json.loads(base.read('distribution-index.json'))
        require(index['release'] == base_release, 'Unexpected base release')
        rows = {row['path']: row for row in index['files']}
        old_lock = json.loads(base.read(previous.object_name(rows['runtime/runtime-lock.json']['sha256'])))
        del rows['runtime/' + old_lock['classpath'][0]['path']]
        # The base index already lists the launcher files; write_release adds this release's copies.
        for name in previous.installed_front():
            del rows[name]
        add('runtime/' + jar.name, jar, engine['sha256'])
        add('runtime/runtime-lock.json', lock_path, header['runtime_lock_sha256'])
        add('runtime/Launch-HDRelease.ps1', TOOL / 'Launch-HDRelease.ps1')
        if scenery:
            # Published updaters validate the old top-level allowlist before running the new manager.
            for name in ('HD Backgrounds.cmd', 'Scenery-Configuration.ps1',
                         'scenery-seed.json', 'Scenery-Configurator.ps1'):
                add('runtime/' + name, TOOL / name)
        for entry in lock['classpath'][1:]:
            old = rows['runtime/' + entry['path']]
            require(old['sha256'] == entry['sha256'] and old['bytes'] == entry['bytes'], 'Staged dependency differs from base')
        for path, digest in catalog['assets'].items():
            row = rows.get('runtime/' + path)
            if row is None or row['sha256'] != digest:
                add('runtime/' + path, runtime / path, digest)
        for path, digest in catalog['state_files'].items():
            require(rows['state/' + path]['sha256'] == digest, f'Packaged state file changed: {path}')
        # Assets of the earlier release stay in the package; report what this catalog no longer reads.
        unused = [row for path, row in rows.items()
                  if path.startswith('runtime/assets/') and path[len('runtime/'):] not in catalog['assets']]
        print(f"UNUSED_BASE_ASSETS={len(unused)} bytes={sum(row['bytes'] for row in unused)}")
        index.update(built_commit=commit, runtime_lock_sha256=header['runtime_lock_sha256'],
                     catalog_sha256=sha(CATALOG), files=list(rows.values()))
        return previous.write_release(output, index, sources, base, version, summary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('stage', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--scenery', action='store_true', help='Build v0.1.7 from published v0.1.6 with the offline configurator')
    arguments = parser.parse_args()
    package = build(arguments.base, arguments.stage, arguments.output, scenery=arguments.scenery)
    print(f'{package} ({package.stat().st_size:,} bytes)')
