"""Build the LOD HD Player v0.1.4-beta Full-ZIP release and its latest.json.

Inputs are the exact published Player v0.1.3 ZIP and the staged v0.1.4 Player
folder produced by stage_player_v014.py. Build and stage the engine first.
"""
import argparse
import hashlib
import json
import shutil
import subprocess
import zipfile
from pathlib import Path

from build_player_v013 import CATALOG, REPO, TOOL, encoded, require, sha, zip_info
from build_private_distribution import wrapper as legacy_wrapper

BASE_SHA = '9140a8759e39c8febcb4829765867f968639c9ef37191b96dd8144a078e12ddb'
REPOSITORY = 'https://github.com/daemon2007/LOD-HD-Player'
VERSION = '0.1.5-beta'
ACTIONS = {
    'Setup.cmd': 'Setup',
    'Play HD.cmd': 'PlayHD',
    'Play Native.cmd': 'PlayNative',
    'Repair or Verify.cmd': 'Verify',
    'Uninstall.cmd': 'Uninstall',
    'Update.cmd': 'Update',
}
SUMMARY = 'Built-in V3 Dart, managed upgrades, and updated daemon2007/LOD-HD-Player updater URLs.'


def object_name(digest):
    return f'objects/sha256/{digest[:2]}/{digest}'


def wrapper(action):
    script = legacy_wrapper(action)
    if action in {'Uninstall', 'Update'}:
        # End the batch context before the manager can remove or replace this file.
        prefix, command = script.split(b'"%PS51%" -NoProfile', 1)
        launch, _ = command.split(b'\r\n', 1)
        # A double-clicked window closes with the command line, so hold it open here while keeping
        # the exit status. Update always reports a result; Uninstall holds only a failure.
        held = b'(pause & "%ComSpec%" /d /c exit 2)'
        after = b' && pause || ' + held if action == 'Update' else b' || ' + held
        return prefix + b'(goto) 2>nul & "%PS51%" -NoProfile' + launch + after + b'\r\n'
    return script


def installed_front():
    dispatcher = (TOOL / 'Installed-Player.ps1').read_bytes()
    return {'Release-Manager.ps1': dispatcher, **{name: wrapper(action) for name, action in ACTIONS.items()}}


def render_manager(index_bytes, release):
    """Reuse the legacy manager's installer primitives and prerequisite prompts."""
    legacy = (TOOL / 'Release-Manager.ps1.in').read_text(encoding='utf-8')
    common = legacy.split('\n# End of shared installer functions\n', 1)[0]
    setup = legacy.split('    # Resolve prerequisites read-only before the installer claims any paths.\n', 1)[1]
    setup = setup[setup.index('    if (!$LocalSupport -and !$receipt)'):setup.index('    foreach ($entry in $index.files)')]
    changes = (
        ("'Setup','PlayHD'", "'Setup','Upgrade','Update','PlayHD'"),
        ("'LOD HD Player Beta'),", "'LOD HD Player'),"),
        ('  [switch]$VerifyOnly', '  [string]$ManifestUrl,\n  [string]$LocalManifest,\n'
         '  [IO.FileStream]$OperationLock,\n  [switch]$VerifyOnly'),
        ('@INDEX_SHA256@', sha(index_bytes)),
        ("$releaseId = 'sc-hd-player-v0.1.1-beta'", f"$releaseId = '{release}'"),
        ("'Uninstall.cmd')", "'Uninstall.cmd','Update.cmd')\n"
         "$installedFront = @($front | Where-Object { $_ -cnotin 'distribution-index.json','README.md' })"),
        ('function Read-Index([byte[]]$Bytes)', 'function Read-Index([byte[]]$Bytes, '
         '[string]$ExpectedPin = $indexPin, [string]$ExpectedRelease = $releaseId)'),
        ('$hash -cne $indexPin', '$hash -cne $ExpectedPin'),
        ("'sc-hd-content-addressed-v1' -or $value.release -cne $releaseId",
         "'sc-hd-content-addressed-v1' -or $value.release -cne $ExpectedRelease"),
        ("$entry.path -cnotmatch '^(runtime|state)/.+'", '!(Test-ManagedPath $entry.path)'),
        # Older updaters validate runtime object paths before handing off to
        # the new manager. Expand this one pinned destination before all
        # collision, ownership, repair and upgrade checks, including receipts.
        ('    Assert-Relative $entry.path', """    if ($entry.PSObject.Properties['installAs']) {
      if ($entry.path -cne 'runtime/commands/backgrounds.cmd.txt' -or $entry.kind -cne 'object' -or
          $entry.installAs -isnot [string] -or $entry.installAs -cne 'HD Backgrounds.cmd') {
        throw 'Invalid installed command destination.'
      }
      $entry.path = 'HD Backgrounds.cmd'
    }
    Assert-Relative $entry.path"""),
    )
    for old, new in changes:
        require(common.count(old) == 1, f'Shared installer changed near {old!r}')
        common = common.replace(old, new)
    require('$zip = $null' not in common, 'Missing shared installer boundary')
    prerequisite_helper = (
        'function Initialize-PlayerSetup($receipt, [string]$root, [string]$media, [string]$archivePath) {\n'
        + '    $selection = $null\n' + setup
        + '    return @{ Jdk=$jdk; Retail=$RetailFiles; Support=$support; Discs=$selection }\n}\n'
    )
    parts = (TOOL / name for name in ('Player-Upgrade.ps1.in', 'Player-Update.ps1.in', 'Player-Manager-Main.ps1.in'))
    return '\n'.join([common, prerequisite_helper, *(part.read_text(encoding='utf-8') for part in parts)]).encode('utf-8')


def write_release(output, index, sources, base, version, summary):
    """Write and independently verify all deduplicated objects and release metadata."""
    release = f'sc-hd-player-v{version}'
    tag = f'v{version}'
    asset = f'LOD-HD-Player-{tag}-win64.zip'
    index = dict(index, release=release)
    rows = index['files']
    if any(row['path'] == 'runtime/HD Backgrounds.cmd' for row in rows):
        command = wrapper('Backgrounds')
        digest = sha(command)
        rows.append(dict(path='runtime/commands/backgrounds.cmd.txt', installAs='HD Backgrounds.cmd',
                         bytes=len(command), kind='object', sha256=digest))
        sources[digest] = command
    for name, data in installed_front().items():
        digest = sha(data)
        rows.append(dict(path=name, bytes=len(data), kind='object', sha256=digest))
        sources[digest] = data
    rows.sort(key=lambda row: row['path'].encode('utf-8'))
    require(len({row['path'].casefold() for row in rows}) == len(rows), 'Case-colliding distribution files')
    index_bytes = encoded(index)
    front = {
        'distribution-index.json': index_bytes,
        'Release-Manager.ps1': render_manager(index_bytes, release),
        'README.md': (TOOL / 'PLAYER-README.md').read_bytes(),
        **{name: wrapper(action) for name, action in ACTIONS.items()},
    }
    output.mkdir(parents=True, exist_ok=True)
    target_path = output / asset
    manifest_path = output / 'latest.json'
    sums = output / 'SHA256SUMS.txt'
    require(not any(path.exists() for path in (target_path, manifest_path, sums)), 'Output already exists')
    objects = {row['sha256']: row['bytes'] for row in rows if row['kind'] == 'object'}
    with zipfile.ZipFile(target_path, 'x') as target:
        for name, data in front.items():
            target.writestr(zip_info(name), data)
        for digest in sorted(objects):
            name = object_name(digest)
            source = sources.get(digest)
            if isinstance(source, bytes):
                target.writestr(zip_info(name), source)
                continue
            with (source.open('rb') if source else base.open(name)) as incoming, target.open(zip_info(name), 'w') as outgoing:
                shutil.copyfileobj(incoming, outgoing, 1 << 20)
    with zipfile.ZipFile(target_path) as bundle:
        for digest, length in objects.items():
            name = object_name(digest)
            require(bundle.getinfo(name).file_size == length, f'Wrong object size for {name}')
            with bundle.open(name) as stream:
                require(hashlib.file_digest(stream, 'sha256').hexdigest() == digest, f'Corrupt object {name}')
        require(bundle.read('distribution-index.json') == index_bytes, 'Distribution index changed')
    digest = sha(target_path)
    manifest_path.write_bytes(encoded(dict(
        schema_version=1, release_id=release, version=version, tag=tag, asset_name=asset,
        download_url=f'{REPOSITORY}/releases/download/{tag}/{asset}',
        bytes=target_path.stat().st_size, sha256=digest, summary=summary,
    )))
    sums.write_text(f'{digest}  {asset}\n{sha(manifest_path)}  latest.json\n', encoding='ascii', newline='\n')
    return target_path


def git(*args):
    return subprocess.check_output(['git', '-C', str(REPO), *args], text=True).strip()


def build(base_path, stage, output):
    require(sha(base_path) == BASE_SHA, 'Expected the exact published Player v0.1.3-beta ZIP')
    require('severed_chains_windows' not in str(output.resolve()).casefold(), 'Refusing the protected installation')
    header = json.loads((stage / 'BUILD.json').read_bytes())
    commit = git('rev-parse', '--verify', f"{header['engine']}^{{commit}}")
    engine_inputs = ('src/main', 'build.gradle', 'settings.gradle', 'gradle')
    require(not git('status', '--porcelain', '--', *engine_inputs), 'Commit engine inputs before packaging')
    require(not git('diff', '--name-only', commit, 'HEAD', '--', *engine_inputs),
            'Stage an engine build matching the current source and build inputs')
    runtime = stage / 'runtime'
    lock_path = runtime / 'runtime-lock.json'
    lock = json.loads(lock_path.read_bytes())
    engine = lock['classpath'][0]
    jar = runtime / engine['path']
    require(engine['role'] == 'engine' and engine['path'] == f'lod-game-{commit}.jar'
            and engine['component'] == commit and sha(jar) == engine['sha256'] == header['jar_sha256']
            and sha(lock_path) == header['runtime_lock_sha256'], 'Staged engine or runtime lock differs from BUILD.json')
    catalog = json.loads(CATALOG.read_bytes())
    sources = {}

    def add(path, source, expected=None):
        digest = sha(source)
        require(expected is None or digest == expected, f'Wrong staged hash for {path}')
        rows[path] = dict(path=path, bytes=source.stat().st_size, kind='object', sha256=digest)
        sources[digest] = source

    with zipfile.ZipFile(base_path) as base:
        index = json.loads(base.read('distribution-index.json'))
        require(index['release'] == 'sc-hd-player-v0.1.3-beta', 'Unexpected base release')
        rows = {row['path']: row for row in index['files']}
        old_lock_row = rows['runtime/runtime-lock.json']
        old_lock = json.loads(base.read(object_name(old_lock_row['sha256'])))
        del rows['runtime/' + old_lock['classpath'][0]['path']]
        add('runtime/' + jar.name, jar, engine['sha256'])
        add('runtime/runtime-lock.json', lock_path, header['runtime_lock_sha256'])
        add('runtime/Launch-HDRelease.ps1', TOOL / 'Launch-HDRelease.ps1')
        for entry in lock['classpath'][1:]:
            old = rows['runtime/' + entry['path']]
            require(old['sha256'] == entry['sha256'] and old['bytes'] == entry['bytes'], 'Staged dependency differs from base')
        for path, digest in catalog['assets'].items():
            row = rows.get('runtime/' + path)
            if row is None or row['sha256'] != digest:
                add('runtime/' + path, runtime / path, digest)
        for path, digest in catalog['state_files'].items():
            require(rows['state/' + path]['sha256'] == digest, f'Packaged state file changed: {path}')
        index.update(built_commit=commit, runtime_lock_sha256=header['runtime_lock_sha256'],
                     catalog_sha256=sha(CATALOG), files=list(rows.values()))
        return write_release(output, index, sources, base, VERSION, SUMMARY)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('stage', type=Path)
    parser.add_argument('output', type=Path)
    arguments = parser.parse_args()
    package = build(arguments.base, arguments.stage, arguments.output)
    print(f'{package} ({package.stat().st_size:,} bytes)')
