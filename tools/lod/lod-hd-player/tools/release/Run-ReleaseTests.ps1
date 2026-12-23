#requires -Version 5.1
<#
.SYNOPSIS
  Runs the Player releaseInfrastructureTest with its six -Dm32b.* qualification inputs.
.DESCRIPTION
  Needs a staged Player test build (stage_player_v016.py output with 'runtime' and 'state' folders)
  and your own extracted retail game files. Nothing here is available on a bare clone; see RUNNERS.md.
.PARAMETER Build        Staged test build folder. Provides m32b.package (<Build>\runtime), m32b.state (<Build>\state)
                        and m32b.runtimeLock (SHA-256 of <Build>\runtime\runtime-lock.json).
.PARAMETER RetailFiles  Extracted retail 'files' folder (m32b.retail). Its Dart combat model must match the pinned hash.
.PARAMETER DevelopmentFiles  Read-only extracted 'files' folder of an existing installation (m32b.development). Never written.
.PARAMETER JavaHome     JDK 25 folder (m32b.java). Defaults to $env:JAVA_HOME.
.PARAMETER EngineRoot   Repository root to test. Defaults to the repository containing this script.
.PARAMETER Log          Log file. Defaults to <EngineRoot>\build\release-tests.log.
.PARAMETER Online       Allow Gradle to use the network (default is --offline).
#>
param(
  [Parameter(Mandatory)][string]$Build,
  [Parameter(Mandatory)][string]$RetailFiles,
  [Parameter(Mandatory)][string]$DevelopmentFiles,
  [string]$JavaHome = $env:JAVA_HOME,
  [string]$EngineRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
  [string]$Log,
  [switch]$Online
)
$ErrorActionPreference = 'Stop'

# A JDK 25 folder: needs bin\java.exe and bin\javac.exe, and its 'release' file (when present) must say version 25.
function Assert-Jdk25([string]$Home_) {
  foreach ($exe in 'java.exe', 'javac.exe') {
    if (-not (Test-Path -LiteralPath (Join-Path $Home_ "bin\$exe") -PathType Leaf)) { throw "-JavaHome is not a JDK (missing bin\$exe): $Home_" }
  }
  $releaseFile = Join-Path $Home_ 'release'
  if (Test-Path -LiteralPath $releaseFile -PathType Leaf) {
    $line = Get-Content -LiteralPath $releaseFile | Where-Object { $_ -match '^JAVA_VERSION=' } | Select-Object -First 1
    if ($line -and $line -notmatch '^JAVA_VERSION="25(\.|")') { throw "-JavaHome is not JDK 25 ($line): $Home_" }
  }
}
if (-not $JavaHome) { throw 'Set -JavaHome or JAVA_HOME to a JDK 25 folder.' }
$jdk = (Resolve-Path -LiteralPath $JavaHome).Path
Assert-Jdk25 $jdk
$env:JAVA_HOME = $jdk

# Same pin the product uses for a qualified retail extraction (RetailNativeProfile): Dart's combat model.
$qualifiedDartSha = 'c8b7ebc75104ccc9fe00f38f51a044b90bdf45fff33d41980f520a41754e30be'
$retail = (Resolve-Path -LiteralPath $RetailFiles).Path
$dartCombat = Join-Path $retail 'characters\dart\models\combat\32'
if (-not (Test-Path -LiteralPath $dartCombat -PathType Leaf)) { throw "Not a retail files folder (missing characters\dart\models\combat\32): $retail" }
if ((Get-FileHash -LiteralPath $dartCombat -Algorithm SHA256).Hash.ToLowerInvariant() -ne $qualifiedDartSha) {
  throw "Retail files are not the qualified extraction (Dart combat model hash differs): $retail"
}
$development = (Resolve-Path -LiteralPath $DevelopmentFiles).Path
$package = (Resolve-Path -LiteralPath (Join-Path $Build 'runtime')).Path
$state = (Resolve-Path -LiteralPath (Join-Path $Build 'state')).Path
$lock = (Get-FileHash -LiteralPath (Join-Path $package 'runtime-lock.json') -Algorithm SHA256).Hash.ToLowerInvariant()
function Encode([string]$v) { [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($v)) }

$root = (Resolve-Path -LiteralPath $EngineRoot).Path
if (-not $Log) { New-Item -ItemType Directory -Force -Path (Join-Path $root 'build') | Out-Null; $Log = Join-Path $root 'build\release-tests.log' }
$gradleArgs = @('--no-daemon', '--console=plain')
if (-not $Online) { $gradleArgs = @('--offline') + $gradleArgs }

Set-Location -LiteralPath $root
& .\gradlew.bat @gradleArgs releaseInfrastructureTest `
  "-Dm32b.package=$(Encode $package)" "-Dm32b.state=$(Encode $state)" "-Dm32b.retail=$(Encode $retail)" `
  "-Dm32b.java=$(Encode $jdk)" "-Dm32b.development=$(Encode $development)" "-Dm32b.runtimeLock=$lock" *> $Log
$rc = $LASTEXITCODE
Get-Content -LiteralPath $Log | Select-String -Pattern ' (FAILED|SKIPPED)$|BUILD (SUCCESSFUL|FAILED)'
"EXIT=$rc (log: $Log)"
exit $rc
