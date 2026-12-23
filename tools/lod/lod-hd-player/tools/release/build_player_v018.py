"""Build the LOD HD Player v0.1.8-beta Full-ZIP release and its latest.json.

The base is the exact published Player v0.1.7 ZIP. Only the engine and the launcher files may change: every
catalog asset, state file and dependency must already be in the base. The engine is a clean offline build of HEAD.

    python -I build_player_v018.py <Windows x64 Java 25 folder> <v0.1.7 ZIP> <new output folder>
"""
import argparse
import json
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_player_v014 as release
from build_player_v013 import CATALOG, TOOL, require, sha
from stage_player_v016 import build_jar

BASE_SHA = '4928bb94afd8919d4cb61b3bda478611156a0461933ae7b85b866bf644a28fac'
BASE_RELEASE = 'sc-hd-player-v0.1.7-beta'
VERSION = '0.1.8-beta'
SUMMARY = 'Setup accepts complete, undamaged game audio that this computer converted slightly differently.'
LAUNCHERS = ('Launch-HDRelease.ps1', 'HD Backgrounds.cmd', 'Scenery-Configuration.ps1',
             'scenery-seed.json', 'Scenery-Configurator.ps1')


def build(jdk, base_path, output, npc_packages=None):
    require(sha(base_path) == BASE_SHA, f'Expected the exact published {BASE_RELEASE} ZIP')
    require('severed_chains_windows' not in str(output.resolve()).casefold(), 'Refusing the protected installation')
    require(not release.git('status', '--porcelain'), 'Commit every change before packaging')
    commit = release.git('rev-parse', 'HEAD')
    jar = build_jar(jdk, commit)
    catalog = json.loads(CATALOG.read_bytes())
    sources = {}

    with zipfile.ZipFile(base_path) as base:
        index = json.loads(base.read('distribution-index.json'))
        require(index['release'] == BASE_RELEASE, 'Unexpected base release')
        rows = {row['path']: row for row in index['files']}

        def add(path, data):
            digest = sha(data)
            rows[path] = dict(path=path, bytes=len(data), kind='object', sha256=digest)
            sources[digest] = data

        # Built-in NPC batches are the only assets that may be newer than the base.
        npc = 'assets/npc/'
        for path in [path for path in rows if path.startswith('runtime/' + npc) and path.removeprefix('runtime/') not in catalog['assets']]:
            del rows[path]
        for prefix, files in (('runtime/', catalog['assets']), ('state/', catalog['state_files'])):
            for path, digest in files.items():
                if path.startswith(npc) and rows.get(prefix + path, {}).get('sha256') != digest:
                    require(npc_packages is not None, f'Give --npc-packages for the new asset {path}')
                    data = (npc_packages / path.removeprefix(npc)).read_bytes()
                    require(sha(data) == digest, f'NPC package differs from the catalog: {path}')
                    add(prefix + path, data)
                require(rows[prefix + path]['sha256'] == digest, f'Catalog file differs from the base: {path}')

        lock = json.loads(base.read(release.object_name(rows['runtime/runtime-lock.json']['sha256'])))
        engine = lock['classpath'][0]
        require(engine['role'] == 'engine', 'Unexpected base runtime lock')
        del rows['runtime/' + engine['path']]
        name = f'lod-game-{commit}.jar'
        data = jar.read_bytes()
        engine.update(component=commit, file=name, path=name, bytes=len(data), sha256=sha(data))
        add('runtime/' + name, data)
        add('runtime/runtime-lock.json', json.dumps(lock, indent=2).encode('utf-8'))
        for launcher in LAUNCHERS:
            add('runtime/' + launcher, (TOOL / launcher).read_bytes())
        # write_release adds this release's copies of these.
        for front in (*release.installed_front(), 'runtime/commands/backgrounds.cmd.txt'):
            del rows[front]
        index.update(built_commit=commit, runtime_lock_sha256=rows['runtime/runtime-lock.json']['sha256'],
                     catalog_sha256=sha(CATALOG), files=list(rows.values()))
        return release.write_release(output, index, sources, base, VERSION, SUMMARY)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('jdk', type=Path)
    parser.add_argument('base', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--npc-packages', type=Path, help='folder written by add_npc_batch.py')
    arguments = parser.parse_args()
    package = build(arguments.jdk.resolve(), arguments.base, arguments.output, arguments.npc_packages)
    print(f'{package} ({package.stat().st_size:,} bytes)')