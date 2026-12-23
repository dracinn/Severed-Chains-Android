#requires -Version 5.1
<#
.SYNOPSIS
  Compiles and runs tools\posestudio\EngineReplayAudit.java against calibrated animation clips.
.DESCRIPTION
  Needs a compiled tree (run 'gradlew jar poseStudioJar poseStudioLibs compileTestJava' first), your own extracted retail
  files, a models folder and calibrated *.anim.json clips. None of those are in the repository; see RUNNERS.md.
.PARAMETER RetailFiles  Extracted retail 'files' folder, passed as -Dposestudio.gameFilesB64. Dart combat model must match the pinned hash.
.PARAMETER ModelsRoot   Folder with the character model families (STUDIO_PARITY_MODELS).
.PARAMETER Clips        One or more calibrated *.anim.json files to replay.
.PARAMETER JavaHome     JDK 25 folder. Defaults to $env:JAVA_HOME.
.PARAMETER EngineRoot   Compiled repository root. Defaults to the repository containing this script.
.PARAMETER OutDir       Work folder for audit classes, temp files and the log. Defaults to <EngineRoot>\build\replay-audit.
.PARAMETER EngineHead   Commit recorded with the result. Defaults to 'git rev-parse HEAD' of EngineRoot.
#>
param(
  [Parameter(Mandatory)][string]$RetailFiles,
  [Parameter(Mandatory)][string]$ModelsRoot,
  [Parameter(Mandatory)][string[]]$Clips,
  [string]$JavaHome = $env:JAVA_HOME,
  [string]$EngineRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path,
  [string]$OutDir,
  [string]$EngineHead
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
$root = (Resolve-Path -LiteralPath $EngineRoot).Path
if (-not $OutDir) { $OutDir = Join-Path $root 'build\replay-audit' }
if (-not $EngineHead) { $EngineHead = (& git -C $root rev-parse HEAD).Trim() }

$qualifiedDartSha = 'c8b7ebc75104ccc9fe00f38f51a044b90bdf45fff33d41980f520a41754e30be'
$retail = (Resolve-Path -LiteralPath $RetailFiles).Path
$dartCombat = Join-Path $retail 'characters\dart\models\combat\32'
if (-not (Test-Path -LiteralPath $dartCombat -PathType Leaf)) { throw "Not a retail files folder (missing characters\dart\models\combat\32): $retail" }
if ((Get-FileHash -LiteralPath $dartCombat -Algorithm SHA256).Hash.ToLowerInvariant() -ne $qualifiedDartSha) {
  throw "Retail files are not the qualified extraction (Dart combat model hash differs): $retail"
}
$clipPaths = @($Clips | ForEach-Object { (Resolve-Path -LiteralPath $_).Path })
$env:STUDIO_PARITY_MODELS = (Resolve-Path -LiteralPath $ModelsRoot).Path

$auditOut = Join-Path $OutDir 'classes'
$javaTmp = Join-Path $OutDir 'java-tmp'
$logPath = Join-Path $OutDir 'replay-audit.log'
New-Item -ItemType Directory -Force -Path $auditOut, $javaTmp | Out-Null

$cp = @(
  $auditOut,
  (Join-Path $root 'build\classes\java\test'),
  (Join-Path $root 'build\classes\java\main'),
  (Join-Path $root 'build\resources\main'),
  (Join-Path $root 'build\posestudio-input\*'),
  (Join-Path $root 'build\libs\libs\*')
) -join ';'
$b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($retail))

$auditJava = Join-Path $root 'tools\posestudio\EngineReplayAudit.java'
Write-Host "Compiling $auditJava"
& (Join-Path $jdk 'bin\javac.exe') -proc:none -cp $cp -d $auditOut $auditJava
if ($LASTEXITCODE -ne 0) { throw "Audit compilation failed ($LASTEXITCODE)" }

Write-Host 'Running EngineReplayAudit'
& (Join-Path $jdk 'bin\java.exe') `
  '-Djoml.nounsafe=true' `
  "-Dposestudio.gameFilesB64=$b64" `
  "-Daudit.engineHead=$EngineHead" `
  "-Djava.io.tmpdir=$javaTmp" `
  '-Xmx4g' `
  -cp $cp `
  legend.game.posestudio.EngineReplayAudit `
  @clipPaths 2>&1 | Tee-Object -FilePath $logPath
$rc = $LASTEXITCODE
Write-Host "AUDIT_EXIT=$rc (log: $logPath)"
exit $rc
