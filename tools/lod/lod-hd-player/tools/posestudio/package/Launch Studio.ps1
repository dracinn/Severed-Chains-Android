#requires -Version 5.1
# Opens LOD Character Studio with your own extracted game files, which importing and original animations need.
[CmdletBinding()]
param([string]$RetailFiles, [switch]$VerifyOnly)

$ErrorActionPreference = 'Stop'
$app = Join-Path $PSScriptRoot 'LOD Character Studio.exe'
if (!(Test-Path -LiteralPath $app -PathType Leaf)) { throw 'Extract the complete Studio ZIP.' }
if (!$RetailFiles -and !$VerifyOnly) { $RetailFiles = Read-Host 'Path to your extracted files folder (Enter for offline editing)' }
foreach ($key in 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH') {
  [Environment]::SetEnvironmentVariable($key, $null, 'Process')
}
if ($RetailFiles) {
  $files = (Get-Item -LiteralPath $RetailFiles.Trim().Trim('"')).FullName
  if (!(Test-Path -LiteralPath (Join-Path $files 'SCUS_944.91') -PathType Leaf)) { throw 'Choose the extracted NTSC-U files folder.' }
  # Base64 keeps spaces and non-English characters in the folder name intact.
  $env:JAVA_TOOL_OPTIONS = '-Dposestudio.gameFilesB64=' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($files))
}
if ($VerifyOnly) { Write-Host 'Studio launcher prerequisites verified.'; return }
Start-Process -FilePath $app -WorkingDirectory $PSScriptRoot
