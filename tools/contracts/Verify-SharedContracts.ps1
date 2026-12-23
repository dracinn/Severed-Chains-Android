#requires -Version 5.1
[CmdletBinding()]
param(
  [string]$RepoRoot,
  [string]$PeerDir,
  [string]$PeerRef
)
$ErrorActionPreference = 'Stop'

if (-not $RepoRoot) {
  $RepoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
} else {
  $RepoRoot = [IO.Path]::GetFullPath($RepoRoot)
}

$manifestPath = Join-Path $RepoRoot 'tools\contracts\shared-contracts-v1.json'
if (-not [IO.File]::Exists($manifestPath)) {
  throw "Missing shared contracts manifest: $manifestPath"
}

$manifest = [IO.File]::ReadAllText($manifestPath, [Text.Encoding]::UTF8) | ConvertFrom-Json
if ($manifest.version -ne 1 -or -not $manifest.files -or $manifest.files.Count -ne 12) {
  throw "Invalid shared contracts manifest: expected version 1 with 12 files."
}

function Get-LfSha256FromBytes([byte[]]$RawBytes) {
  $ms = [IO.MemoryStream]::new($RawBytes.Length)
  try {
    foreach ($b in $RawBytes) {
      if ($b -ne 13) { $ms.WriteByte($b) }
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
      return [BitConverter]::ToString($sha.ComputeHash($ms.ToArray())).Replace('-', '').ToLowerInvariant()
    } finally {
      $sha.Dispose()
    }
  } finally {
    $ms.Dispose()
  }
}

function Get-LfSha256FromFile([string]$Path) {
  if (-not [IO.File]::Exists($Path)) {
    throw "Missing shared contract file: $Path"
  }
  return Get-LfSha256FromBytes ([IO.File]::ReadAllBytes($Path))
}

function Get-GitBlobBytes([string]$Repo, [string]$Ref, [string]$RelPath) {
  $psi = [Diagnostics.ProcessStartInfo]::new('git', "-C `"$Repo`" show `"${Ref}:${RelPath}`"")
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $p = [Diagnostics.Process]::Start($psi)
  $ms = [IO.MemoryStream]::new()
  try {
    $p.StandardOutput.BaseStream.CopyTo($ms)
    $err = $p.StandardError.ReadToEnd()
    $p.WaitForExit()
    if ($p.ExitCode -ne 0) {
      throw "git show ${Ref}:${RelPath} failed: $err"
    }
    return $ms.ToArray()
  } finally {
    $ms.Dispose()
    $p.Dispose()
  }
}

$peerRoot = if ($PeerDir) { [IO.Path]::GetFullPath($PeerDir) } else { $null }
if ($peerRoot -and -not [IO.Directory]::Exists($peerRoot)) {
  throw "Peer directory does not exist: $peerRoot"
}

foreach ($entry in $manifest.files) {
  $rel = [string]$entry.path
  $expected = [string]$entry.sha256
  if (-not $rel -or $expected -cnotmatch '^[0-9a-f]{64}$') {
    throw "Malformed manifest entry: $rel"
  }
  $localPath = Join-Path $RepoRoot ($rel -replace '/', '\')
  $localSha = Get-LfSha256FromFile $localPath
  if ($localSha -cne $expected) {
    throw "Shared contract hash mismatch in $RepoRoot for ${rel}: expected $expected, actual $localSha"
  }
  if ($peerRoot) {
    $peerPath = Join-Path $peerRoot ($rel -replace '/', '\')
    $peerSha = Get-LfSha256FromFile $peerPath
    if ($peerSha -cne $expected) {
      throw "Peer contract mismatch in $peerRoot for ${rel}: expected $expected, actual $peerSha"
    }
  }
  if ($PeerRef) {
    $gitBytes = Get-GitBlobBytes $RepoRoot $PeerRef $rel
    $gitSha = Get-LfSha256FromBytes $gitBytes
    if ($gitSha -cne $expected) {
      throw "Git ref $PeerRef contract mismatch for ${rel}: expected $expected, actual $gitSha"
    }
  }
}

Write-Output "SHARED_CONTRACTS_VERIFIED=$($manifest.files.Count)/12"
