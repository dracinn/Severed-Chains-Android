"""Build the pinned private player media and the corresponding-source review projection."""

import argparse
import csv
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import unicodedata
import zipfile


REPO = Path(__file__).resolve().parents[2]
WORKSPACE = REPO.parents[1]
DOCS = WORKSPACE / 'Docs/milestone-3/m3-2c'
WORK = WORKSPACE / 'tmp/m3-2c-qualification'
QUALIFIED = WORKSPACE / 'tmp/m3-2b-qualification'
M3_2B = DOCS.parent / 'm3-2b'
TOOL = Path(__file__).resolve().parent
RELEASE = 'sc-hd-player-v0.1.1-beta'
BUILT = '482752fb2f1e754ea677f255ac4ba4c8c534ccf7'
BASE = 'b581311275319126503f27c91b177c0cd50c77fb'
CATALOG = 'src/main/resources/legend/game/release/release-catalog-v1.json'
HELD = {'gfx/intro.mp4': 5458545, 'patches/replacements/chester.tim': 4640}
NPZ_SHA = 'fa27d8f6848052459a59ed9524cf9b09bbea738b48c9d4727cf088d2f028969b'
NPZ_FIELDS = {'positions.npy', 'normals.npy', 'uv.npy', 'indices.npy', 'joints.npy', 'weights.npy', 'inverse_binds.npy'}
BLOCKED = re.compile(r'\.(iso|cue|dsav|dcnf|glb|gltf|fbx|tim|7z|rar|p12|pem|key)$', re.I)
PRIVATE_TEXT = re.compile(rb'(?i)([A-Z]:[\\/]+Users[\\/]+[^\s"\']+|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|gh[pousr]_[A-Za-z0-9]{32,})')
DEVICE = re.compile(r'^(CON|PRN|AUX|NUL|COM[0-9¹²³]|LPT[0-9¹²³]|CONIN\$|CONOUT\$)(\.|$)', re.I)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(data):
    if isinstance(data, Path):
        with data.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest()
    return hashlib.sha256(data).hexdigest()


def encoded(data):
    return (json.dumps(data, indent=2, ensure_ascii=False) + '\n').encode('utf-8')


def read(path):
    return json.loads(path.read_bytes())


def git(*args, data=None):
    return subprocess.check_output(['git', '--no-optional-locks', '-C', str(REPO), *args], input=data)


def safe(name):
    parts = name.split('/')
    require(name == unicodedata.normalize('NFC', name) and all(
        part and not part.endswith(('.', ' ')) and not DEVICE.match(part)
        and not re.search(r'[\\:\x00-\x1f<>"?*|]', part) for part in parts), f'Unsafe archive path: {name}')


def zip_info(name):
    safe(name)
    info = zipfile.ZipInfo(name, (2026, 12, 3, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o100644 << 16
    return info


def check_text(data, label):
    require(not PRIVATE_TEXT.search(data), f'Private path or credential-shaped text requires review: {label}')


def inspect_zip(stream, label, notices, nested, depth=0):
    with zipfile.ZipFile(stream) as jar:
        seen = set()
        for member in jar.infolist():
            name = member.filename.rstrip('/')
            if not name:
                continue
            safe(name)
            # Java package names can contain case-distinct classes. They are never hydrated as filesystem paths.
            require(name not in seen, f'Duplicate JAR member: {label}!{name}')
            seen.add(name)
            if member.is_dir():
                continue
            require(not BLOCKED.search(name), f'Excluded data inside {label}: {name}')
            suffix = PurePosixPath(name).suffix.lower()
            if suffix in ('.jar', '.zip', '.npz'):
                require(depth < 3 and member.file_size <= 32 * 1024**2, f'Unexpected nested content: {label}!{name}')
                nested.append({'container': label, 'member': name, 'bytes': member.file_size})
                inspect_zip(io.BytesIO(jar.read(member)), label + '!' + name, notices, nested, depth + 1)
            base = PurePosixPath(name).name
            if re.fullmatch(r'(LICENSE|LICENCE|NOTICE|COPYING|COPYRIGHT|THIRD.PARTY)([._-].*)?', base, re.I):
                if member.file_size <= 256 * 1024:
                    data = jar.read(member)
                    try:
                        data.decode('utf-8')
                    except UnicodeDecodeError:
                        continue
                    check_text(data, f'{label}!{name}')
                    notices.append((label, name, data))


def validate_npz(source):
    import numpy as np

    require(sha(source) == NPZ_SHA, 'Unexpected NPZ content identity')
    with zipfile.ZipFile(source) as archive:
        require(set(archive.namelist()) == NPZ_FIELDS and len(archive.namelist()) == len(NPZ_FIELDS), 'Unexpected NPZ membership')
    with np.load(source, allow_pickle=False) as arrays:
        for name in arrays.files:
            array = arrays[name]
            require(array.dtype.kind in 'iuf' and np.isfinite(array).all(), f'Non-numeric NPZ member {name}')
        return {name: {'shape': list(arrays[name].shape), 'dtype': str(arrays[name].dtype)} for name in arrays.files}


def wrapper(action):
    return ('@echo off\r\n'
            'setlocal\r\n'
            'set "PS51=%SystemRoot%\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"\r\n'
            'if defined PROCESSOR_ARCHITEW6432 set "PS51=%SystemRoot%\\SysNative\\WindowsPowerShell\\v1.0\\powershell.exe"\r\n'
            f'"%PS51%" -NoProfile -ExecutionPolicy Bypass -File "%~dp0Release-Manager.ps1" -Action {action} %*\r\n'
            'set "PLAYER_EXIT=%ERRORLEVEL%"\r\n'
            'if not "%PLAYER_EXIT%"=="0" pause\r\n'
            'exit /b %PLAYER_EXIT%\r\n').encode('ascii')


def write_player():
    catalog_path = REPO / CATALOG
    catalog = read(catalog_path)
    require(sha(catalog_path) == '08577f34f690b61e7db7d61b344b23d6d322944a30bd7ea5da465acd08a01cd9', 'Accepted catalog changed')
    frozen_runtime = read(M3_2B / 'RUNTIME_DEPENDENCY_LOCK.json')
    old = {row['file']: (row['sha256'], row['component'], row['bytes']) for row in frozen_runtime['classpath'] if row['role'] == 'runtime'}
    with (DOCS / 'resolved-runtime.tsv').open(encoding='utf-8', newline='') as stream:
        resolved = list(csv.DictReader(stream, delimiter='\t'))
    actual = {row['file']: (row['sha256'], row['component'], int(row['bytes'])) for row in resolved if row['role'] == 'runtime'}
    require(actual == old and len(actual) == 89 and resolved[0]['component'] == BUILT, 'Resolved runtime drift')
    artifacts, records, objects = {}, [], {}
    names, audited_containers = set(), set()
    notices, nested = [], []
    npz_shapes = None

    def add(path, source, expected=None):
        safe(path)
        parts = path.casefold().split('/')
        require(parts[:2] not in (['state', 'corrections'], ['state', 'corrections.disabled']),
                f'Player corrections must remain outside the distribution: {path}')
        require(path.casefold() not in names, f'Colliding destination: {path}')
        names.add(path.casefold())
        if source is None:
            local = path.removeprefix('state/')
            require(local in HELD, f'Unapproved local input {path}')
            records.append({'path': path, 'sha256': expected, 'bytes': HELD[local], 'kind': 'local'})
            return
        require(not BLOCKED.search(path), f'Excluded object {path}')
        checksum = sha(source)
        require(expected is None or checksum == expected, f'Input changed: {path}')
        size = source.stat().st_size if isinstance(source, Path) else len(source)
        records.append({'path': path, 'sha256': checksum, 'bytes': size, 'kind': 'object'})
        objects.setdefault(checksum, source)

    payloads = next(QUALIFIED.glob('Runtime HD*'))
    state = next(QUALIFIED.glob('Player State*'))
    for path, checksum in catalog['assets'].items():
        source = payloads / path
        if path.endswith('.npz') and npz_shapes is None:
            npz_shapes = validate_npz(source)
        if path.endswith('.json'):
            check_text(source.read_bytes(), path)
        add('runtime/' + path, source, checksum)
    for path, checksum in catalog['state_files'].items():
        if path not in HELD and PurePosixPath(path).suffix in ('.json', '.xml', '.txt', '.csv', '.diff', '.lang'):
            check_text((state / path).read_bytes(), path)
        add('state/' + path, None if path in HELD else state / path, checksum)
    add('state/.hd-state-v1', b'sc-hd-m3-2b\n')
    for row in resolved:
        dependency = row['role'] == 'runtime'
        source = REPO / 'build/libs' / ('libs' if dependency else '') / row['file']
        logical = ('lib/' if dependency else '') + source.name
        inspect_zip(source, source.name, notices, nested)
        audited_containers.add(source.name)
        artifacts[logical] = row | {'path': logical, 'bytes': int(row['bytes'])}
        add('runtime/' + logical, source, row['sha256'])
    lock = encoded({'schema': 'sc-hd-m3-2b-runtime-lock-v1', 'java_feature': 25, 'arch': 'windows-x64',
                    'classpath': list(artifacts.values())})
    add('runtime/runtime-lock.json', lock)
    add('runtime/Launch-HDRelease.ps1', TOOL / 'Launch-HDRelease.ps1')
    for name in ['LICENSE', 'CREDITS', 'credits.txt']:
        add('runtime/notices/upstream-' + name, REPO / name)

    notice_index = []
    for number, (component, member, data) in enumerate(notices, 1):
        name = f'third-party/{number:03d}-{sha(data)[:12]}.txt'
        notice_index.append({'component': component, 'member': member, 'path': name, 'sha256': sha(data)})
        add('runtime/notices/' + name, data)
    add('runtime/notices/THIRD-PARTY-INDEX.json', encoded(notice_index))
    add('runtime/notices/PROJECT.txt', b'Unofficial noncommercial Dart Remaster HD private qualification candidate.\nSee the separately supplied corresponding-source review projection and upstream AGPLv3 license.\nNo authorization for public distribution is granted by this candidate.\n')
    records.sort(key=lambda row: row['path'].encode('utf-8'))
    manifest = {'schema': 'sc-hd-content-addressed-v1', 'release': RELEASE, 'built_commit': BUILT,
                'runtime_lock_sha256': sha(lock), 'catalog_sha256': sha(catalog_path),
                'profile_sha256': 'd544d6b09893fe9ecc5e97cf5256b113f1b9519747cc0ff223dc6d35da1c4741', 'files': records}
    index = encoded(manifest)
    pin = sha(index)
    manager = (TOOL / 'Release-Manager.ps1.in').read_bytes()
    require(manager.count(b'@INDEX_SHA256@') == 1, 'Release bootstrap pin slot changed')
    front = {'distribution-index.json': index, 'Release-Manager.ps1': manager.replace(b'@INDEX_SHA256@', pin.encode('ascii')),
             'README.md': (TOOL / 'PLAYER-README.md').read_bytes()}
    for label, action in [('Setup', 'Setup'), ('Play HD', 'PlayHD'), ('Play Native', 'PlayNative'),
                          ('Repair or Verify', 'Verify'), ('Uninstall', 'Uninstall')]:
        front[label + '.cmd'] = wrapper(action)

    output = WORK / 'M3-2C_PRIVATE_PLAYER_CANDIDATE.zip'
    media = WORK / 'Bootstrap Media'
    media.mkdir(exist_ok=True)
    for name, data in front.items():
        (media / name).write_bytes(data)
    with zipfile.ZipFile(output, 'x', zipfile.ZIP_DEFLATED, compresslevel=6) as bundle:
        for name, data in sorted(front.items()):
            bundle.writestr(zip_info(name), data, compresslevel=6)
        for digest, source in sorted(objects.items()):
            info = zip_info(f'objects/sha256/{digest[:2]}/{digest}')
            with bundle.open(info, 'w') as dest:
                if isinstance(source, Path):
                    with source.open('rb') as stream:
                        shutil.copyfileobj(stream, dest, 1024**2)
                else:
                    dest.write(source)

    object_bytes = 0
    object_compressed = 0
    with zipfile.ZipFile(output) as bundle:
        require(len(bundle.infolist()) == len(objects) + len(front), 'ZIP member count drift')
        require(len({entry.filename.casefold() for entry in bundle.infolist()}) == len(bundle.infolist()), 'ZIP member collision')
        for name, expected in front.items():
            require(bundle.read(name) == expected, f'Changed bootstrap file: {name}')
        for digest in objects:
            name = f'objects/sha256/{digest[:2]}/{digest}'
            with bundle.open(name) as stream:
                require(hashlib.file_digest(stream, 'sha256').hexdigest() == digest, f'Invalid ZIP member {name}')
            info = bundle.getinfo(name)
            object_bytes += info.file_size
            object_compressed += info.compress_size
    (DOCS / 'PLAYER_PACKAGE_CONTENT_MANIFEST.json').write_bytes(index)
    (DOCS / 'RUNTIME_LOCK.json').write_bytes(lock)
    (DOCS / 'CONTAINER_AND_SIZE_EVIDENCE.json').write_bytes(encoded({
        'package_sha256': sha(output), 'package_bytes': output.stat().st_size, 'index_sha256': pin,
        'bootstrap_sha256': sha(front['Release-Manager.ps1']), 'logical_count': len(records),
        'logical_bytes': sum(row['bytes'] for row in records), 'local_bytes': sum(HELD.values()),
        'archived_objects': len(objects), 'unique_object_bytes': object_bytes, 'compressed_object_bytes': object_compressed,
        'bootstrap_members': len(front), 'approved_jars_checked': len(audited_containers), 'nested': nested,
        'npz': {'sha256': NPZ_SHA, 'numeric_fields': npz_shapes}, 'embedded_notices': len(notices),
    }))
    print(f'{output} {output.stat().st_size:,} bytes {sha(output)}')


def write_source():
    head = git('rev-parse', 'HEAD').decode().strip()
    names = git('ls-tree', '-r', '--name-only', '-z', head).decode().split('\0')
    prefix = ('src/main/java/', 'src/main/resources/', 'patches/', 'lang/', 'gfx/', 'tools/release/')
    selected = {'build.gradle', 'settings.gradle', 'LICENSE', 'CREDITS', 'credits.txt', 'gamecontrollerdb.txt', 'log4j2.xml',
                'gradle/wrapper/gradle-wrapper.properties', 'launch.bat'}
    selected |= {name for name in names if name.startswith(prefix) and name not in HELD and not BLOCKED.search(name)}
    require(selected <= set(names), f'Missing projection paths: {selected - set(names)}')
    built_names = set(git('ls-tree', '-r', '--name-only', '-z', BUILT).decode().split('\0'))
    runtime_sources = {name for name in built_names if name.startswith(('src/main/java/', 'src/main/resources/')) or name in ('build.gradle', 'settings.gradle')}
    require(runtime_sources <= selected, 'Incomplete corresponding-source build closure')
    # Extraction and rendering sources are the exact built tree. The manager and contributor instructions can live in the later checkpoint.
    out = WORK / 'M3-2C_HELD_SOURCE_PROJECTION.zip'
    mapping = []
    env = {'binary_source_commit': BUILT, 'source_projection_head': head, 'upstream_base': 'affcef0cba71819515fdf05521c1fedb1d7a92f0',
           'engine_jar_sha256': next(row['sha256'] for row in read(DOCS/'RUNTIME_LOCK.json')['classpath'] if row['role']=='engine')}
    readme = (f'# M3-2C held corresponding-source review candidate\n\nBuilt engine commit `{BUILT}`. Packaging source checkpoint `{head}`.\n\n'
              'Use Java 25 and an independently obtained Gradle 9.1.0 installation. Set `GITHUB_SHA` to the built engine commit and run `gradle jar`. '
              'Use the included launcher/setup source and the locked embedded catalog, approved prepared assets and runtime dependency inventory to reconstruct private release media. '
              'The Gradle wrapper binary, two held support resources, native retail data, private history and test fixtures remain external. '
              'Public distribution is held pending source and dependency compliance review.\n').encode()
    built_blobs = read_git_blobs(BUILT, sorted(runtime_sources))
    support_blobs = read_git_blobs(head, sorted(selected - runtime_sources))
    with zipfile.ZipFile(out, 'x', zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for name in sorted(selected):
            commit = BUILT if name in runtime_sources else head
            data = (built_blobs if name in runtime_sources else support_blobs)[name]
            if PurePosixPath(name).suffix not in ('.png',):
                check_text(data, name)
            archive.writestr(zip_info(name), data, compresslevel=6)
            mapping.append({'path': name, 'checkpoint': commit, 'sha256': sha(data)})
        archive.writestr(zip_info('M3-2C-SOURCE-README.md'), readme)
        archive.writestr(zip_info('SOURCE-PROJECTION.json'), encoded(env | {'files': mapping}))
    with zipfile.ZipFile(out) as archive:
        require(archive.testzip() is None and len(archive.infolist()) == len(mapping)+2, 'Source ZIP verification failed')
        require(all(sha(archive.read(row['path'])) == row['sha256'] for row in mapping), 'Projected source digest drift')
    (DOCS / 'SOURCE_PROJECTION_EVIDENCE.json').write_bytes(encoded(env | {'archive_sha256': sha(out), 'archive_bytes': out.stat().st_size,
                                                                        'tracked_files': len(mapping), 'build_closure_files': len(runtime_sources)}))
    print(f'{out} {out.stat().st_size:,} bytes {sha(out)}')


def read_git_blobs(commit, paths):
    objects = {}
    for row in git('ls-tree', '-r', '-z', commit).split(b'\0'):
        if row:
            header, name = row.split(b'\t', 1)
            objects[name.decode('utf-8')] = header.split()
    expected = [objects[name][2] for name in paths]
    stream = io.BytesIO(git('cat-file', '--batch', data=b'\n'.join(expected) + b'\n'))
    contents = {}
    for name, oid in zip(paths, expected, strict=True):
        actual, kind, size = stream.readline().split()
        require(actual == oid and kind == b'blob', f'Unexpected Git response: {name}')
        data = stream.read(int(size))
        require(len(data) == int(size) and stream.read(1) == b'\n', f'Incomplete Git blob: {name}')
        contents[name] = data
    require(not stream.read(1), 'Unexpected Git object output')
    return contents


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', choices=('player', 'source'))
    if parser.parse_args().output == 'player':
        write_player()
    else:
        write_source()


if __name__ == '__main__':
    main()
