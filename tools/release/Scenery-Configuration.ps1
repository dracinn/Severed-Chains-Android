#requires -Version 5.1
# Shared by the offline configurator and the HD launch path.
function Resolve-SceneryPackInput([string]$Text) {
  # Explorer's Copy as path includes quotes. Never normalize traversal first.
  $candidate = $Text.Trim()
  if ($candidate -match '^"([^"]+)"$') { $candidate=$Matches[1] }
  if (!$candidate) { throw 'Paste the extracted pack folder or choose Browse.' }
  $root = Resolve-SceneryPath $candidate $true
  if ((Split-Path $root -Leaf) -in 'mods','Disc1-4K','Discs2-4-4K' -and
      !(Test-Path -LiteralPath (Join-Path $root 'mods') -PathType Container)) {
    throw "Choose the parent folder: $(Split-Path $root -Parent)"
  }
  return $root
}

function Get-ScenerySummary([int]$Count) {
  if (!$Count) { return '0 selected - saving will turn backgrounds off.' }
  return "$Count of 10 selected. Save to use these backgrounds in Play HD."
}

function Confirm-SceneryRescan([bool]$Dirty,[scriptblock]$Ask) {
  if (!$Dirty) { return $true }
  return (& $Ask 'Checking the folder again will discard your unsaved selections. Continue?')
}

function Resolve-SceneryPath([string]$Path,[bool]$Directory) {
  if ($Path -notmatch '^[A-Za-z]:[\\/]' -or $Path.Substring(2) -match '[:*?"<>|\x00-\x1f]' -or
      ($Path -split '[\\/]') -contains '..') { throw 'Select a local path without traversal.' }
  $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
  if ($item.PSIsContainer -ne $Directory) { throw "Unexpected scenery path type: $Path" }
  $full = $item.FullName
  while ($item) {
    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Linked scenery path: $($item.FullName)" }
    $item = if ($item.PSIsContainer) { $item.Parent } else { $item.Directory }
  }
  return $full
}

function Read-SceneryJson([string]$Path) {
  $file = Resolve-SceneryPath $Path $false
  $json = [IO.File]::ReadAllText($file,[Text.UTF8Encoding]::new($false,$true))
  if ($json.TrimStart() -notmatch '^\{') { throw 'Expected a scenery JSON object.' }
  $json | ConvertFrom-Json -ErrorAction Stop
}

function Write-SceneryJson([string]$Path,$Data) {
  $parent = Resolve-SceneryPath ([IO.Path]::GetDirectoryName($Path)) $true
  $temp = Join-Path $parent ([IO.Path]::GetRandomFileName())
  $bytes = [Text.Encoding]::UTF8.GetBytes(($Data | ConvertTo-Json -Depth 8))
  $out = [IO.File]::Open($temp,'CreateNew','Write','None')
  try {
    try { $out.Write($bytes,0,$bytes.Length); $out.Flush($true) } finally { $out.Dispose() }
    if (Test-Path -LiteralPath $Path) {
      $null = Resolve-SceneryPath $Path $false
      [IO.File]::Replace($temp,$Path,[NullString]::Value)
    } else { [IO.File]::Move($temp,$Path) }
  } finally { if ([IO.File]::Exists($temp)) { [IO.File]::Delete($temp) } }
}

function Resolve-SceneryInspectorClasspath([string]$ExplicitClasspath) {
  if ($ExplicitClasspath) {
    $item = Get-Item -LiteralPath $ExplicitClasspath -Force -ErrorAction Stop
    return (Resolve-SceneryPath $ExplicitClasspath $item.PSIsContainer)
  }
  $lock = Read-SceneryJson (Join-Path $PSScriptRoot 'runtime-lock.json')
  if ($lock.classpath -isnot [array] -or !$lock.classpath.Count -or
      $lock.classpath[0].role -cne 'engine' -or
      $lock.classpath[0].path -cnotmatch '^lod-game-[0-9a-f]{40}\.jar$') {
    throw 'Missing or invalid engine JAR in runtime-lock.json.'
  }
  $null = Resolve-SceneryPath (Join-Path $PSScriptRoot $lock.classpath[0].path) $false
  return $lock.classpath[0].path
}

function Get-SceneryStreamSha256([IO.Stream]$Stream) {
  $sha = [Security.Cryptography.SHA256]::Create()
  try {
    return [BitConverter]::ToString($sha.ComputeHash($Stream)).Replace('-', '').ToLowerInvariant()
  } finally {
    $sha.Dispose()
  }
}

function Get-SceneryInventory([string]$Pack,[string]$State,[string]$JavaHome,[string[]]$Only,$Locks,[string]$InspectorClasspath,[string]$CatalogPath) {
  $root = Resolve-SceneryPath $Pack $true
  $statePath = Resolve-SceneryPath $State $true
  $mods = Resolve-SceneryPath (Join-Path $root 'mods') $true
  $ordinary = Join-Path $statePath 'mods'
  $java = Resolve-SceneryPath (Join-Path $JavaHome 'bin/java.exe') $false
  $cp = Resolve-SceneryInspectorClasspath $InspectorClasspath
  $seedPath = if ($CatalogPath) { $CatalogPath } else { Join-Path $PSScriptRoot 'scenery-seed.json' }
  $seed = Read-SceneryJson $seedPath
  if ($seed.revision -ne 1 -or $seed.modules.Count -ne 10) { throw 'Unexpected scenery seed catalog.' }
  $folders = @($mods)
  if (Test-Path -LiteralPath $ordinary) { $folders += Resolve-SceneryPath $ordinary $true }
  $start = [Diagnostics.ProcessStartInfo]::new($java)
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardOutput = $true
  $start.WorkingDirectory = $PSScriptRoot
  foreach ($key in 'JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','CLASSPATH') { $start.EnvironmentVariables.Remove($key) }
  # Windows Java launchers can transcode process arguments through the system code page.
  $encoded = foreach ($folder in $folders) { [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($folder)) }
  $quotedCp = if ($cp -match '\s') { '"' + $cp + '"' } else { $cp }
  $start.Arguments = '-Djoml.nounsafe=true -cp ' + $quotedCp + ' legend.game.release.SceneryInspect ' + ($encoded -join ' ')
  $process = [Diagnostics.Process]::Start($start)
  try {
    $lines = $process.StandardOutput.ReadToEnd()
    $process.WaitForExit()
    if ($process.ExitCode) { throw 'Could not inspect mod declarations. Check the mod directories and Java 25 installation.' }
  } finally { $process.Dispose() }
  $records = foreach ($line in $lines.Split([char]10)) {
    if (!$line.Trim()) { continue }
    $fields = $line.TrimEnd([char]13).Split([char]9)
    if ($fields.Count -ne 3) { throw 'Invalid provider inventory.' }
    $path = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($fields[0]))
    [pscustomobject]@{id=$fields[1]; provider=$fields[2]; path=$path; external=([IO.Path]::GetDirectoryName($path) -ieq $mods)}
  }
  foreach ($entry in $seed.modules) {
    if ($Only -and $entry.id -cnotin $Only) { continue }
    $providers = @($records | Where-Object id -EQ $entry.id)
    $matchesExternal = @($providers | Where-Object external)
    $result = [ordered]@{id=$entry.id;group=$entry.group;status='Missing';file=$null;sha256=$null}
    if ($matchesExternal.Count -gt 0) {
      $row = $matchesExternal[0]
      $leaf = [IO.Path]::GetFileName($row.path)
      if ($providers.Count -ne 1 -or @($records | Where-Object path -EQ $row.path).Count -ne 1 -or
          (Test-Path -LiteralPath (Join-Path $ordinary $leaf))) {
        $result.status = 'Conflict'
      } elseif ($row.provider -cne $entry.provider -or $row.id -cne $entry.id) {
        $result.status = 'Incompatible'
      } else {
        $file = Resolve-SceneryPath $row.path $false
        $result.file = 'mods\' + $leaf
        if ($null -ne $Locks) {
          $inputFile = [IO.File]::OpenRead($file)
          $Locks.Add($inputFile)
          $result.sha256 = Get-SceneryStreamSha256 $inputFile
        } else {
          $inputFile = [IO.File]::OpenRead($file)
          try { $result.sha256 = Get-SceneryStreamSha256 $inputFile }
          finally { $inputFile.Dispose() }
        }
        $result.status = if ($result.sha256 -ceq $entry.sha256) { 'Verified' } else { 'Experimental' }
      }
    }
    [pscustomobject]$result
  }
}

function Test-SceneryConsent([string]$State,$Entry) {
  if ($Entry.status -ne 'Experimental' -or $Entry.id -cnotmatch '^[a-z][a-z0-9_]*$') { return $false }
  $path = Join-Path $State ('scenery-trust\' + $Entry.id + '.json')
  if (!(Test-Path -LiteralPath $path)) { return $false }
  $receipt = Read-SceneryJson $path
  return ($receipt.policyVersion -eq 1 -and $receipt.id -ceq $Entry.id -and
    $receipt.sha256 -is [string] -and $receipt.sha256 -ceq $Entry.sha256)
}

function Save-SceneryProfile([string]$State,[string]$Pack,[object[]]$Selection,[string[]]$Approved,[string]$Preset='custom') {
  $statePath = Resolve-SceneryPath $State $true
  $settings = [ordered]@{schemaVersion=2;enabled=($Selection.Count -gt 0);packRoot=$Pack;preset=$Preset;modules=@()}
  $seen = @{}
  foreach ($entry in $Selection) {
    if ($entry.status -cnotin 'Verified','Experimental' -or $entry.id -cnotmatch '\A[a-z][a-z0-9_]*\z' -or
        $entry.sha256 -cnotmatch '\A[0-9a-f]{64}\z' -or $seen.ContainsKey($entry.id)) { throw 'Invalid scenery selection.' }
    $seen[$entry.id] = $true
    if ($entry.status -eq 'Experimental' -and !(Test-SceneryConsent $statePath $entry)) {
      if ($entry.sha256 -cnotin $Approved) { throw "Consent required for $($entry.id)" }
      $trust = Join-Path $statePath 'scenery-trust'
      [void][IO.Directory]::CreateDirectory($trust)
      Write-SceneryJson (Join-Path $trust ($entry.id + '.json')) @{
        id=$entry.id;sha256=$entry.sha256;policyVersion=1;acceptedUtc=[DateTime]::UtcNow.ToString('o')
      }
    }
    $settings.modules += @{id=$entry.id;file=$entry.file;sha256=$entry.sha256;enabled=$true}
  }
  if ($seen.disc1_scenery) { $settings.disc1 = 'Disc1-4K' }
  if ($seen.later_scenery) { $settings.later = 'Discs2-4-4K' }
  Write-SceneryJson (Join-Path $statePath 'scenery.json') $settings
}

function Get-ScenerySelection($Settings,[string]$Pack,[string]$State,[string]$JavaHome,$Locks,[string]$InspectorClasspath,[string]$CatalogPath) {
  if ($Settings.modules -isnot [array] -or $Settings.PSObject.Properties['arena']) { throw 'Invalid field scenery profile.' }
  $wanted = @($Settings.modules | Where-Object enabled | ForEach-Object { $_.id })
  $inventory = if ($wanted.Count) { Get-SceneryInventory $Pack $State $JavaHome $wanted $Locks $InspectorClasspath $CatalogPath }
  $seen = @{}
  $selected = foreach ($module in $Settings.modules) {
    if ($module.id -isnot [string] -or $module.enabled -isnot [bool] -or $seen.ContainsKey($module.id)) { throw 'Invalid or duplicate scenery entry.' }
    $seen[$module.id] = $module.enabled
    if (!$module.enabled) { continue }
    $entry = @($inventory | Where-Object id -CEQ $module.id)
    if ($entry.Count -ne 1) { throw "Unsupported scenery provider: $($module.id)" }
    $item = $entry[0]
    if ($item.status -cnotin 'Verified','Experimental' -or $module.sha256 -isnot [string] -or $item.sha256 -cne $module.sha256) {
      throw "Missing, conflicting or changed scenery provider: $($module.id). Rescan in HD Backgrounds."
    }
    if ($item.status -eq 'Experimental' -and !(Test-SceneryConsent $State $item)) { throw "Consent required for $($module.id)" }
    $item
  }
  $plan = @{modules=@($selected)}
  if ($seen.disc1_scenery) { $plan.disc1 = $Settings.disc1 }
  if ($seen.later_scenery) { $plan.later = $Settings.later }
  foreach ($key in 'disc1','later') {
    if (!$plan.ContainsKey($key)) { continue }
    $leaf = $plan[$key]
    if ($leaf -isnot [string] -or $leaf -notmatch '\A[^\\/:*?"<>|\x00-\x1f]+\z' -or $leaf -match '[. ]$') {
      throw "Invalid $key texture root."
    }
    $null = Resolve-SceneryPath (Join-Path $Pack $leaf) $true
  }
  return [pscustomobject]$plan
}
