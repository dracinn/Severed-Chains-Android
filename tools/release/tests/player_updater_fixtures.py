"""Generate small offline Player releases for Test-PlayerUpdater.ps1."""
import argparse
import json
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from build_player_v014 import object_name, write_release
from build_player_v013 import encoded, sha

LAUNCHER = b"""#requires -Version 5.1
param($JavaHome, $State, $TrustedRuntimeLockSha256, $RetailFiles, [switch]$VerifyOnly, [switch]$Native)
if (!$VerifyOnly) { throw 'Fixture launcher is verification-only.' }
Write-Host 'Fixture runtime verified.'
"""


def fixtures(output):
    initial = {
        'runtime/Launch-HDRelease.ps1': LAUNCHER,
        'runtime/runtime-lock.json': b'{"fixture":true}\n',
        'runtime/replaced.bin': b'original content',
        'runtime/updated-clean.bin': b'original clean content',
        'runtime/removed.bin': b'remove this file',
        'runtime/removed-edited.bin': b'original dropped content',
        'state/.hd-state-v1': b'sc-hd-m3-2b',
        'state/gfx/intro.mp4': b'locally supplied intro',
        'state/log4j2.xml': b'packaged logging',
        'state/gamecontrollerdb.txt': b'packaged controllers',
        'state/patches/changed.txt': b'original patch',
    }
    upgrade = dict(initial)
    upgrade['runtime/HD Backgrounds.cmd'] = (Path(__file__).parents[1] / 'HD Backgrounds.cmd').read_bytes()
    upgrade['runtime/replaced.bin'] = b'new content'
    upgrade['runtime/updated-clean.bin'] = b'new clean content'
    upgrade['runtime/new/deep/added.bin'] = b'new file'
    upgrade['state/patches/changed.txt'] = b'new patch'
    upgrade['state/patches/added/new.txt'] = b'added patch'
    del upgrade['runtime/removed.bin']
    del upgrade['runtime/removed-edited.bin']

    def write(folder, version, mapping):
        rows = [
            dict(path=path, bytes=len(data), sha256=sha(data),
                 kind='local' if path == 'state/gfx/intro.mp4' else 'object')
            for path, data in mapping.items()
        ]
        index = dict(schema='sc-hd-content-addressed-v1',
                     runtime_lock_sha256=sha(mapping['runtime/runtime-lock.json']), files=rows)
        return write_release(output / folder, index, {sha(data): data for data in mapping.values()},
                             None, version, 'Offline upgrade fixture')

    v14 = write('v14', '0.1.4-beta', initial)
    v15 = write('v15', '0.1.5-beta', upgrade)
    write('v16', '0.1.6-beta', dict(upgrade, **{'runtime/new/deep/added.bin': b'v16 content'}))
    for name, asset in (('media14', v14), ('media15', v15)):
        with zipfile.ZipFile(asset) as bundle:
            bundle.extractall(output / name)

    # Fixture an actual legacy manager and receipt format using the production template.
    legacy_media = output / 'legacy-media'
    legacy_media.mkdir()
    from build_player_v014 import TOOL
    legacy = (TOOL / 'Release-Manager.ps1.in').read_bytes()
    rows = [
        dict(path=path, bytes=len(data), sha256=sha(data),
             kind='local' if path == 'state/gfx/intro.mp4' else 'object')
        for path, data in initial.items()
    ]
    index = encoded(dict(schema='sc-hd-content-addressed-v1', release='sc-hd-player-v0.1.3-beta',
                         runtime_lock_sha256=sha(initial['runtime/runtime-lock.json']), files=rows))
    manager = legacy.replace(b'@INDEX_SHA256@', sha(index).encode('ascii'))
    manager = manager.replace(b'sc-hd-player-v0.1.1-beta', b'sc-hd-player-v0.1.3-beta')
    (legacy_media / 'Release-Manager.ps1').write_bytes(manager)
    (legacy_media / 'distribution-index.json').write_bytes(index)
    for row in rows:
        if row['kind'] == 'object':
            path = legacy_media / object_name(row['sha256'])
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(initial[row['path']])

    for name, injection in (
        ('bad-destination', "[IO.File]::WriteAllText((Get-Member $Root 'runtime/replaced.bin'),'bad destination bytes')"),
        ('interrupted', 'Stop-Process -Id $PID -Force'),
        ('bad-index', None),
    ):
        folder = output / name
        folder.mkdir()
        target = folder / v15.name
        with zipfile.ZipFile(v15) as source, zipfile.ZipFile(target, 'x') as outgoing:
            for item in source.infolist():
                data = source.read(item)
                if item.filename == 'Release-Manager.ps1' and injection:
                    old = b'    Assert-Destinations $Index $Root\n    Write-Record $active'
                    assert data.count(old) == 1
                    data = data.replace(old, ('    ' + injection + '\n').encode('ascii') + old)
                if item.filename == 'distribution-index.json' and name == 'bad-index':
                    data += b'\n'
                outgoing.writestr(item, data)
        manifest = json.loads((v15.parent / 'latest.json').read_bytes())
        manifest.update(bytes=target.stat().st_size, sha256=sha(target))
        (folder / 'latest.json').write_bytes(encoded(manifest))

    for name in ('bad-hash', 'bad-host'):
        folder = output / name
        folder.mkdir()
        manifest = json.loads((v15.parent / 'latest.json').read_bytes())
        if name == 'bad-hash':
            tampered = bytearray(v15.read_bytes())
            tampered[len(tampered) // 2] ^= 1
            (folder / v15.name).write_bytes(tampered)
        else:
            manifest['download_url'] = manifest['download_url'].replace('github.com', 'example.invalid')
        (folder / 'latest.json').write_bytes(encoded(manifest))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    fixtures(parser.parse_args().output)
