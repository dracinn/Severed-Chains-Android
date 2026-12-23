#requires -Version 5.1
$ErrorActionPreference = 'Stop'
try {
  $control = Join-Path $PSScriptRoot '.hd-control'
  $active = [IO.File]::ReadAllText((Join-Path $control 'active.json'),[Text.Encoding]::UTF8) | ConvertFrom-Json
  if ($active.index -cnotmatch '^[0-9a-f]{64}$') { throw 'Invalid active Player receipt.' }
  $manager = Join-Path $control "media/$($active.index)/Release-Manager.ps1"
  for ($path = $manager; $path; $path = [IO.Path]::GetDirectoryName($path)) {
    if ([IO.File]::GetAttributes($path) -band [IO.FileAttributes]::ReparsePoint) {
      throw "The installed Player manager uses an unsupported reparse point: $path"
    }
  }
  $ps51 = Join-Path $PSHOME 'powershell.exe'
  & $ps51 -NoProfile -ExecutionPolicy Bypass -File $manager -InstallRoot $PSScriptRoot @args
  exit $LASTEXITCODE
} catch {
  [Console]::Error.WriteLine("LOD HD Player: $($_.Exception.Message)")
  exit 2
}
