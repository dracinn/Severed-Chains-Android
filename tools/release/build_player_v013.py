"""Build the LOD HD Player v0.1.3-beta ZIP additively on the published v0.1.2-beta ZIP.

Every v0.1.2 object is copied byte-identically. The installer's default folder and the README change so the release
installs side by side with v0.1.2. Changed records: the engine JAR (new commit), runtime-lock.json,
and the runtime launcher (the one qualified with the v0.3.2 engine line). Added records: the catalog assets
v0.1.2 did not ship (post-beta enemies p212-p216 and HD Urobolus p217). Every catalog asset must end up in the
index with its catalog hash, and every v0.1.2 asset/state record must stay unchanged, which keeps the published
v0.3.2 Studio Companion able to verify the installed assets.

Usage: build_player_v013.py <published v0.1.2 ZIP> <staged runtime dir> <output dir>
The staged runtime comes from the v0.1.3 staging script (jar, lib, assets; lock rewritten here).
"""
import argparse
import hashlib
import json
import shutil
import subprocess
import zipfile
from pathlib import Path

BASE_SHA = '95707eec2234312c65a1a496366ac23e5caca595ca9454582462689355308e2f'
OLD_RELEASE = 'sc-hd-player-v0.1.2-beta'
RELEASE = 'sc-hd-player-v0.1.3-beta'
TOOL = Path(__file__).resolve().parent
REPO = TOOL.parents[1]
CATALOG = REPO / 'src/main/resources/legend/game/release/release-catalog-v1.json'
OLD_JAR = 'runtime/lod-game-851583f4e2d08d0a77cba0e3882a326c2cca10f9.jar'
OLD_FOLDER = b"(Join-Path $env:LOCALAPPDATA 'LOD HD Player Beta')"
NEW_FOLDER = b"(Join-Path $env:LOCALAPPDATA 'LOD HD Player Beta 0.1.3')"
README_CHANGES = (
    ('LOD-HD-Player-v0.1.2-beta-win64.zip', 'LOD-HD-Player-v0.1.3-beta-win64.zip'),
    ('The update installs alongside `v0.1.0-beta`. Keep the old installation and its saves.',
     'This release installs into its own folder, side by side with `v0.1.2-beta` and earlier. Keep the old installation and its saves.'),
    ('The default install directory is per-user under `%LOCALAPPDATA%`.',
     'The default install directory is `%LOCALAPPDATA%\\LOD HD Player Beta 0.1.3`.'),
)


def sha(data):
    if isinstance(data, Path):
        with data.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest()
    return hashlib.sha256(data).hexdigest()


def encoded(data):
    return (json.dumps(data, indent=2, ensure_ascii=False) + '\n').encode('utf-8')


def zip_info(name):
    info = zipfile.ZipInfo(name, (2026, 12, 10, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    return info


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('runtime', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    require(sha(args.base) == BASE_SHA, 'Expected the exact published v0.1.2-beta Player ZIP')
    require('severed_chains_windows' not in str(args.output.resolve()).casefold(), 'Refusing the protected installation')
    args.output.mkdir(parents=True, exist_ok=True)
    head = subprocess.run(['git', '-C', str(REPO), 'rev-parse', 'HEAD'], capture_output=True, text=True, check=True).stdout.strip()
    dirty = subprocess.run(['git', '-C', str(REPO), 'status', '--porcelain', '--untracked-files=no'], capture_output=True, text=True, check=True).stdout.strip()
    require(not dirty, 'Build from a clean committed worktree')
    catalog = json.loads(CATALOG.read_text(encoding='utf-8'))
    runtime = args.runtime
    jar_path = runtime / f'lod-game-{head}.jar'
    require(jar_path.exists(), f'Staged runtime does not hold the {head} engine JAR')
    launcher = (TOOL / 'Launch-HDRelease.ps1').read_bytes()

    with zipfile.ZipFile(args.base) as base:
        index_bytes_old = base.read('distribution-index.json')
        index = json.loads(index_bytes_old)
        require(index['release'] == OLD_RELEASE, 'Unexpected base release')
        old_rows = {row['path']: dict(row) for row in index['files']}

        # Runtime lock: the published v0.1.2 lock with the engine row replaced.
        lock = json.loads(base.read(f"objects/sha256/{old_rows['runtime/runtime-lock.json']['sha256'][:2]}/{old_rows['runtime/runtime-lock.json']['sha256']}"))
        engine = lock['classpath'][0]
        require(engine['role'] == 'engine', 'Unexpected lock layout')
        engine.update(component=head, file=jar_path.name, path=jar_path.name, bytes=jar_path.stat().st_size, sha256=sha(jar_path))
        lock_bytes = encoded(lock)

        new_objects = {}
        files = []
        for row in index['files']:
            path = row['path']
            if path == OLD_JAR:
                row = {'bytes': jar_path.stat().st_size, 'kind': 'object', 'path': f'runtime/{jar_path.name}', 'sha256': sha(jar_path)}
                new_objects[row['sha256']] = jar_path
            elif path == 'runtime/runtime-lock.json':
                row = dict(row, bytes=len(lock_bytes), sha256=sha(lock_bytes))
                new_objects[row['sha256']] = lock_bytes
            elif path == 'runtime/Launch-HDRelease.ps1':
                row = dict(row, bytes=len(launcher), sha256=sha(launcher))
                new_objects[row['sha256']] = launcher
            files.append(row)
        present = {row['path'] for row in files}
        added = []
        for rel, digest in catalog['assets'].items():
            path = 'runtime/' + rel
            if path in present:
                require(old_rows[path]['sha256'] == digest, f'v0.1.2 asset changed: {rel}')
                continue
            source = runtime / rel
            require(sha(source) == digest, f'Staged asset differs from the catalog: {rel}')
            files.append({'bytes': source.stat().st_size, 'kind': 'object', 'path': path, 'sha256': digest})
            new_objects.setdefault(digest, source)
            added.append(path)
        for rel, digest in catalog['state_files'].items():
            row = old_rows.get('state/' + rel)
            require(row is not None and row['sha256'] == digest, f'State file changed: {rel}')
        files.sort(key=lambda row: row['path'].encode('utf-8'))
        index.update(release=RELEASE, built_commit=head, catalog_sha256=sha(CATALOG), runtime_lock_sha256=sha(lock_bytes), files=files)
        index_bytes = encoded(index)

        manager = base.read('Release-Manager.ps1')
        old_pin = sha(index_bytes_old).encode('ascii')
        require(manager.count(old_pin) == 1 and manager.count(OLD_RELEASE.encode('ascii')) == 1, 'Unexpected bootstrap layout')
        manager = manager.replace(old_pin, sha(index_bytes).encode('ascii')).replace(OLD_RELEASE.encode('ascii'), RELEASE.encode('ascii'))
        # v0.1.2 refuses to be overwritten, so this release gets its own default folder beside it.
        require(manager.count(OLD_FOLDER) == 1, 'Unexpected default install folder')
        manager = manager.replace(OLD_FOLDER, NEW_FOLDER)
        readme = base.read('README.md').decode('utf-8')
        for old, new in README_CHANGES:
            require(readme.count(old) == 1, f'Unexpected README: {old}')
            readme = readme.replace(old, new)
        readme = readme.encode('utf-8')

        output = args.output / 'LOD-HD-Player-v0.1.3-beta-win64.zip'
        require(not output.exists(), f'{output} exists')
        front = {'distribution-index.json': index_bytes, 'Release-Manager.ps1': manager, 'README.md': readme}
        with zipfile.ZipFile(output, 'x') as target:
            for name in base.namelist():
                if '/' in name:
                    continue
                target.writestr(zip_info(name), front.get(name, base.read(name)))
            referenced = {row['sha256'] for row in files if row['kind'] == 'object'}
            copied = 0
            for name in base.namelist():
                if not name.startswith('objects/sha256/') or name.rsplit('/', 1)[1] not in referenced:
                    continue
                with base.open(name) as incoming, target.open(zip_info(name), 'w') as outgoing:
                    shutil.copyfileobj(incoming, outgoing, 1 << 20)
                copied += 1
            existing = {name.rsplit('/', 1)[1] for name in base.namelist() if name.startswith('objects/sha256/')}
            for digest, source in sorted(new_objects.items()):
                if digest in existing:
                    continue
                with target.open(zip_info(f'objects/sha256/{digest[:2]}/{digest}'), 'w') as outgoing:
                    if isinstance(source, Path):
                        with source.open('rb') as incoming:
                            shutil.copyfileobj(incoming, outgoing, 1 << 20)
                    else:
                        outgoing.write(source)

    # Self-check: every referenced object present and intact.
    with zipfile.ZipFile(output) as bundle:
        names = set(bundle.namelist())
        for row in files:
            if row['kind'] != 'object':
                continue
            name = f"objects/sha256/{row['sha256'][:2]}/{row['sha256']}"
            require(name in names, f'Missing object for {row["path"]}')
            with bundle.open(name) as stream:
                require(hashlib.file_digest(stream, 'sha256').hexdigest() == row['sha256'], f'Corrupt object {name}')
    (args.output / 'LOD-HD-Player-v0.1.3-beta-SHA256SUMS.txt').write_text(f'{sha(output)}  {output.name}\n', encoding='utf-8', newline='\n')
    (args.output / 'PLAYER_V013_BUILD.json').write_bytes(encoded({
        'release': RELEASE, 'built_commit': head, 'base_sha256': BASE_SHA, 'package_sha256': sha(output),
        'package_bytes': output.stat().st_size, 'index_sha256': sha(index_bytes), 'runtime_lock_sha256': sha(lock_bytes),
        'engine_jar_sha256': sha(jar_path), 'launcher_sha256': sha(launcher), 'catalog_sha256': sha(CATALOG),
        'records': len(files), 'added_records': added, 'copied_v012_objects': copied}))
    print(f'{output} {output.stat().st_size:,} bytes {sha(output)}')


if __name__ == '__main__':
    main()
