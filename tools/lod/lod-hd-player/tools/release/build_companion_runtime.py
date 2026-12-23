"""Build the LOD Character Studio companion game runtime from the established Player installer and launchers.

The companion carries the v0.4.0 Engine, its locked libraries and the writable state template. It carries no HD
character assets and no game data: HD assets stay in the user's installed v0.1.6-beta Player. The published
Player is only read. Setup copies user data from a v0.3.3, v0.3.2, v0.3.1 or v0.3 companion and only reads that installation.
"""

import argparse
import json
from pathlib import Path
import re
import shutil
import zipfile

import build_private_distribution as player
from stage_player_v016 import jar_commit

RELEASE = 'sc-hd-studio-companion-v0.4.0'
TOOL = Path(__file__).resolve().parent
REPO = TOOL.parents[1]
COMMANDS = [('Setup', 'Setup'), ('Play HD', 'PlayHD'), ('Play Native', 'PlayNative'), ('Live Game', 'LiveGame'),
            ('Repair or Verify', 'Verify'), ('Uninstall', 'Uninstall')]

# Side-by-side upgrade: an earlier (v0.3.3, v0.3.2, v0.3.1 or v0.3) companion is only read. Nothing in it is moved, changed or removed.
UPGRADE_FUNCTIONS = r'''function Get-PreviousCompanion([string]$Requested, [string]$Root) {
  # Newest first, so the user's most recent data is the one carried over.
  $candidates = if ($Requested) { @($Requested) } else {
    @((Join-Path $env:LOCALAPPDATA 'LOD HD Studio Companion 0.3.3'), (Join-Path $env:LOCALAPPDATA 'LOD HD Studio Companion 0.3.2'), (Join-Path $env:LOCALAPPDATA 'LOD HD Studio Companion 0.3.1'), (Join-Path $env:LOCALAPPDATA 'LOD HD Studio Companion'))
  }
  foreach ($candidate in $candidates) {
    $identity = Join-Path $candidate '.hd-control\identity'
    if (![IO.File]::Exists($identity) -or @('sc-hd-studio-companion-v0.3.3','sc-hd-studio-companion-v0.3.2','sc-hd-studio-companion-v0.3.1','sc-hd-studio-companion-v0.3') -cnotcontains [IO.File]::ReadAllText($identity)) { continue }
    $full = Get-Ordinary $candidate
    Assert-Separate $Root $full
    return $full
  }
  if ($Requested) { throw "No earlier companion installation is at: $Requested" }
  return ''
}

function Copy-UserData([string]$Previous, [string]$Root) {
  $oldState = Get-Ordinary (Join-Path $Previous 'state')
  $held = [Collections.Generic.List[object]]::new()
  try {
    foreach ($name in 'session.lock','contributor-session.lock') {
      $path = Join-Path $oldState ".launch\$name"
      if ([IO.File]::Exists($path)) {
        try { $held.Add([IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::None)) }
        catch { throw 'Close the earlier companion game, then run Setup again.' }
      }
    }
    $sources = [Collections.Generic.List[string]]::new()
    foreach ($name in 'config.conf','corrections.disabled') {
      $path = Join-Path $oldState $name
      if ([IO.File]::Exists($path)) { $sources.Add($path) }
    }
    foreach ($name in 'saves','corrections','user-packages','mods') {
      $folder = Join-Path $oldState $name
      if (![IO.Directory]::Exists($folder)) { continue }
      foreach ($item in Get-ChildItem -LiteralPath $folder -Recurse -Force) {
        [void](Get-Ordinary $item.FullName)
        if (!$item.PSIsContainer -and $item.Name -notmatch '(\.lock|\.publish-lock|-draw-v1\.txt)$') { $sources.Add($item.FullName) }
      }
    }
    $copied = 0
    $kept = 0
    foreach ($from in $sources) {
      $from = Get-Ordinary $from
      $relative = $from.Substring($oldState.TrimEnd('\').Length + 1).Replace('\','/')
      $to = Get-Member $Root "state/$relative"
      if ([IO.File]::Exists($to)) {
        if ((Get-Sha $from) -cne (Get-Sha $to)) { $kept++; Write-Host "Kept the file already in the new installation: $to" }
        continue
      }
      [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($to))
      [IO.File]::Copy($from,$to,$false)
      if ((Get-Sha $from) -cne (Get-Sha $to)) { throw "Copy failed integrity verification: $to" }
      $copied++
    }
    Write-Host "Copied $copied of your files from the earlier companion ($kept left as they were). That installation was not changed."
  } finally {
    foreach ($stream in $held) { $stream.Dispose() }
  }
}

'''

UPGRADE_DEFAULTS = r'''    $previousRoot = ''
    if (!$receipt -and !$NoUpgrade) { $previousRoot = Get-PreviousCompanion $UpgradeFrom $root }
    if ($previousRoot) {
      Write-Host "Found your earlier companion at $previousRoot. Your saves, corrections, packages and settings will be copied."
      $previousState = Join-Path $previousRoot 'state'
      if (!$LocalSupport -and [IO.File]::Exists((Join-Path $previousState 'gfx\intro.mp4')) -and
          [IO.File]::Exists((Join-Path $previousState 'patches\replacements\chester.tim'))) { $LocalSupport = $previousState }
      $record = Join-Path $previousRoot '.hd-control\active.json'
      if ([IO.File]::Exists($record)) {
        $old = [IO.File]::ReadAllText((Get-Ordinary $record), $utf8) | ConvertFrom-Json
        if (!$JavaHome -and $old.java -and [IO.Directory]::Exists($old.java)) { $JavaHome = $old.java }
        if (!$RetailFiles -and !$DiscImages -and !$DiscFolder -and $old.native -and [IO.Directory]::Exists($old.native)) { $RetailFiles = $old.native }
      }
    }
'''

# Each pair must match the Player manager template exactly once, so a changed template stops the build.
MANAGER = [
    ("ValidateSet('Setup','PlayHD','PlayNative','Verify',", "ValidateSet('Setup','PlayHD','PlayNative','LiveGame','Verify',"),
    ("Join-Path $env:LOCALAPPDATA 'LOD HD Player Beta'),", "Join-Path $env:LOCALAPPDATA 'LOD HD Studio Companion 0.4.0'),"),
    ("  [switch]$VerifyOnly\n)", "  [string]$HdAssets,\n  [switch]$NativeOnly,\n  [string]$UpgradeFrom,\n  [switch]$NoUpgrade,\n  [switch]$VerifyOnly\n)"),
    ("$releaseId = 'sc-hd-player-v0.1.1-beta'", f"$releaseId = '{RELEASE}'"),
    ("'Play Native.cmd','Repair or Verify.cmd'", "'Play Native.cmd','Live Game.cmd','Repair or Verify.cmd'"),
    ("Restore it from the matching Player download.", "Restore it from the matching companion download."),
    ("    foreach ($entry in $index.files) {\n      if ($entry.kind -cne 'local') { continue }",
     """    if ($NativeOnly -and $HdAssets) { throw 'Use HdAssets or NativeOnly, not both.' }
    if (!$NativeOnly -and !$HdAssets -and $receipt) { $HdAssets = $receipt.hdassets }
    if (!$NativeOnly -and !$HdAssets -and !$receipt) {
      $detected = Join-Path $env:LOCALAPPDATA 'LOD HD Player\\runtime'
      if ([IO.Directory]::Exists((Join-Path $detected 'assets'))) {
        $answer = (Read-Host "HD assets: press Enter to use $detected, type another v0.1.6-beta runtime folder, or N for Native only").Trim().Trim('"')
        $HdAssets = if (!$answer) { $detected } elseif ($answer -ine 'N') { $answer } else { '' }
      } else {
        $HdAssets = (Read-Host 'Runtime folder of your installed LOD HD Player v0.1.6-beta, or Enter for Native only').Trim().Trim('"')
      }
    }
    $assets = ''
    if ($HdAssets) {
      $assets = Get-Ordinary $HdAssets
      Assert-Separate $root $assets
      if (![IO.Directory]::Exists($assets)) { throw 'Select the runtime folder of the installed Player.' }
    }
    foreach ($entry in $index.files) {
      if ($entry.kind -cne 'local') { continue }"""),
    ("Invoke-Release $index $root $jdk @{RetailFiles=$RetailFiles; VerifyOnly=$true}",
     """try { Invoke-Release $index $root $jdk @{RetailFiles=$RetailFiles; VerifyOnly=$true; Native=!$assets; HdAssets=$assets} }
        catch {
          if ($assets) { Write-Host 'HD assets must come from LOD HD Player v0.1.6-beta. Assets of other Player versions are not accepted.' }
          throw
        }"""),
    ("java=$jdk;native=$RetailFiles}", "java=$jdk;native=$RetailFiles;hdassets=$assets}"),
    ('Write-Host "Player installed at: $root"', 'Write-Host "Studio companion installed at: $root"'),
    ("      $mode = @{RetailFiles=$native; VerifyOnly=($VerifyOnly -or $Action -eq 'Verify'); Native=($Action -eq 'PlayNative')}\n",
     """      $assets = [string]$receipt.hdassets
      if ($Action -eq 'PlayHD' -and !$assets) { throw 'HD play needs the installed Player v0.1.6-beta assets. Run Setup again with -HdAssets.' }
      $useNative = $Action -eq 'PlayNative' -or !$assets
      $mode = @{RetailFiles=$native; VerifyOnly=($VerifyOnly -or $Action -eq 'Verify'); Native=$useNative; HdAssets=$assets}
"""),
    ("    'Uninstall' {\n",
     """    'LiveGame' {
      $jdk = Get-Ordinary $receipt.java
      $native = Get-Ordinary $receipt.native
      Assert-Separate $root $jdk
      Assert-Separate $root ([IO.Path]::GetDirectoryName($native))
      foreach ($entry in $index.files) {
        if ($entry.path -cmatch '^runtime/' -and !(Test-Exact (Get-Member $root $entry.path) $entry)) {
          throw "A runtime file is missing or changed. Run Repair: $($entry.path)"
        }
      }
      $state = Join-Path $root 'state'
      $live = @{JavaHome=$jdk; PackageRoot=(Join-Path $root 'runtime'); State=$state; RetailFiles=$native
                EngineId=$index.built_commit; VerifyOnly=$VerifyOnly}
      if ($receipt.hdassets) { $live.HdAssets = [string]$receipt.hdassets } else { $live.Native = $true }
      $corrections = Join-Path $state 'corrections'
      if (Test-Path -LiteralPath $corrections -PathType Container) { $live.CorrectionsDir = $corrections }
      $global:LASTEXITCODE = 0
      & (Join-Path $root 'runtime/Launch-ContributorLive.ps1') @live
      if ($LASTEXITCODE -ne 0) { throw "Live Game launcher exited $LASTEXITCODE." }
      break
    }
    'Uninstall' {
"""),
    ('"LOD HD Player: $($_.Exception.Message)"', '"Studio companion: $($_.Exception.Message)"'),
    ("$zip = $null\n$mediaStream = $null\n", UPGRADE_FUNCTIONS + "$zip = $null\n$mediaStream = $null\n"),
    ("    if (!$LocalSupport -and !$receipt) { $LocalSupport = Read-RequiredPath 'Folder containing Severed Chains 3.0.0' }\n",
     UPGRADE_DEFAULTS + "    if (!$LocalSupport -and !$receipt) { $LocalSupport = Read-RequiredPath 'Folder containing Severed Chains 3.0.0' }\n"),
    ("      $owned = @(Install-Managed $index $root $control $media $members $support $receipt)\n",
     "      $owned = @(Install-Managed $index $root $control $media $members $support $receipt)\n"
     "      if ($previousRoot) { Copy-UserData $previousRoot $root }\n"),
]


def manager_script(pin):
    text = (TOOL / 'Release-Manager.ps1.in').read_text(encoding='utf-8')
    for old, new in MANAGER:
        player.require(text.count(old) == 1, f'Manager template changed near: {old[:60]!r}')
        text = text.replace(old, new)
    player.require(text.count('@INDEX_SHA256@') == 1, 'Release bootstrap pin slot changed')
    return text.replace('@INDEX_SHA256@', pin).encode('utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--engine-jar', type=Path, required=True, help='lod-game-<commit>.jar built from this checkout')
    parser.add_argument('--runtime', type=Path, required=True, help='qualified runtime with runtime-lock.json and lib')
    parser.add_argument('--player-zip', type=Path, required=True, help='published v0.1.6-beta Player ZIP (state files)')
    parser.add_argument('--output', type=Path, required=True, help='new ZIP to create')
    args = parser.parse_args()
    player.require(not args.output.exists(), f'Output already exists: {args.output}')
    commit = re.fullmatch(r'lod-game-([0-9a-f]{40})\.jar', args.engine_jar.name)
    player.require(commit is not None, 'Name the engine JAR lod-game-<40 hex commit>.jar')
    commit = commit.group(1)
    player.require(jar_commit(args.engine_jar) == commit, 'The engine JAR was not built from the commit in its name')

    catalog_path = REPO / player.CATALOG
    catalog = player.read(catalog_path)
    records, objects, notices, nested = [], {}, [], []

    def add(path, data, expected=None):
        player.safe(path)
        player.require(not player.BLOCKED.search(path), f'Excluded object {path}')
        checksum = player.sha(data)
        player.require(expected is None or checksum == expected, f'Input changed: {path}')
        records.append({'path': path, 'sha256': checksum, 'bytes': len(data), 'kind': 'object'})
        objects.setdefault(checksum, data)

    with zipfile.ZipFile(args.player_zip) as published:
        for path, checksum in catalog['state_files'].items():
            if path in player.HELD:
                records.append({'path': 'state/' + path, 'sha256': checksum, 'bytes': player.HELD[path], 'kind': 'local'})
            else:
                add('state/' + path, published.read(f'objects/sha256/{checksum[:2]}/{checksum}'), checksum)
    add('state/.hd-state-v1', b'sc-hd-m3-2b\n')

    reference = json.loads((args.runtime / 'runtime-lock.json').read_bytes().decode('utf-8-sig'))
    classpath = [{'role': 'engine', 'component': commit, 'file': args.engine_jar.name,
                  'bytes': args.engine_jar.stat().st_size, 'sha256': player.sha(args.engine_jar), 'path': args.engine_jar.name}]
    classpath += [row for row in reference['classpath'] if row['role'] == 'runtime']
    for row in classpath:
        source = args.engine_jar if row['role'] == 'engine' else args.runtime / row['path']
        player.inspect_zip(source, source.name, notices, nested)
        add('runtime/' + row['path'], source.read_bytes(), row['sha256'])
    lock = player.encoded({'schema': 'sc-hd-m3-2b-runtime-lock-v1', 'java_feature': 25, 'arch': 'windows-x64',
                           'classpath': classpath})
    add('runtime/runtime-lock.json', lock)
    for name in ['Launch-HDRelease.ps1', 'Launch-ContributorLive.ps1']:
        add('runtime/' + name, (TOOL / name).read_bytes())
    for name in ['LICENSE', 'CREDITS', 'credits.txt']:
        add('runtime/notices/upstream-' + name, (REPO / name).read_bytes())
    supplied = sorted((TOOL / 'third-party-notices').iterdir(), key=lambda path: path.name)
    player.require(any(path.name == 'THIRD-PARTY-NOTICES.txt' for path in supplied), 'Third-party notices missing')
    for source in supplied:
        add('runtime/notices/' + source.name, source.read_bytes().replace(b'\r\n', b'\n'))
    notice_index = []
    for number, (component, member, data) in enumerate(notices, 1):
        name = f'third-party/{number:03d}-{player.sha(data)[:12]}.txt'
        notice_index.append({'component': component, 'member': member, 'path': name, 'sha256': player.sha(data)})
        add('runtime/notices/' + name, data)
    add('runtime/notices/THIRD-PARTY-INDEX.json', player.encoded(notice_index))
    add('runtime/notices/PROJECT.txt', (
        'Unofficial noncommercial Dart Remaster HD companion runtime for LOD Character Studio v0.4.0.\n'
        f'Engine commit {commit}. See the corresponding source projection and the upstream AGPLv3 license.\n'
        'Third-party licences and notices are in this folder; see THIRD-PARTY-NOTICES.txt.\n').encode())

    records.sort(key=lambda row: row['path'].encode('utf-8'))
    index = player.encoded({'schema': 'sc-hd-content-addressed-v1', 'release': RELEASE, 'built_commit': commit,
                            'runtime_lock_sha256': player.sha(lock), 'catalog_sha256': player.sha(catalog_path),
                            'files': records})
    front = {'distribution-index.json': index, 'Release-Manager.ps1': manager_script(player.sha(index)),
             'README.md': (TOOL / 'COMPANION-README.md').read_bytes()}
    for label, action in COMMANDS:
        front[label + '.cmd'] = player.wrapper(action)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.output, 'x', zipfile.ZIP_DEFLATED, compresslevel=6) as bundle:
        for name, data in sorted(front.items()):
            bundle.writestr(player.zip_info(name), data, compresslevel=6)
        for digest, data in sorted(objects.items()):
            bundle.writestr(player.zip_info(f'objects/sha256/{digest[:2]}/{digest}'), data, compresslevel=6)
    with zipfile.ZipFile(args.output) as bundle:
        player.require(bundle.testzip() is None and len(bundle.infolist()) == len(objects) + len(front), 'ZIP verification failed')
    print(f'{args.output} {args.output.stat().st_size:,} bytes {player.sha(args.output)}')
    print(f'engine={commit} lock={player.sha(lock)} index={player.sha(index)} files={len(records)} notices={len(notices)}')


if __name__ == '__main__':
    main()
