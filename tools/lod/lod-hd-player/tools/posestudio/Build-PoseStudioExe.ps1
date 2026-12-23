#requires -Version 5.1
# Build the Windows x64 LOD Character Studio v0.4.0-beta app image and ZIP from the pinned Academy v27 input.
param(
  [Parameter(Mandatory)][string]$Jdk,
  [Parameter(Mandatory)][string]$AcademyZip,
  [Parameter(Mandatory)][string]$OutputDir,
  [string]$RegressionRig
)
$ErrorActionPreference = 'Stop'
$jdkPath = (Resolve-Path -LiteralPath $Jdk).Path
$academy = (Resolve-Path -LiteralPath $AcademyZip).Path
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$output = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
$academyHash = 'b858742a8b7ed6af72833ca84dc095fb30aa3273086471148c5b64ddfc87eb3c'
if((Get-FileHash -LiteralPath $academy).Hash -ne $academyHash) {
  throw 'Use the accepted Academy v27 learner ZIP. Its SHA-256 must match the frozen learner distribution.'
}
if(Test-Path -LiteralPath $output) { throw "Output directory already exists. Choose a new path: $output" }
if(-not (Test-Path -LiteralPath (Join-Path $jdkPath 'bin/jpackage.exe') -PathType Leaf) -or
   -not (Select-String -LiteralPath (Join-Path $jdkPath 'release') -Pattern '^JAVA_VERSION="25(?:[."]|$)' -Quiet) -or
   -not (Select-String -LiteralPath (Join-Path $jdkPath 'release') -Pattern '^OS_ARCH="(?:amd64|x86_64)"' -Quiet)) {
  throw 'Specify a Windows x64 JDK 25 with jpackage and jmods.'
}

$tasks = @('poseStudioClosureCheck', '--offline', '--no-daemon')
if($RegressionRig) {
  $rig = (Resolve-Path -LiteralPath $RegressionRig).Path
  $tasks += @('poseStudioTest', "-PposeStudioRig=$rig")
}
$previousJavaHome = $env:JAVA_HOME
$previousGradleHome = $env:GRADLE_USER_HOME
if (-not $env:GRADLE_USER_HOME) {
  $env:GRADLE_USER_HOME = Join-Path (Split-Path $root -Parent) 'engine\.gradle-user-home'
}
Push-Location -LiteralPath $root
try {
  $env:JAVA_HOME = $jdkPath
  & .\gradlew.bat @tasks
  if($LASTEXITCODE -ne 0) { throw "Gradle failed (exit $LASTEXITCODE)." }
} finally {
  Pop-Location
  $env:JAVA_HOME = $previousJavaHome
  $env:GRADLE_USER_HOME = $previousGradleHome
}

New-Item -ItemType Directory -Path $output | Out-Null
$jpackageStage = Join-Path ([IO.Path]::GetTempPath()) ("posestudio-jpackage-" + [Guid]::NewGuid().ToString('N'))
$jpackageInput = Join-Path $jpackageStage 'input'
$jpackageMods = Join-Path $jpackageStage 'javafx-mods'
New-Item -ItemType Directory -Force -Path $jpackageInput, $jpackageMods | Out-Null
try {
  $fxModules = @('javafx.controls')
  foreach($jar in (Get-ChildItem -LiteralPath (Join-Path $root 'build/posestudio-input') -Filter '*.jar' -File)) {
    if($jar.Name -like 'javafx-*') {
      if($jar.Length -gt 4096) {
        Copy-Item -LiteralPath $jar.FullName -Destination (Join-Path $jpackageMods $jar.Name)
        if($jar.Name -like 'javafx-fxml-*') { $fxModules += 'javafx.fxml' }
      }
    } else {
      Copy-Item -LiteralPath $jar.FullName -Destination (Join-Path $jpackageInput $jar.Name)
    }
  }
  $allModules = (@('java.base','java.desktop','java.logging','java.xml','java.prefs','java.naming','jdk.unsupported') + ($fxModules | Select-Object -Unique)) -join ','
  $opts = @('-Xmx2g', '--enable-native-access=javafx.graphics,ALL-UNNAMED', '-Djoml.nounsafe=true',
    '-Dposestudio.character=kongol',
    '-Dposestudio.home=$ROOTDIR', '-Dposestudio.library=$ROOTDIR/library', '-Duser.home=$ROOTDIR/state',
    '-Dposestudio.rig=$ROOTDIR/library/AI_Models/Kongol/Field/Derivatives/runtime-rig-v3',
    '-Dposestudio.saveDir=$ROOTDIR/state/poses/kongol')
  $jargs = @('--type', 'app-image', '--name', 'LOD Character Studio', '--app-version', '0.4.0',
    '--input', $jpackageInput, '--module-path', $jpackageMods,
    '--main-jar', 'posestudio.jar',
    '--main-class', 'legend.game.posestudio.PoseStudioMain', '--dest', $output,
    '--add-modules', $allModules,
    '--jlink-options', '--strip-debug --no-header-files --no-man-pages --compress zip-6')
  foreach($option in $opts) { $jargs += @('--java-options', $option) }
  & (Join-Path $jdkPath 'bin/jpackage.exe') @jargs
  if($LASTEXITCODE -ne 0) { throw "jpackage failed (exit $LASTEXITCODE)." }
} finally {
  if(Test-Path -LiteralPath $jpackageStage) { Remove-Item -LiteralPath $jpackageStage -Recurse -Force -ErrorAction SilentlyContinue }
}

$app = Join-Path $output 'LOD Character Studio'
& (Join-Path $PSScriptRoot 'Set-LauncherUtf8.ps1') -Launcher (Join-Path $app 'LOD Character Studio.exe')
$docs = Join-Path $app 'docs'
New-Item -ItemType Directory -Path $docs | Out-Null
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'USER_MANUAL.md'), (Join-Path $PSScriptRoot 'RELEASE_NOTES.md') -Destination $docs
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'HOW-TO-USE.txt') -Destination $app
Copy-Item -LiteralPath (Join-Path $root 'LICENSE') -Destination $app
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'package/Launch Studio.cmd'), (Join-Path $PSScriptRoot 'package/Launch Studio.ps1') -Destination $app
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'third-party') -Destination (Join-Path $app 'licenses') -Recurse
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::ExtractToDirectory($academy, (Join-Path $app 'academy'))
$zip = Join-Path $output 'LOD-Character-Studio-v0.4.0-beta-win64.zip'
[IO.Compression.ZipFile]::CreateFromDirectory($app, $zip, [IO.Compression.CompressionLevel]::Optimal, $true)
Get-Item -LiteralPath $zip | Select-Object FullName, Length
Get-FileHash -LiteralPath $zip -Algorithm SHA256
