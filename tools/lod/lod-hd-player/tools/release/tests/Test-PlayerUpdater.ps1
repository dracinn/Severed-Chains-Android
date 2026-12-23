#requires -Version 5.1
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Python, [Parameter(Mandatory)][string]$Scratch)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSEdition -ne 'Desktop' -or $PSVersionTable.PSVersion -lt [version]'5.1') {
  throw 'Run with Windows PowerShell 5.1.'
}
$Scratch = [IO.Path]::GetFullPath($Scratch)
if (Test-Path -LiteralPath $Scratch) { throw 'Select a new lifecycle fixture directory.' }
[void][IO.Directory]::CreateDirectory($Scratch)
$oldPythonFlag = $env:PYTHONDONTWRITEBYTECODE
$env:PYTHONDONTWRITEBYTECODE = '1'
try { & $Python (Join-Path $PSScriptRoot 'player_updater_fixtures.py') $Scratch }
finally { $env:PYTHONDONTWRITEBYTECODE = $oldPythonFlag }
if ($LASTEXITCODE -ne 0) { throw 'Could not build offline packages.' }

$lad = Join-Path $Scratch 'Local AppData'
$root = Join-Path $lad 'LOD HD Player'
$legacy = Join-Path $lad 'LOD HD Player Beta 0.1.3'
$java = Join-Path $Scratch 'Java 25'
$retail = Join-Path $Scratch 'retail/files'
$support = Join-Path $Scratch 'support'
$setup = Join-Path $Scratch 'media14/Setup.cmd'
$winps = Join-Path $PSHOME 'powershell.exe'
# A UTF-8 console would prefix a byte-order mark to each redirected answer.
[Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
$script:passed = 0

function Put([string]$Base, [string]$Relative, [string]$Value) {
  $path = Join-Path $Base $Relative
  [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path))
  [IO.File]::WriteAllText($path,$Value)
}

function Read-Text([string]$Base, [string]$Relative) {
  [IO.File]::ReadAllText((Join-Path $Base $Relative))
}

function Check([bool]$Condition, [string]$Message) {
  if (!$Condition) { throw $Message }
}

function Pass([string]$Name) {
  $script:passed++
  Write-Host "PASS $Name"
}

function Snapshot([string]$Folder) {
  Get-ChildItem -LiteralPath $Folder -Recurse -File -Force | Sort-Object FullName | ForEach-Object {
    '{0} {1}' -f $_.FullName.Substring($Folder.Length), (Get-FileHash -LiteralPath $_.FullName).Hash
  }
}

function Invoke-Case([string]$Name, [string]$Program, [string[]]$Arguments, [int]$Code = 0, [string]$Answer = '') {
  $start = [Diagnostics.ProcessStartInfo]::new()
  $start.UseShellExecute = $false
  $start.CreateNoWindow = $true
  $start.RedirectStandardInput = $true
  $start.RedirectStandardOutput = $true
  $start.RedirectStandardError = $true
  $start.EnvironmentVariables['LOCALAPPDATA'] = $lad
  $quoted = ($Arguments | ForEach-Object { '"' + $_ + '"' }) -join ' '
  if ($Program.EndsWith('.cmd')) {
    $start.FileName = $env:ComSpec
    $start.Arguments = "/d /s /c " + '""' + $Program + '" ' + $quoted + '"'
  } else {
    $start.FileName = $Program
    $start.Arguments = $quoted
  }
  $child = [Diagnostics.Process]::Start($start)
  try {
    $out = $child.StandardOutput.ReadToEndAsync()
    $err = $child.StandardError.ReadToEndAsync()
    if ($Answer) { $child.StandardInput.WriteLine($Answer) }
    $child.StandardInput.Close()
    if (!$child.WaitForExit(45000)) { $child.Kill(); throw "Timed out in $Name" }
    $log = $out.Result + $err.Result
    [IO.File]::WriteAllText((Join-Path $Scratch "$Name.log"),$log)
    if ($Code -eq -1) { Check ($child.ExitCode -ne 0) "$Name unexpectedly succeeded" }
    else { Check ($child.ExitCode -eq $Code) "$Name exit $($child.ExitCode), expected $Code. $log" }
    return $log
  } finally { $child.Dispose() }
}

function Update([string]$Name, [string]$Variant, [int]$Code = 0, [string]$Answer = 'Y', [string]$Target = $root) {
  Invoke-Case $Name (Join-Path $Target 'Update.cmd') @('-LocalManifest',(Join-Path $Scratch "$Variant/latest.json")) $Code $Answer
}

function Verify([string]$Name, [string]$Target = $root) {
  Invoke-Case $Name (Join-Path $Target 'Repair or Verify.cmd') @() | Out-Null
}

function Installed([string]$Target) {
  (Read-Text $Target '.hd-control/active.json' | ConvertFrom-Json).release
}

$psFiles = @(Get-ChildItem -LiteralPath $Scratch -Filter '*.ps1' -File -Recurse)
# Parse the indexed dispatcher and runtime launcher, whose ZIP names are SHA-256 hashes.
foreach ($media in 'media14','media15') {
  $dir = Join-Path $Scratch $media
  $index = Read-Text $dir 'distribution-index.json' | ConvertFrom-Json
  foreach ($row in $index.files | Where-Object path -Like '*.ps1') {
    $psFiles += Get-Item -LiteralPath (Join-Path $dir "objects/sha256/$($row.sha256.Substring(0,2))/$($row.sha256)")
  }
}
foreach ($scriptFile in $psFiles) {
  $tokens = $null
  $errors = $null
  [void][Management.Automation.Language.Parser]::ParseFile($scriptFile.FullName,[ref]$tokens,[ref]$errors)
  Check ($errors.Count -eq 0) "$($scriptFile.FullName) has PowerShell 5.1 AST errors: $errors"
}
Pass "PowerShell $($PSVersionTable.PSVersion) AST ($($psFiles.Count) scripts, 0 errors)"

Put $java 'release' "JAVA_VERSION=`"25`"`nOS_ARCH=`"amd64`"`n"
Put $java 'bin/java.exe' 'fixture'
Put $retail 'version' '5'
Put $support 'gfx/intro.mp4' 'locally supplied intro'
Put $legacy 'state/saves/Old Campaign/start.dsav' 'original save'
$old = @(Snapshot $legacy)
$prereqs = @('-JavaHome',$java,'-RetailFiles',$retail,'-LocalSupport',$support)
$null = Invoke-Case 'fresh-setup' $setup $prereqs 0 'Y'
Check ((Installed $root) -eq 'sc-hd-player-v0.1.4-beta') 'Default setup did not activate v0.1.4'
Check ((Read-Text $root 'state/saves/Old Campaign/start.dsav') -ceq 'original save') 'Legacy save was not copied'
Check (!(Compare-Object $old @(Snapshot $legacy))) 'Legacy installation changed'
Verify 'fresh-verify'
Pass 'Default Setup, opt-in legacy save copy, and Verify'

$declined = Join-Path $lad 'Custom Player'
$null = Invoke-Case 'decline-legacy' $setup ($prereqs + @('-InstallRoot',$declined)) 0 'N'
Check (!(Test-Path -LiteralPath (Join-Path $declined 'state/saves/Old Campaign/start.dsav'))) 'Declined legacy copy wrote a save'
Verify 'custom-verify' $declined
Pass 'Custom root and declined legacy copy'

Put $root 'state/saves/new.dsav' 'keep save'
Put $root 'state/config.conf' 'keep settings'
Put $root 'state/mods/custom/mod.bin' 'keep mod'
Put $root 'state/corrections/add.animcorr.json' 'keep correction'
Put $root 'state/user-packages/imported/package.json' 'keep package'
Put $root 'runtime/custom.bin' 'unowned content'
$complete = @(Snapshot $root)

$held = (& $env:ComSpec /d /c 'pause<nul' | Out-String).Trim()
Check ($held.Length -gt 0) 'Could not read the pause message'
foreach ($entry in @(
  @('bad-hash',2,'failed size or SHA-256'),
  @('bad-host',2,'outside the pinned Player release'),
  @('bad-index',2,'Untrusted distribution index'),
  @('no-manifest',0,'manifest is unavailable')
)) {
  $log = Update $entry[0] $entry[0] $entry[1]
  Check ($log.Contains($entry[2])) "Missing refusal reason for $($entry[0]): $log"
  Check ($log.Contains($held)) "Update.cmd closed without holding $($entry[0])"
  Check (!(Compare-Object $complete @(Snapshot $root))) "Refused update changed files: $($entry[0])"
  Pass $entry[0]
}

$offlineScript = Join-Path $Scratch 'offline-network.ps1'
Put $Scratch 'offline-network.ps1' @'
param($Manager, $Root, $Port)
[Net.WebRequest]::DefaultWebProxy = [Net.WebProxy]::new("http://127.0.0.1:$Port", $false)
& $Manager -Action Update -InstallRoot $Root
exit $LASTEXITCODE
'@
$probe = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
$probe.Start()
$closedPort = $probe.LocalEndpoint.Port
$probe.Stop()
$log = Invoke-Case 'unreachable-manifest' $winps @('-NoProfile','-ExecutionPolicy','Bypass','-File',$offlineScript,
  (Join-Path $Scratch 'media14/Release-Manager.ps1'),$root,$closedPort)
Check ($log -match 'Could not (reach|read) the Player update manifest') $log
Check (!(Compare-Object $complete @(Snapshot $root))) 'Unreachable manifest changed files'
Pass 'Network manifest failure via a closed loopback proxy'

# Release discovery, run from the installed manager's own functions with the download replaced by fixtures.
$tree = [Management.Automation.Language.Parser]::ParseFile((Join-Path $Scratch 'media14/Release-Manager.ps1'),[ref]$null,[ref]$null)
& {
  $installedFront = @()
  . ([ScriptBlock]::Create($tree.Find({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -ceq 'Test-ManagedPath' }, $true).Extent.Text))
  foreach ($path in 'state/scenery.json','state/SCENERY.JSON','state/scenery-trust','state/scenery-trust/consent/example.json') {
    Check (!(Test-ManagedPath $path)) "Installer claimed user data $path"
  }
  foreach ($path in 'state/scenery.json.example','state/scenery-trusted/example.json','runtime/scenery.json') {
    Check (Test-ManagedPath $path) "Ownership exception too broad for $path"
  }
}
Pass 'Manager excludes only player-owned scenery paths'
$discovery = & {
  param($Tree, $Root)
  $utf8 = [Text.UTF8Encoding]::new($false, $true)
  $repository = 'https://github.com/daemon2007/LOD-HD-Player'
  $releaseList = 'https://api.github.com/repos/daemon2007/LOD-HD-Player/releases?per_page=100'
  foreach ($name in 'Assert-ManifestUrl','Select-ManifestUrl','Invoke-PlayerUpdate') {
    . ([ScriptBlock]::Create($Tree.Find({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -ceq $name }, $true).Extent.Text))
  }
  function Release($Tag, [bool]$Draft = $false, $Asset = 'latest.json') {
    @{ tag_name=$Tag; draft=$Draft; prerelease=$true; assets=@(@{name=$Asset}) }
  }
  function Json($Items) { $utf8.GetBytes((ConvertTo-Json -InputObject @($Items) -Depth 5)) }
  $mixed = Json @((Release 'v0.1.4-beta'), (Release 'v0.1.10-beta'), (Release 'v0.1.9-beta'),
      (Release 'v9.0.0-beta' $true), (Release 'v8.0.0-beta' $false 'other.zip'), (Release 'studio-v0.3.2-beta-live-engine'))
  Check ((Select-ManifestUrl $mixed) -ceq "$repository/releases/download/v0.1.10-beta/latest.json") 'Discovery did not pick the newest eligible prerelease'
  Check ($null -eq (Select-ManifestUrl (Json @()))) 'An empty release list offered an update'
  Check ((Select-ManifestUrl (Json @((Release 'v0.1.4-beta')))) -ceq "$repository/releases/download/v0.1.4-beta/latest.json") 'A single release was not read'
  $script:requested = @()
  function Receive-ReleaseFile($Url, $Asset, $Output, $Limit) {
    $script:requested += $Url
    $Output.Write($listing,0,$listing.Length)
  }
  $listing = Json @((Release 'v8.0.0-beta' $false 'other.zip'))
  $message = Invoke-PlayerUpdate $Root $null $null '' '' 6>&1 | Out-String
  Check ($message.Contains('No published Player release offers an update manifest')) $message
  Check ($script:requested.Count -eq 1 -and $script:requested[0] -ceq $releaseList) 'Discovery used another address'
  'ok'
} $tree $root
Check ($discovery -eq 'ok') 'Discovery checks did not run'
Check (!(Compare-Object $complete @(Snapshot $root))) 'Discovery changed files'
Pass 'Prerelease discovery picks the newest eligible release and reports none'

$log = Update 'current-release' 'v14'
Check ($log.Contains($held)) 'Update.cmd closed without holding its result on screen'
Check ($log.Contains('Already up to date')) 'Missing current-release message'
$log = Update 'cancelled' 'v15' 0 'N'
Check ($log.Contains('Update cancelled')) 'Missing cancellation message'
Check (!(Compare-Object $complete @(Snapshot $root))) 'Checking or cancelling changed the install'
Pass 'Already up to date and update declined'

Put $root '.hd-control/pending.json' '{}'
$pending = @(Snapshot $root)
$log = Update 'pending-repair' 'v15' 2
Check ($log.Contains('Finish the pending setup or repair using the previous Player media')) $log
Check (!(Compare-Object $pending @(Snapshot $root))) 'Update altered a pending repair'
[IO.File]::Delete((Join-Path $root '.hd-control/pending.json'))
Pass 'Update refuses a pending setup or repair without writing files'

foreach ($lockRel in '.hd-control/operation.lock','state/.launch/session.lock') {
  $lockFile = Join-Path $root $lockRel
  [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($lockFile))
  $beforeGuard = @(Snapshot $root)
  $lockHandle = [IO.File]::Open($lockFile,[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
  try {
    $log = Update ('running-' + [IO.Path]::GetFileName($lockFile)) 'v15' 2
    Check ($log -match 'Close the game|The game is running') "Missing game lock refusal: $log"
  } finally { $lockHandle.Dispose() }
  if ($lockRel.StartsWith('state/')) { [IO.File]::Delete($lockFile) }
  Check (!(Compare-Object $beforeGuard @(Snapshot $root))) 'Running game refusal changed files'
}
Pass 'Player operation and runtime session locks refuse updates'

$log = Update 'bad-destination' 'bad-destination' 2
Check ($log.Contains('Destination verification failed') -and $log.Contains('Rolled back')) $log
Check ((Installed $root) -eq 'sc-hd-player-v0.1.4-beta') 'Rollback changed the receipt'
Verify 'after-failed-destination'
Check ((Read-Text $root 'runtime/replaced.bin') -ceq 'original content') 'Rollback did not restore old bytes'
Check ((Read-Text $root 'state/patches/changed.txt') -ceq 'original patch') 'Rollback did not restore a state file'
Check (!(Test-Path -LiteralPath (Join-Path $root 'state/patches/added'))) 'Rollback left a new state directory'
Pass 'Bad destination SHA-256 automatically restores files and prior Verify passes'

$null = Update 'forced-interruption' 'interrupted' -1
Check (Test-Path -LiteralPath (Join-Path $root '.hd-control/upgrade-v1.json')) 'Interruption did not leave a transaction'
Verify 'after-interruption'
Check (!(Test-Path -LiteralPath (Join-Path $root '.hd-control/upgrade-v1.json'))) 'Recovery did not clear the transaction'
Check ((Installed $root) -eq 'sc-hd-player-v0.1.4-beta') 'Interrupted rollback changed the receipt'
Check (!(Test-Path -LiteralPath (Join-Path $root 'runtime/new'))) 'Rollback left a new runtime directory'
Check ((Read-Text $root 'state/patches/changed.txt') -ceq 'original patch') 'Recovery did not restore a state file'
Check (!(Test-Path -LiteralPath (Join-Path $root 'state/patches/added'))) 'Recovery left a new state directory'
Pass 'Terminated process recovers on next command and prior Verify passes'

Put $root 'runtime/replaced.bin' 'edited replacement'
Put $root 'runtime/removed-edited.bin' 'edited removal'
Put $root 'state/log4j2.xml' 'edited logging'
[IO.File]::Delete((Join-Path $root 'state/gamecontrollerdb.txt'))
function PlayerData {
  @(Snapshot (Join-Path $root state)) | Where-Object { $_ -match '^\\(saves|mods|corrections|user-packages|config\.conf)' }
}
$data = @(PlayerData)
Check ($data.Count -ge 5) 'Player data fixture missing'
function Add-SceneryFixture([string]$Base) {
  Put $Base 'state/scenery.json' '{"schemaVersion":2,"enabled":false}'
  Put $Base 'state/scenery-trust/consent/example.json' '{"revision":7}'
}
function Assert-SceneryFixture([string]$Base) {
  Check ((Read-Text $Base 'state/scenery.json') -ceq '{"schemaVersion":2,"enabled":false}') 'Scenery preferences changed'
  Check ((Read-Text $Base 'state/scenery-trust/consent/example.json') -ceq '{"revision":7}') 'Scenery trust data changed'
}
Add-SceneryFixture $root
$log = Update 'upgrade-through-wrapper' 'v15'
Assert-SceneryFixture $root
Check ($log -match 'Preserved modified file: .*replaced\.bin') $log
Check ($log -match 'Preserved modified file: .*removed-edited\.bin') $log
Check ((Installed $root) -eq 'sc-hd-player-v0.1.5-beta') 'Update wrapper did not activate v0.1.5'
Check ((Read-Text $root 'runtime/replaced.bin') -ceq 'new content') 'Replacement bytes wrong'
Check ((Read-Text $root 'runtime/updated-clean.bin') -ceq 'new clean content') 'Clean owned file did not update'
Check ((Read-Text $root 'runtime/new/deep/added.bin') -ceq 'new file') 'Added file missing'
Check ((Read-Text $root 'runtime/custom.bin') -ceq 'unowned content') 'Unowned file changed'
Check (!(Test-Path -LiteralPath (Join-Path $root 'runtime/removed.bin'))) 'Dropped owned file still installed'
Check (!(Test-Path -LiteralPath (Join-Path $root 'runtime/removed-edited.bin'))) 'Edited dropped file still in active runtime'
foreach ($pair in @(@('replaced.bin','edited replacement'), @('removed-edited.bin','edited removal'))) {
  $saved = @(Get-ChildItem -LiteralPath (Join-Path $root '.hd-control/preserved') -Recurse -File -Filter $pair[0])
  Check (@($saved | Where-Object { [IO.File]::ReadAllText($_.FullName) -ceq $pair[1] }).Count -eq 1) 'Preserved copy missing'
}
Check (!(Compare-Object $data @(PlayerData))) 'Upgrade wrote player data'
Check ((Read-Text $root 'state/patches/changed.txt') -ceq 'new patch') 'Changed state file did not update'
Check ((Read-Text $root 'state/patches/added/new.txt') -ceq 'added patch') 'New state file missing'
Check ((Read-Text $root 'state/log4j2.xml') -ceq 'packaged logging') 'Edited state file was not restored to the release'
Check ((Read-Text $root 'state/gamecontrollerdb.txt') -ceq 'packaged controllers') 'Deleted state file was not restored'
$saved = @(Get-ChildItem -LiteralPath (Join-Path $root '.hd-control/preserved') -Recurse -File -Filter 'log4j2.xml')
Check ($saved.Count -eq 1 -and [IO.File]::ReadAllText($saved[0].FullName) -ceq 'edited logging') 'Edited state file was not preserved'
Verify 'verify-v15'
Check ((Read-Text $root 'HD Backgrounds.cmd').Contains('-Action Backgrounds')) 'Missing root backgrounds command after Update'
Check ((Read-Text $root 'runtime/HD Backgrounds.cmd').Contains('-Action Backgrounds')) 'Missing compatibility command'
Check (((Read-Text $root '.hd-control/active.json') | ConvertFrom-Json).owned -ccontains 'HD Backgrounds.cmd') 'Root command not owned'
Pass 'Update.cmd v0.1.4 to v0.1.5, replacement/removal, preserved edits and player state'

$backup = Join-Path $root '.hd-control/saves-before-first-upgrade'
Check ((Read-Text $backup 'new.dsav') -ceq 'keep save') 'First-upgrade save backup missing'
Put $root 'state/saves/new.dsav' 'new save progress'
$null = Update 'upgrade-again' 'v16'
Check ((Read-Text $backup 'new.dsav') -ceq 'keep save') 'Original save backup was overwritten'
Check ((Read-Text $root 'state/saves/new.dsav') -ceq 'new save progress') 'Current save progress changed'
$downloads = Join-Path $root '.hd-control/downloads'
Check (!(Test-Path $downloads) -or @(Get-ChildItem -LiteralPath $downloads -Recurse -File).Count -eq 0) 'Update download staging was left behind'
Verify 'verify-v16'
Pass 'Later upgrade keeps the one-time save backup'

$oldCustom = Join-Path $lad 'Prior managed custom root'
$legacyManager = Join-Path $Scratch 'legacy-media/Release-Manager.ps1'
$null = Invoke-Case 'legacy-custom-setup' $winps (@('-NoProfile','-ExecutionPolicy','Bypass','-File',$legacyManager,'-Action','Setup',
                                               '-InstallRoot',$oldCustom) + $prereqs)
Put $oldCustom '.hd-control/pending.json' '{}'
$pending = @(Snapshot $oldCustom)
$log = Invoke-Case 'setup-pending-repair' $setup @('-InstallRoot',$oldCustom) 2
Check ($log.Contains('Finish the pending setup or repair using the previous Player media')) $log
Check (!(Compare-Object $pending @(Snapshot $oldCustom))) 'Setup altered a pending repair'
[IO.File]::Delete((Join-Path $oldCustom '.hd-control/pending.json'))
$null = Invoke-Case 'setup-upgrades-legacy' $setup @('-InstallRoot',$oldCustom)
Check ((Installed $oldCustom) -eq 'sc-hd-player-v0.1.4-beta') 'Setup failed to upgrade a legacy receipt'
Verify 'legacy-custom-now-v14' $oldCustom
Check (!(Compare-Object $old @(Snapshot $legacy))) 'Original legacy save source changed'
Pass 'Setup upgrades a prior managed receipt at a custom root'

Add-SceneryFixture $oldCustom
$null = Invoke-Case 'uninstall-upgraded-legacy' (Join-Path $oldCustom 'Uninstall.cmd') @()
Assert-SceneryFixture $oldCustom
$null = Invoke-Case 'reinstall-upgraded-legacy' $setup ($prereqs + @('-InstallRoot',$oldCustom)) 0 'Y'
Put $oldCustom 'state/saves/Old Campaign/start.dsav' 'new save progress'
$null = Invoke-Case 'uninstall-after-save-copy' (Join-Path $oldCustom 'Uninstall.cmd') @()
$null = Invoke-Case 'reinstall-after-save-copy' $setup ($prereqs + @('-InstallRoot',$oldCustom))
Check ((Read-Text $oldCustom 'state/saves/Old Campaign/start.dsav') -ceq 'new save progress') 'Reinstall recopied old saves'
Verify 'verify-legacy-reinstall' $oldCustom
Pass 'Reinstall after upgrading a legacy receipt preserves one-time save import'

$fresh = Join-Path $Scratch 'background command'
$media15 = Join-Path $Scratch 'media15'
$null = Invoke-Case 'setup-backgrounds' (Join-Path $media15 'Setup.cmd') ($prereqs + @('-InstallRoot',$fresh)) 0 'N'
$commandPath = Join-Path $fresh 'HD Backgrounds.cmd'
$original = Get-FileHash -LiteralPath $commandPath
[IO.File]::Move($commandPath,(Join-Path $Scratch 'withheld-command.txt'))
$null = Invoke-Case 'repair-backgrounds' $winps @('-NoProfile','-ExecutionPolicy','Bypass','-File',
  (Join-Path $media15 'Release-Manager.ps1'),'-Action','Repair','-InstallRoot',$fresh)
Check ((Get-FileHash -LiteralPath $commandPath).Hash -ceq $original.Hash) 'Repair did not restore the exact root command'
$null = Invoke-Case 'uninstall-backgrounds' (Join-Path $fresh 'Uninstall.cmd') @()
Check (!(Test-Path -LiteralPath $commandPath) -and !(Test-Path -LiteralPath (Join-Path $fresh 'runtime/HD Backgrounds.cmd'))) 'Uninstall left commands behind'
Pass 'Background commands registered for fresh install, Update, Repair and Uninstall'

Write-Host "UPDATER_LIFECYCLE=$script:passed passed, 0 failed, 0 skipped"
