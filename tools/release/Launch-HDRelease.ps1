#requires -Version 5.1
[CmdletBinding(DefaultParameterSetName='Play')]
param(
  [Parameter(Mandatory)][string]$JavaHome,
  [Parameter(Mandatory)][string]$State,
  [Parameter(Mandatory)][ValidatePattern('^[0-9a-f]{64}$')][string]$TrustedRuntimeLockSha256,
  [Parameter(Mandatory, ParameterSetName='Play')][string]$RetailFiles,
  [Parameter(ParameterSetName='Play')][ValidateNotNullOrEmpty()][string]$SceneryPack,
  [Parameter(ParameterSetName='Play')][switch]$Native,
  [Parameter(ParameterSetName='Play')][switch]$VerifyOnly,
  # HD assets of a separately installed Player runtime. The classpath still comes from this folder.
  [Parameter(ParameterSetName='Play')][string]$HdAssets,
  [Parameter(Mandatory, ParameterSetName='Extract')][string]$ExtractionRoot,
  [Parameter(Mandatory, ParameterSetName='Extract')][ValidateCount(4,4)][string[]]$DiscImages
)
$ErrorActionPreference = 'Stop'
if ($Native -and $SceneryPack) { throw '-SceneryPack requires HD mode.' }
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

function Test-InteractiveLaunch {
  if ($env:LOD_HD_UNATTENDED -eq '1') { return $false }
  if (![Environment]::UserInteractive) { return $false }
  try {
    if ([Console]::IsInputRedirected -or [Console]::IsOutputRedirected) { return $false }
  } catch { return $false }
  return $true
}

function Show-SceneryRecoveryPrompt([string]$Reason) {
  $dialogScript = {
    param([string]$Message)
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    [Windows.Forms.Application]::EnableVisualStyles()
    $choice = 'Cancel'
    $form = [Windows.Forms.Form]::new()
    try {
      $form.Text = 'LOD HD Player  |  HD Backgrounds'
      $form.StartPosition = 'CenterScreen'
      $form.ClientSize = [Drawing.Size]::new(580, 166)
      $form.AutoScaleMode = 'Dpi'
      $form.Font = [Drawing.Font]::new('Segoe UI', 9.5)
      $form.FormBorderStyle = 'FixedDialog'
      $form.MaximizeBox = $false
      $form.MinimizeBox = $false
      $form.TopMost = $true
      $label = [Windows.Forms.Label]::new()
      $label.SetBounds(18, 12, 546, 60)
      $lead = if ($Message -match 'changed|conflicting|consent') { 'Check the background files before using them.' }
        elseif ($Message -match 'cannot find path|does not exist') { "We can't find your backgrounds folder or a required file." }
        else { "We couldn't load your HD backgrounds." }
      $label.Text = $lead + [Environment]::NewLine +
        'Your settings are unchanged. Play once without backgrounds or open settings to find the folder and check the files.'
      $form.Controls.Add($label)
      $details = [Windows.Forms.TextBox]::new()
      $details.SetBounds(18, 164, 544, 118)
      $details.Multiline = $true
      $details.ReadOnly = $true
      $details.ScrollBars = 'Vertical'
      $details.Text = $Message
      $details.Visible = $false
      $form.Controls.Add($details)
      $toggle = [Windows.Forms.Button]::new()
      $toggle.SetBounds(18, 76, 145, 30)
      $toggle.Text = 'Show details'
      $toggle.Add_Click({
        if ($details.Visible) {
          $details.Hide()
          $toggle.Text = 'Show details'
          $form.Height -= $details.Height + 12
        } else {
          $form.Height += $details.Height + 12
          $details.Show()
          $toggle.Text = 'Hide details'
        }
      })
      $form.Controls.Add($toggle)
      $playBtn = [Windows.Forms.Button]::new()
      $playBtn.Text = 'Play once without backgrounds'
      $playBtn.SetBounds(18, 114, 236, 36)
      $playBtn.Add_Click({ $script:choice = 'PlayWithoutBackgrounds'; $form.Close() })
      $form.Controls.Add($playBtn)
      $openBtn = [Windows.Forms.Button]::new()
      $openBtn.Text = 'Find folder / settings'
      $openBtn.SetBounds(262, 114, 186, 36)
      $openBtn.Add_Click({ $script:choice = 'OpenConfigurator'; $form.Close() })
      $form.Controls.Add($openBtn)
      $cancelBtn = [Windows.Forms.Button]::new()
      $cancelBtn.Text = 'Cancel'
      $cancelBtn.SetBounds(456, 114, 106, 36)
      $cancelBtn.DialogResult = 'Cancel'
      $form.CancelButton = $cancelBtn
      $form.Controls.Add($cancelBtn)
      $script:choice = 'Cancel'
      [void]$form.ShowDialog()
      return $script:choice
    } finally { $form.Dispose() }
  }
  if ([Threading.Thread]::CurrentThread.ApartmentState -eq 'STA') {
    return (& $dialogScript $Reason)
  }
  $rs = [Management.Automation.Runspaces.RunspaceFactory]::CreateRunspace()
  $rs.ApartmentState = 'STA'
  $rs.ThreadOptions = 'ReuseThread'
  $rs.Open()
  $ps = [Management.Automation.PowerShell]::Create()
  try {
    $ps.Runspace = $rs
    $null = $ps.AddScript($dialogScript).AddArgument($Reason)
    $out = $ps.Invoke()
    if ($out.Count -gt 0) { return [string]$out[0] }
    return 'Cancel'
  } finally {
    $ps.Dispose()
    $rs.Dispose()
  }
}

function Resolve-SceneryLaunch([string]$Folder,[string]$ProfileState,[string[]]$OtherRoots,[bool]$IsNative,[bool]$IsInteractive,$Locks,[string]$InspectorClasspath,[string]$CatalogPath,[scriptblock]$PromptHandler) {
  try {
    $resolved = @(Get-SceneryArguments $Folder $ProfileState $OtherRoots $IsNative $Locks $InspectorClasspath $CatalogPath)
    return [pscustomobject]@{ Action = 'Launch'; Args = $resolved }
  } catch {
    $message = $_.Exception.Message
    if ($null -ne $Locks) {
      foreach ($handle in @($Locks)) { if ($handle) { $handle.Dispose() } }
      $Locks.Clear()
    }
    if ($IsNative -or $Folder) { throw }
    if (!$IsInteractive) {
      throw "HD Backgrounds problem: $message Run runtime\HD Backgrounds.cmd to update or disable backgrounds."
    }
    $prompt = if ($PromptHandler) { $PromptHandler } else { ${function:Show-SceneryRecoveryPrompt} }
    $choice = & $prompt $message
    if ($choice -eq 'PlayWithoutBackgrounds') {
      return [pscustomobject]@{ Action = 'Launch'; Args = @() }
    } elseif ($choice -eq 'OpenConfigurator') {
      return [pscustomobject]@{ Action = 'OpenConfigurator'; Args = @() }
    }
    return [pscustomobject]@{ Action = 'Cancel'; Args = @() }
  }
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
    throw "Release roots overlap: $Left and $Right"
  }
}

function Get-Classpath([string]$Root) {
  $lockPath = Get-OrdinaryPath (Join-Path $Root 'runtime-lock.json') $false
  $encoded = [IO.File]::ReadAllBytes($lockPath)
  $sha = [Security.Cryptography.SHA256]::Create()
  try { $actual = [BitConverter]::ToString($sha.ComputeHash($encoded)).Replace('-','').ToLowerInvariant() }
  finally { $sha.Dispose() }
  if ($actual -cne $TrustedRuntimeLockSha256) { throw 'Untrusted runtime-lock.json. Use Repair or restore the original release media.' }
  $lock = [Text.Encoding]::UTF8.GetString($encoded) | ConvertFrom-Json
  if ($lock.schema -cne 'sc-hd-m3-2b-runtime-lock-v1' -or $lock.arch -cne 'windows-x64' -or $lock.java_feature -ne 25) {
    throw 'Unexpected release runtime lock schema or platform.'
  }
  $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
  if ($lock.classpath.Count -lt 2 -or $lock.classpath[0].role -cne 'engine') { throw 'Missing release engine in runtime lock.' }
  foreach ($entry in $lock.classpath) {
    if ($entry.path -cnotmatch '^(lod-game-[0-9a-f]{40}|lib/[A-Za-z0-9_.+-]+)\.jar$' -or
        $entry.sha256 -cnotmatch '^[0-9a-f]{64}$' -or !$seen.Add($entry.path)) {
      throw "Invalid classpath member in runtime lock: $($entry.path)"
    }
    $path = Get-OrdinaryPath (Join-Path $Root $entry.path) $false
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
      $stream = [IO.File]::OpenRead($path)
      try { $actual = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-','') }
      finally { $stream.Dispose() }
    } finally { $sha.Dispose() }
    if ((Get-Item -LiteralPath $path).Length -ne $entry.bytes -or $actual -ine $entry.sha256) {
      throw "Restore the approved release JAR: $path"
    }
    [Uri]::new($path).AbsoluteUri
  }
}

function Write-ClasspathJar([string]$Path, [string[]]$Urls) {
  # The Windows Java launcher can decode arguments with the ANSI system code page.
  # Keep the argfile ASCII. An ASCII manifest carries percent-encoded file URIs.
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
  if ($Value -match '[^\x20-\x7e]') { throw 'A launcher argument did not encode as ASCII.' }
  return '"' + $Value.Replace('\', '\\').Replace('"', '\"') + '"'
}

function Encode-Path([string]$Value) {
  return [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Value))
}

try {
  if ([Environment]::OSVersion.Platform -ne 'Win32NT' -or
      [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64' -or ![Environment]::Is64BitProcess) {
    throw 'Use 64-bit Windows PowerShell on Windows x64.'
  }
  $root = Get-OrdinaryPath $PSScriptRoot $true
  $stateRoot = Get-OrdinaryPath $State $true
  $javaRoot = Get-OrdinaryPath $JavaHome $true
  Assert-Disjoint $root $stateRoot
  Assert-Disjoint $stateRoot $javaRoot
  $extract = $PSCmdlet.ParameterSetName -eq 'Extract'
  $working = $stateRoot
  if ($extract) {
    $working = Get-OrdinaryPath $ExtractionRoot $true
    Assert-Disjoint $working $root
    Assert-Disjoint $working $stateRoot
    Assert-Disjoint $working $javaRoot
    $discs = @($DiscImages | ForEach-Object { Get-OrdinaryPath $_ $false })
    foreach ($disc in $discs) { Assert-Disjoint $working ([IO.Path]::GetDirectoryName($disc)) }
  } else {
    $filesRoot = Get-OrdinaryPath $RetailFiles $true
    if ([IO.Path]::GetFileName($filesRoot) -cne 'files') { throw 'Select the extracted directory named files.' }
    $sourceRoot = [IO.Path]::GetDirectoryName($filesRoot)
    Assert-Disjoint $root $sourceRoot
    Assert-Disjoint $stateRoot $sourceRoot
    $payloadRoot = $root
    if ($HdAssets) {
      $payloadRoot = Get-OrdinaryPath $HdAssets $true
      Assert-Disjoint $payloadRoot $stateRoot
      Assert-Disjoint $payloadRoot $sourceRoot
    }
  }
  $java = Get-OrdinaryPath (Join-Path $javaRoot 'bin/java.exe') $false
  $javaRelease = Get-OrdinaryPath (Join-Path $javaRoot 'release') $false
  $javaIdentity = Get-Content -LiteralPath $javaRelease -Raw
  if ($javaIdentity -cnotmatch '(?m)^JAVA_VERSION="25(?:[.+-][^"]*)?"\r?$' -or $javaIdentity -cnotmatch '(?m)^OS_ARCH="(?:amd64|x86_64)"\r?$') {
    throw "Choose a Windows x64 Java 25 installation: $javaRoot"
  }
  $marker = Get-OrdinaryPath (Join-Path $stateRoot '.hd-state-v1') $false
  if ([IO.File]::ReadAllText($marker).Trim() -cne 'sc-hd-m3-2b') { throw "Wrong release state directory: $stateRoot" }
  foreach ($name in 'files', 'isos') {
    if (Test-Path -LiteralPath (Join-Path $stateRoot $name)) { throw "Move $name outside the release state directory before launching." }
  }
  Write-Host 'Preparing the runtime and verifying its packaged files...'
  $urls = @(Get-Classpath $root)
  $scratch = Join-Path $working '.launch'
  if (!(Test-Path -LiteralPath $scratch)) { [void][IO.Directory]::CreateDirectory($scratch) }
  $scratch = Get-OrdinaryPath $scratch $true
  $lockPath = Join-Path $scratch 'session.lock'
  if (Test-Path -LiteralPath $lockPath) { [void](Get-OrdinaryPath $lockPath $false) }
  $session = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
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
          throw 'Set TEMP to a writable folder with an ASCII path before launching from this installation.'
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
    $classpathPath = Join-Path $working $classpath
    $argfilePath = Join-Path $working $argfile
    try {
      Write-ClasspathJar $classpathPath $urls
      $mode = if ($Native) { 'native' } else { 'hd' }
      $arguments = @(
        '--add-opens=java.base/java.util=ALL-UNNAMED',
        '--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED',
        '--enable-native-access=ALL-UNNAMED',
        '-Djoml.nounsafe=true',
        '-Xmx3g', "-Djava.io.tmpdir=$javaTemp",
        '-cp', $classpath
      )
      if ($extract) {
        $arguments += @('legend.game.release.ReleaseExtraction', (Encode-Path $working))
        $arguments += @($discs | ForEach-Object { Encode-Path $_ })
      } else {
        $arguments += @('legend.game.release.ReleaseRuntime', (Encode-Path $payloadRoot), (Encode-Path $stateRoot), (Encode-Path $filesRoot), $mode)
        if ($VerifyOnly) { $arguments += '--verify-only' }
      }
      $argstream = [IO.File]::Open($argfilePath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
      try {
        $encoded = [Text.Encoding]::ASCII.GetBytes((($arguments | ForEach-Object { Protect-Arg $_ }) -join "`n") + "`n")
        $argstream.Write($encoded, 0, $encoded.Length)
      } finally { $argstream.Dispose() }

      $start = [Diagnostics.ProcessStartInfo]::new($java)
      $start.UseShellExecute = $false
      $start.WorkingDirectory = $working
      foreach ($key in 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH') { $start.EnvironmentVariables.Remove($key) }
      $start.EnvironmentVariables['TEMP'] = $(if ($externalTemp) { $externalTemp } else { $temp })
      $start.EnvironmentVariables['TMP'] = $(if ($externalTemp) { $externalTemp } else { $temp })
      $start.Arguments = '@' + $argfile
      $sceneryLocks = [Collections.Generic.List[IO.FileStream]]::new()
      $sceneryAction = 'Launch'
      if ($SceneryPack -or (!$extract -and !$Native -and !$VerifyOnly)) {
        # Keep both the process arguments and generated argfile ASCII on Windows.
        $plan = Resolve-SceneryLaunch $SceneryPack $stateRoot @($stateRoot,$sourceRoot,$root,$payloadRoot,$javaRoot) $Native.IsPresent (Test-InteractiveLaunch) $sceneryLocks $sceneryInspectorCp $sceneryCatalogPath $sceneryPromptHandler
        $sceneryAction = $plan.Action
        if ($sceneryAction -eq 'Launch' -and $plan.Args.Count) { $start.Arguments = ($plan.Args -join ' ') + ' ' + $start.Arguments }
      }
      if ($sceneryAction -eq 'OpenConfigurator') {
        $configurator = Get-OrdinaryPath (Join-Path $root 'Scenery-Configurator.ps1') $false
        & "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -STA -ExecutionPolicy Bypass -File $configurator -State $stateRoot -JavaHome $javaRoot
        return
      }
      if ($sceneryAction -eq 'Cancel') { return }
      $process = [Diagnostics.Process]::Start($start)
      try { $process.WaitForExit(); $exitCode = $process.ExitCode } finally { $process.Dispose() }
      if ($exitCode -ne 0) { throw "Java exited $exitCode. Review the preflight message or debug.log in $working." }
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
  [Console]::Error.WriteLine("Dart Remaster HD Beta launcher failure: $($_.Exception.Message)")
  exit 2
}
