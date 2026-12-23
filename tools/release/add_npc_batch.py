"""Add a finished batch of Studio NPC packages to the release catalog. No Java changes are needed.

The packages and rules come from a prepared state folder, as Studio saved them: every active rule that names a package
is included. The packages are copied unchanged to <packages folder>/<batch>, which the release builder reads. Adding a
batch again replaces that batch's catalog entries; its packages folder must not exist yet.

    python -I add_npc_batch.py <state folder> <batch name> <packages folder> [--catalog <release-catalog-v1.json>]
"""
import argparse
import hashlib
import json
import re
import shutil
import sys
from pathlib import Path

CATALOG = Path(__file__).resolve().parents[2] / 'src/main/resources/legend/game/release/release-catalog-v1.json'
FILES = ('manifest.json', 'profile.json', 'source.glb')
NAME = re.compile(r'[a-z0-9][a-z0-9_-]{0,63}')
LOCAL_PATH = re.compile(rb'[A-Za-z]:(?:\\|/)(?!/)|\\\\|/Users/|/home/')


def require(condition, message):
    if not condition:
        sys.exit(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_rules(registry):
    envelope = json.loads(registry.read_bytes())
    require(envelope['schema'] == 'npc-replacements-v1' and sha(envelope['payload'].encode('utf-8')) == envelope['sha256'],
            'The NPC registry failed its integrity check.')
    current = json.loads(envelope['payload'])['current']
    require(not current['disabled'], 'NPC rules are disabled in this state folder.')
    rules = [rule for rule in current['rules'] if rule.get('packageId')]
    require(rules, 'This state folder has no active NPC rule with a package.')
    return rules


def read_package(folder, pin):
    require(sorted(path.name for path in folder.iterdir()) == sorted(FILES), f'Unexpected package contents: {folder.name}')
    data = {name: (folder / name).read_bytes() for name in FILES}
    manifest = json.loads(data['manifest.json'])
    require(sha(data['manifest.json']) == pin and manifest['schema'] == 'npc-analysis-package-v1' and manifest['id'] == folder.name,
            f'Wrong package manifest: {folder.name}')
    require(manifest['files'] == {name: sha(data[name]) for name in FILES[1:]}, f'Changed package files: {folder.name}')
    # GLB binary data can hold any byte sequence, so only its JSON chunk is checked.
    glb = data['source.glb']
    require(glb[:4] == b'glTF' and glb[16:20] == b'JSON', f'Not a binary glTF file: {folder.name}')
    for text in (data['manifest.json'], data['profile.json'], glb[20:20 + int.from_bytes(glb[12:16], 'little')]):
        require(not LOCAL_PATH.search(text), f'A local path would be published with {folder.name}.')
    return data


def add_batch(state, batch, packages, catalog_path):
    require(NAME.fullmatch(batch), 'Use a short lowercase batch name, such as farmers-v1.')
    source = state / 'user-npc-packages'
    rules = read_rules(source / 'npc-replacements-v1.json')
    contents = {rule['packageId']: read_package(source / rule['packageId'], rule['packageSha']) for rule in rules}

    catalog = json.loads(catalog_path.read_bytes())
    prefix = f'assets/npc/{batch}/'
    batches = catalog.get('npc_batches', {})
    for name, others in batches.items():
        used = {rule['packageId'] for rule in others} if name != batch else set()
        require(not used & contents.keys(), f'Package IDs already used by batch {name}: {sorted(used & contents.keys())}')
    assets = {path: digest for path, digest in catalog['assets'].items() if not path.startswith(prefix)}
    for package, files in contents.items():
        assets.update({f'{prefix}{package}/{name}': sha(data) for name, data in files.items()})
    catalog['assets'] = dict(sorted(assets.items()))
    catalog['npc_batches'] = dict(sorted({**batches, batch: rules}.items()))

    target = packages / batch
    require(not target.exists(), f'{target} already exists; refusing to overwrite.')
    for package in contents:
        shutil.copytree(source / package, target / package)
        require(read_package(target / package, contents_pin(rules, package)) == contents[package], f'Copy failed: {package}')
    catalog_path.write_text(json.dumps(catalog, indent=2) + '\n', encoding='utf-8', newline='\n')
    return len(rules), len(contents)


def contents_pin(rules, package):
    return next(rule['packageSha'] for rule in rules if rule['packageId'] == package)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('state', type=Path)
    parser.add_argument('batch')
    parser.add_argument('packages', type=Path)
    parser.add_argument('--catalog', type=Path, default=CATALOG)
    arguments = parser.parse_args()
    count, size = add_batch(arguments.state.resolve(), arguments.batch, arguments.packages.resolve(), arguments.catalog)
    print(f'NPC_BATCH_OK batch={arguments.batch} rules={count} packages={size}')
