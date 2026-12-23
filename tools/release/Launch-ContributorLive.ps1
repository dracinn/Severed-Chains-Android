#requires -Version 5.1
<#
.SYNOPSIS
  Explicit contributor Live Game launcher for Legend of Dragoon HD Remaster (M3-4B.1).
.DESCRIPTION
  Starts a separate contributor runtime against approved HD assets, user-local extracted NTSC-U
  retail files, and an isolated writable contributor state directory, with the loopback-only
  development bridge explicitly enabled (-Ddevbridge.enable=true).
  Ordinary Player launches (Launch-HDRelease.ps1) are untouched and keep the bridge disabled.
#>
[CmdletBinding()]
param(
  [Parameter(Mandatory)][string]$JavaHome,
  [Parameter(Mandatory)][string]$PackageRoot,
  [Parameter(Mandatory)][string]$State,
  [Parameter(Mandatory)][string]$RetailFiles,
  [string]$EngineJar,
  [string]$CorrectionsDir,
  [string]$SessionFile,
  [string]$EngineId = 'm3-4b-contributor',
  # HD assets of a separately installed Player runtime (published v0.2 companion behaviour).
  [string]$HdAssets,
  [ValidateNotNullOrEmpty()][string]$SceneryPack,
  [switch]$Native,
  [switch]$DisableSessionRegistry,
  [switch]$VerifyOnly,
  [switch]$HdPropRootLighting
)
$ErrorActionPreference = 'Stop'
if ($Native -and $SceneryPack) { throw '-SceneryPack requires HD mode.' }
if ($Native -and $HdPropRootLighting) { throw '-HdPropRootLighting requires HD mode.' }
Add-Type -AssemblyName System.IO.Compression

function Get-OrdinaryPath([string]$InputPath, [bool]$Directory) {
  if ($InputPath -match '[\x00-\x1f]' -or ($InputPath -split '[\\/]') -contains '..') {
    throw "Use a path without traversal or control characters: $InputPath"
  }
  $item = Get-Item -LiteralPath $InputPath -Force
  if ($item.PSIsContainer -ne $Directory) { throw "Unexpected file type: $InputPath" }
  $full = $item.FullName
  while ($null -ne $item) {
    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Linked paths are not supported: $($item.FullName)" }
    $item = if ($item.PSIsContainer) { $item.Parent } else { $item.Directory }
  }
  return $full
}

function Get-SceneryArguments([string]$Folder, [string]$ProfileState, [string[]]$OtherRoots, [bool]$IsNative, $Locks = $null, [string]$InspectorClasspath = '', [string]$CatalogPath = '') {
  if ($IsNative) {
    if ($Folder) { throw '-SceneryPack requires HD mode.' }
    return
  }
  $candidate = Join-Path $ProfileState 'scenery.json'
  if (!$Folder -and !(Test-Path -LiteralPath $candidate)) { return }
  # A local profile maps provider-specific subdirectories without redistributing provider data.
  $profile = Get-OrdinaryPath $candidate $false
  $json = [IO.File]::ReadAllText($profile, [Text.UTF8Encoding]::new($false,$true))
  if ($json.TrimStart() -notmatch '^\{') { throw 'Invalid scenery profile. Expected a JSON object.' }
  $settings = $json | ConvertFrom-Json
  if ($settings.PSObject.Properties['schemaVersion']) {
    if ($settings.schemaVersion -isnot [long] -and $settings.schemaVersion -isnot [int] -or $settings.schemaVersion -ne 2) {
      throw 'Unsupported scenery profile version.'
    }
    if ($settings.enabled -isnot [bool]) { throw 'Invalid scenery enabled flag.' }
    if (!$settings.enabled) { return }
    if (!$Folder) {
      if ($settings.packRoot -isnot [string] -or $settings.packRoot -notmatch '^[a-z]:[\\/]') {
        throw 'Select an absolute local scenery pack path.'
      }
      $Folder = $settings.packRoot
    }
    if ($settings.PSObject.Properties['arena']) { throw 'Arena is not supported in a field profile.' }
  } elseif (!$Folder) {
    # Legacy profiles are opt-in through -SceneryPack only.
    return
  }
  $external = Get-OrdinaryPath $Folder $true
  foreach ($other in $OtherRoots) { Assert-Disjoint $external $other }
  $helper = $null
  if ($settings.PSObject.Properties['schemaVersion'] -and $settings.PSObject.Properties['modules']) {
    $helper = Get-OrdinaryPath (Join-Path $PSScriptRoot 'Scenery-Configuration.ps1') $false
    . $helper
    $activeLocks = $Locks
    if ($null -eq $activeLocks) { $activeLocks = $sceneryLocks }
    $settings = Get-ScenerySelection $settings $external $ProfileState $javaRoot $activeLocks $InspectorClasspath $CatalogPath
    if (!$settings.modules.Count) { return }
  }
  function Format-SceneryPath([string]$Property, [string]$Value) {
    if ($Value -match '[^\x20-\x7e]') {
      $Value = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Value))
      $Property = 'scenery.utf8.' + $Property
    }
    return '"-D' + $Property + '=' + $Value + '"'
  }
  $argsOut = [Collections.Generic.List[string]]::new()
  foreach ($key in 'disc1','later','arena') {
    $prop = $settings.PSObject.Properties[$key]
    if ($null -eq $prop) { continue }
    $leaf = $prop.Value
    if ($leaf -isnot [string] -or $leaf -notmatch '^[^\\/:*?"<>|\x00-\x1f]+$' -or $leaf -match '[. ]$') {
      throw "Expected a single directory name for $key in the scenery profile."
    }
    $path = Get-OrdinaryPath (Join-Path $external $leaf) $true
    $argsOut.Add((Format-SceneryPath ($key + '.textures') $path))
  }
  if ($settings.modules) {
    $ids = @()
    foreach ($module in $settings.modules) {
      $id = $module.id
      $relative = $module.file
      if ($id -isnot [string] -or $id -cnotmatch '\A[a-z][a-z0-9_]*\z' -or $ids -contains $id) {
        throw 'Expected unique lowercase scenery module IDs.'
      }
      if ($relative -isnot [string] -or $relative -notmatch '\A[^\\/:*?"<>|\x00-\x1f]+[\\/][^\\/:*?"<>|\x00-\x1f]+\.jar\z') {
        throw 'Select an individual module within an external scenery subdirectory.'
      }
      $file = Get-OrdinaryPath (Join-Path $external $relative) $false
      if (!$file.StartsWith($external.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'The selected module is outside the scenery root.'
      }
      # The catalog reader hashes and holds the exact selected files until Java exits.
      $shaProp = if (!$helper) { $module.PSObject.Properties['sha256'] }
      if ($null -ne $shaProp) {
        $expectedSha = $shaProp.Value
        if ($expectedSha -isnot [string] -or $expectedSha -cnotmatch '\A[0-9a-f]{64}\z') {
          throw "Expected a 64-character lowercase SHA-256 fingerprint for scenery module $id."
        }
        $sha = [Security.Cryptography.SHA256]::Create()
        try {
          $stream = [IO.File]::OpenRead($file)
          try { $actualSha = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '').ToLowerInvariant() }
          finally { $stream.Dispose() }
        } finally { $sha.Dispose() }
        if ($actualSha -cne $expectedSha) {
          throw "Scenery module $id SHA-256 mismatch: expected $expectedSha, got $actualSha."
        }
      }
      $ids += $id
      $argsOut.Add((Format-SceneryPath ('scenery.module.' + $id) $file))
    }
    $argsOut.Add('"-Dscenery.managed=' + ($ids -join ',') + '"')
  }
  if ($argsOut.Count -eq 0) {
    throw 'Scenery profile must specify at least one texture root or module.'
  }
  return $argsOut.ToArray()
}

function Assert-Disjoint([string]$Left, [string]$Right) {
  $a = $Left.TrimEnd('\') + '\'
  $b = $Right.TrimEnd('\') + '\'
  if ($a.StartsWith($b, [StringComparison]::OrdinalIgnoreCase) -or $b.StartsWith($a, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Contributor roots overlap: $Left and $Right"
  }
}

function Write-ClasspathJar([string]$Path, [string[]]$Urls) {
  $remaining = 'Class-Path: ' + ($Urls -join ' ')
  $lines = [Collections.Generic.List[string]]::new()
  $lines.Add('Manifest-Version: 1.0')
  while ($remaining.Length -gt 70) {
    $lines.Add($remaining.Substring(0, 70))
    $remaining = ' ' + $remaining.Substring(70)
  }
  $lines.Add($remaining)
  $manifest = [Text.Encoding]::ASCII.GetBytes(($lines -join "`r`n") + "`r`n`r`n")
  $file = [IO.File]::Open($Path, [IO.FileMode]::CreateNew, [IO.FileAccess]::ReadWrite)
  try {
    $zip = [IO.Compression.ZipArchive]::new($file, [IO.Compression.ZipArchiveMode]::Create, $true)
    try {
      $stream = $zip.CreateEntry('META-INF/MANIFEST.MF').Open()
      try { $stream.Write($manifest, 0, $manifest.Length) } finally { $stream.Dispose() }
    } finally { $zip.Dispose() }
  } finally { $file.Dispose() }
}

function Protect-Arg([string]$Value) {
  if ($Value -match '[^\x20-\x7e]') { throw "A launcher argument did not encode as ASCII: $Value" }
  return '"' + $Value.Replace('\', '\\').Replace('"', '\"') + '"'
}

function Encode-Path([string]$Value) {
  return [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Value))
}

try {
  if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT -or
      [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64' -or ![Environment]::Is64BitProcess) {
    throw 'Use 64-bit Windows PowerShell on Windows x64.'
  }
  Write-Host 'Preparing the contributor runtime...'
  $root = Get-OrdinaryPath $PackageRoot $true
  $stateRoot = Get-OrdinaryPath $State $true
  $javaRoot = Get-OrdinaryPath $JavaHome $true
  $filesRoot = Get-OrdinaryPath $RetailFiles $true
  if ([IO.Path]::GetFileName($filesRoot) -cne 'files') { throw 'Select the extracted directory named files.' }
  $sourceRoot = [IO.Path]::GetDirectoryName($filesRoot)
  Assert-Disjoint $root $stateRoot
  Assert-Disjoint $stateRoot $javaRoot
  Assert-Disjoint $root $sourceRoot
  Assert-Disjoint $stateRoot $sourceRoot
  $payloadRoot = $root
  if ($HdAssets) {
    $payloadRoot = Get-OrdinaryPath $HdAssets $true
    Assert-Disjoint $payloadRoot $stateRoot
    Assert-Disjoint $payloadRoot $sourceRoot
  }

  $java =Get-OrdinaryPath (Join-Path $javaRoot 'bin/java.exe') $false
  $javaRelease = Get-OrdinaryPath (Join-Path $javaRoot 'release') $false
  $javaIdentity = Get-Content -LiteralPath $javaRelease -Raw
  if ($javaIdentity -cnotmatch '(?m)^JAVA_VERSION="25(?:[.+-][^"]*)?"\r?$' -or $javaIdentity -cnotmatch '(?m)^OS_ARCH="(?:amd64|x86_64)"\r?$') {
    throw "Choose a Windows x64 Java 25 installation: $javaRoot"
  }

  $marker = Get-OrdinaryPath (Join-Path $stateRoot '.hd-state-v1') $false
  if ([IO.File]::ReadAllText($marker).Trim() -cne 'sc-hd-m3-2b') { throw "Wrong state directory (missing sc-hd-m3-2b marker): $stateRoot" }
  foreach ($name in 'files', 'isos') {
    if (Test-Path -LiteralPath (Join-Path $stateRoot $name)) { throw "Move $name outside the contributor state directory before launching." }
  }

  $urls = [Collections.Generic.List[string]]::new()
  if ($EngineJar) {
    $engPath = Get-OrdinaryPath $EngineJar $false
    $urls.Add([Uri]::new($engPath).AbsoluteUri)
  } else {
    $defaultEng = @(Get-ChildItem -LiteralPath $root -Filter 'lod-game-*.jar' -File | Sort-Object Name)
    if ($defaultEng.Count -ne 1) { throw "Expected exactly one lod-game-*.jar in $root, or pass -EngineJar." }
    $urls.Add([Uri]::new((Get-OrdinaryPath $defaultEng[0].FullName $false)).AbsoluteUri)
  }
  $libDir = Get-OrdinaryPath (Join-Path $root 'lib') $true
  foreach ($jar in (Get-ChildItem -LiteralPath $libDir -Filter '*.jar' -File | Sort-Object Name)) {
    $urls.Add([Uri]::new((Get-OrdinaryPath $jar.FullName $false)).AbsoluteUri)
  }

  $scratch = Join-Path $stateRoot '.launch'
  if (!(Test-Path -LiteralPath $scratch)) { [void][IO.Directory]::CreateDirectory($scratch) }
  $scratch = Get-OrdinaryPath $scratch $true
  $sessionOut = if ($SessionFile) { $SessionFile } else { Join-Path $scratch 'live-session.json' }
  $sessionParent = [IO.Path]::GetDirectoryName($sessionOut)
  if ($sessionParent -and !(Test-Path -LiteralPath $sessionParent)) { [void][IO.Directory]::CreateDirectory($sessionParent) }
  Assert-Disjoint $sessionParent $sourceRoot

  $corrProps = [Collections.Generic.List[string]]::new()
  if ($CorrectionsDir) {
    $corrRoot = Get-OrdinaryPath $CorrectionsDir $true
    $corrProps.Add("-Drelease.correctionsDir=$corrRoot")
  }

  $lockPath = Join-Path $scratch 'contributor-session.lock'
  if (Test-Path -LiteralPath $lockPath) { [void](Get-OrdinaryPath $lockPath $false) }
  try {
    $session = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
  } catch {
    $cause = $_.Exception.GetBaseException()
    if ($cause -is [IO.IOException] -and ($cause.HResult -band 0xffff) -in 32,33) {
      throw 'Another contributor game session may still be running. Close that game and its launcher, then try again.'
    }
    throw
  }
  $externalTemp = $null
  try {
    $temp = Join-Path $scratch 'tmp'
    $javaTemp = '.launch/tmp'
    if ($temp -match '[^\x20-\x7e]') {
      # JNA and LWJGL can fail to load DLLs extracted to paths outside the Windows code page.
      $parent = Get-OrdinaryPath ([IO.Path]::GetTempPath()) $true
      $asciiParent = $parent
      if ($asciiParent -match '[^\x20-\x7e]') {
        # An accented account name puts TEMP itself outside ASCII. Windows' short name is the same private folder.
        $asciiParent = (New-Object -ComObject Scripting.FileSystemObject).GetFolder($parent).ShortPath
        if (!$asciiParent -or $asciiParent -match '[^\x20-\x7e]') {
          throw 'Set TEMP to a writable folder with an ASCII path before launching from this directory.'
        }
      }
      Assert-Disjoint $parent $root
      Assert-Disjoint $parent $stateRoot
      $externalTemp = Join-Path $asciiParent ('lod-hd-' + [Guid]::NewGuid().ToString('N'))
      $temp = $externalTemp
      $javaTemp = $externalTemp
    }
    if (!(Test-Path -LiteralPath $temp)) { [void][IO.Directory]::CreateDirectory($temp) }
    $temp = Get-OrdinaryPath $temp $true
    $nonce = [Guid]::NewGuid().ToString('N')
    $classpath = ".launch/classpath-$nonce.jar"
    $argfile = ".launch/java-$nonce.args"
    $classpathPath = Join-Path $stateRoot $classpath
    $argfilePath = Join-Path $stateRoot $argfile
    try {
      Write-ClasspathJar $classpathPath $urls.ToArray()
      $arguments = [Collections.Generic.List[string]]::new()
      foreach ($a in @(
        '--add-opens=java.base/java.util=ALL-UNNAMED',
        '--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED',
        '--enable-native-access=ALL-UNNAMED',
        '-Djoml.nounsafe=true',
        '-Xmx3g',
        "-Djava.io.tmpdir=$javaTemp",
        '-Ddevbridge.enable=true',
        "-Ddevbridge.sessionFile=$sessionOut",
        "-Ddevbridge.engineId=$EngineId"
      )) { $arguments.Add($a) }
      if ($DisableSessionRegistry) { $arguments.Add('-Ddevbridge.registryDir=off') }
      if ($HdPropRootLighting) {
        $arguments.Add('-Dhd.lighting.propPartRotation=false')
        Write-Host 'HD rigid-prop root-lighting fallback enabled.'
      }
      foreach ($cp in $corrProps) { $arguments.Add($cp) }
      foreach ($a in @(
        '-cp', $classpath,
        'legend.game.release.ReleaseRuntime',
        (Encode-Path $payloadRoot),
        (Encode-Path $stateRoot),
        (Encode-Path $filesRoot),
        $(if ($Native) { 'native' } else { 'hd' })
      )) { $arguments.Add($a) }
      if ($VerifyOnly) { $arguments.Add('--verify-only') }

      $argstream = [IO.File]::Open($argfilePath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
      try {
        $encoded = [Text.Encoding]::ASCII.GetBytes((($arguments | ForEach-Object { Protect-Arg $_ }) -join "`n") + "`n")
        $argstream.Write($encoded, 0, $encoded.Length)
      } finally { $argstream.Dispose() }

      Write-Host "Contributor Live Game session file: $sessionOut"
      if ($corrProps.Count -gt 0) {
        Write-Host "Correction discovery: configured corrections directory ($corrRoot). Validation and replay are performed by the game."
      }

      $start = [Diagnostics.ProcessStartInfo]::new($java)
      $start.UseShellExecute = $false
      $start.WorkingDirectory = $stateRoot
      foreach ($key in 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH') { $start.EnvironmentVariables.Remove($key) }
      $start.EnvironmentVariables['TEMP'] = $(if ($externalTemp) { $externalTemp } else { $temp })
      $start.EnvironmentVariables['TMP'] = $(if ($externalTemp) { $externalTemp } else { $temp })
      $start.Arguments = '@' + $argfile
      $sceneryLocks = [Collections.Generic.List[IO.FileStream]]::new()
      if ($SceneryPack -or (!$Native -and !$VerifyOnly)) {
        # Keep both the process arguments and generated argfile ASCII on Windows.
        $sceneryInspectorCp = if ($EngineJar) { $EngineJar } else { '' }
        $extra = @(Get-SceneryArguments $SceneryPack $stateRoot @($stateRoot,$sourceRoot,$root,$payloadRoot,$javaRoot) $Native.IsPresent $sceneryLocks $sceneryInspectorCp '')
        if ($extra.Count) { $start.Arguments = ($extra -join ' ') + ' ' + $start.Arguments }
      }
      $process = [Diagnostics.Process]::Start($start)
      try { $process.WaitForExit(); $exitCode = $process.ExitCode } finally { $process.Dispose() }
      if ($exitCode -ne 0) { throw "Java exited $exitCode. Review the preflight message or debug.log in $stateRoot." }
    } finally {
      foreach ($handle in $sceneryLocks) { $handle.Dispose() }
      if ([IO.File]::Exists($argfilePath)) { [IO.File]::Delete($argfilePath) }
      if ([IO.File]::Exists($classpathPath)) { [IO.File]::Delete($classpathPath) }
    }
  } finally {
    try {
      if ($externalTemp -and [IO.Directory]::Exists($externalTemp)) {
        $cleanup = Get-OrdinaryPath $externalTemp $true
        if ([IO.Path]::GetDirectoryName($cleanup) -ieq $parent -and [IO.Path]::GetFileName($cleanup) -match '^lod-hd-[0-9a-f]{32}$') {
          Remove-Item -LiteralPath $cleanup -Recurse -Force
        }
      }
    } finally { $session.Dispose() }
  }
} catch {
  [Console]::Error.WriteLine("LOD HD Contributor Live launcher failure: $($_.Exception.Message)")
  exit 2
}
