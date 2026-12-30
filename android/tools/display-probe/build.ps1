param(
  [string]$Sdk = "$env:LOCALAPPDATA\Android\Sdk",
  [string]$JavaHome = "C:\Program Files\Android\Android Studio\jbr",
  [string]$Platform = "android-37.0",
  [string]$BuildTools = "36.0.0"
)
$ErrorActionPreference = "Stop"
$env:JAVA_HOME = $JavaHome
$bt = "$Sdk\build-tools\$BuildTools"
$api = "$Sdk\platforms\$Platform\android.jar"
$out = "$PSScriptRoot\..\..\build\display-probe"
New-Item -ItemType Directory -Force "$out\classes" | Out-Null
function Invoke-ProbeTool($tool) {
  & $tool @args
  if ($LASTEXITCODE -ne 0) { throw "$tool failed" }
}
Invoke-ProbeTool "$JavaHome\bin\javac.exe" --release 17 -classpath $api -d "$out\classes" "$PSScriptRoot\ProbeActivity.java" "$PSScriptRoot\..\..\src\main\java\legend\game\android\DashboardPrefs.java" "$PSScriptRoot\..\..\src\main\java\legend\game\android\PartyFeed.java" "$PSScriptRoot\..\..\src\main\java\legend\game\android\PartyDashboard.java" "$PSScriptRoot\..\..\src\main\java\legend\game\android\FieldJournal.java" "$PSScriptRoot\..\..\src\main\java\legend\game\android\SecondaryDisplayController.java"
Invoke-ProbeTool "$JavaHome\bin\jar.exe" cf "$out\probe.jar" -C "$out\classes" .
Invoke-ProbeTool "$bt\d8.bat" --lib $api --min-api 26 --output $out "$out\probe.jar"
Invoke-ProbeTool "$bt\aapt2.exe" link -I $api --manifest "$PSScriptRoot\AndroidManifest.xml" --min-sdk-version 26 --target-sdk-version 33 -o "$out\raw.apk"
Invoke-ProbeTool "$JavaHome\bin\jar.exe" uf "$out\raw.apk" -C $out classes.dex
Invoke-ProbeTool "$bt\zipalign.exe" -f 4 "$out\raw.apk" "$out\aligned.apk"
if (!(Test-Path "$out\debug.p12")) {
  Invoke-ProbeTool "$JavaHome\bin\keytool.exe" -genkeypair -keystore "$out\debug.p12" -storepass android -alias probe -keyalg RSA -validity 3650 -dname CN=DisplayProbe
}
Invoke-ProbeTool "$bt\apksigner.bat" sign --ks "$out\debug.p12" --ks-pass pass:android --out "$out\probe.apk" "$out\aligned.apk"
