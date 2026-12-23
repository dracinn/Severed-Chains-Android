"""Repackage the pinned Community Beta Player with only setup and launcher changes."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
from zipfile import ZIP_DEFLATED, ZipFile

from build_private_distribution import RELEASE, TOOL, wrapper


BASE_SHA = '528d4030cca5f85d665eb605655f36522f83c3adf4de40e648287be7f2ddeb78'
SOURCE_SHA = '51a38c2d68d8a2c5415aed79930e38b4f653cb35a64577def8541abe4852e63e'
AFFECTED_SOURCES = (
    'Launch-HDRelease.ps1', 'PLAYER-README.md', 'Release-Manager.ps1.in',
    'build_private_distribution.py', 'build_player_update.py',
)
ACTIONS = {
    'Setup.cmd': 'Setup', 'Play HD.cmd': 'PlayHD', 'Play Native.cmd': 'PlayNative',
    'Repair or Verify.cmd': 'Verify', 'Uninstall.cmd': 'Uninstall',
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def object_name(sha):
    return f'objects/sha256/{sha[:2]}/{sha}'


def build_source(base, output):
    with base.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != SOURCE_SHA:
            raise ValueError('Expected the exact published corresponding-source ZIP')
    files = {f'tools/release/{name}': (TOOL / name).read_bytes() for name in AFFECTED_SOURCES}
    files['PLAYER-UPDATE-SOURCE.json'] = (
        json.dumps({'release': RELEASE, 'baseline_sha256': SOURCE_SHA,
                    'updated_files': {name: digest(data) for name, data in files.items()}}, indent=2) + '\n'
    ).encode('utf-8')
    with ZipFile(base) as source, ZipFile(output, 'x', compression=ZIP_DEFLATED) as target:
        for name in source.namelist():
            if name not in files:
                target.writestr(name, source.read(name))
        for name, data in files.items():
            target.writestr(name, data)


def build(base, output):
    with base.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != BASE_SHA:
            raise ValueError('Expected the exact published v0.1.0-beta Player ZIP')
    with ZipFile(base) as source, ZipFile(output, 'x', compression=ZIP_DEFLATED) as target:
        index = json.loads(source.read('distribution-index.json'))
        index['release'] = RELEASE
        record, = (row for row in index['files'] if row['path'] == 'runtime/Launch-HDRelease.ps1')
        old = record['sha256']
        launcher = (TOOL / 'Launch-HDRelease.ps1').read_bytes()
        record.update(sha256=digest(launcher), bytes=len(launcher))
        index_bytes = (json.dumps(index, ensure_ascii=False, sort_keys=True, indent=2) + '\n').encode('utf-8')
        template = (TOOL / 'Release-Manager.ps1.in').read_bytes()
        if template.count(b'@INDEX_SHA256@') != 1:
            raise ValueError('Expected exactly one bootstrap index placeholder')
        target.writestr('distribution-index.json', index_bytes)
        target.writestr('Release-Manager.ps1', template.replace(b'@INDEX_SHA256@', digest(index_bytes).encode('ascii')))
        target.writestr('README.md', (TOOL / 'PLAYER-README.md').read_bytes())
        for name, action in ACTIONS.items():
            target.writestr(name, wrapper(action))
        target.writestr(object_name(record['sha256']), launcher)
        seen = set()
        for row in index['files']:
            sha = row['sha256']
            if row['kind'] != 'object' or sha in seen or sha == record['sha256']:
                continue
            name = object_name(sha)
            if source.getinfo(name).file_size != row['bytes']:
                raise ValueError(f'Wrong object size for {name}')
            with source.open(name) as incoming, target.open(name, 'w') as outgoing:
                shutil.copyfileobj(incoming, outgoing)
            seen.add(sha)
        if old == record['sha256']:
            raise ValueError('Expected a new runtime launcher')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--source', action='store_true', help='Update the published corresponding-source ZIP')
    args = parser.parse_args()
    operation = build_source if args.source else build
    operation(args.base, args.output)
