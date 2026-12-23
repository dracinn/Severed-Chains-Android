#requires -Version 5.1
param([Parameter(Mandatory)][string]$State,[Parameter(Mandatory)][string]$JavaHome)
$ErrorActionPreference = 'Stop'
if ([Threading.Thread]::CurrentThread.ApartmentState -ne 'STA') { throw 'Open HD Backgrounds.cmd with Windows PowerShell in STA mode.' }
. (Join-Path $PSScriptRoot 'Scenery-Configuration.ps1')
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[Windows.Forms.Application]::EnableVisualStyles()
$form = [Windows.Forms.Form]::new()
$form.Text = 'LOD HD Player  |  HD Backgrounds'
$form.StartPosition = 'CenterScreen'
$form.ClientSize = [Drawing.Size]::new(714,680)
$form.Font = [Drawing.Font]::new('Segoe UI',10)
$form.FormBorderStyle = 'FixedDialog'
$form.MaximizeBox = $false
$form.AutoScaleMode = 'Dpi'
$form.AutoScroll = $true
function Add-Control($Kind,$Text,$X,$Y,$Width,$Height) {
  $control = New-Object "Windows.Forms.$Kind"
  $control.SetBounds($X,$Y,$Width,$Height)
  $control.Text = $Text
  $form.Controls.Add($control)
  return $control
}
$null = Add-Control Label '4K backgrounds by qmqz' 18 12 300 24
$official = Add-Control LinkLabel 'Download the official 4K pack' 420 12 275 24
$official.Add_LinkClicked({ Start-Process 'https://drive.google.com/drive/folders/1CxU0UhbBCANn4AnsIKWYmYQwGX2cTgZl?usp=drive_link' })
$null = Add-Control Label "Unzip the main archive outside the game. Keep area ZIPs closed. Don't merge folders.$([Environment]::NewLine)Paste or browse to the folder containing mods, Disc1-4K and Discs2-4-4K." 18 40 682 46
$folder = Add-Control TextBox '' 18 89 462 30
$browse = Add-Control Button 'Browse...' 487 86 100 32
$scan = Add-Control Button 'Rescan' 594 86 102 32
$null = Add-Control Label "These buttons change the boxes below. Choose where to use 4K backgrounds.$([Environment]::NewLine)General covers the discs. All verified adds matching locations for the widest coverage." 18 128 682 46
$off = Add-Control Button 'Off' 18 176 90 32
$general = Add-Control Button 'General backgrounds only' 115 176 257 32
$all = Add-Control Button 'All verified backgrounds' 379 176 317 32
$boxes = @()
for ($i=0; $i -lt 10; $i++) {
  $box = Add-Control CheckBox '' 26 (215 + 26*$i) 666 26
  $box.Enabled = $false
  $boxes += $box
}
$summary = Add-Control Label '' 18 480 680 25
$status = Add-Control TextBox '' 18 508 678 62
$status.Multiline=$true
$status.ReadOnly=$true
$status.ScrollBars='Vertical'
$status.Text='Choose a pack folder to check it offline.'
$null = Add-Control Label "More selections mean more files to check at launch. Large scenes may use more graphics memory. You may see seams in some scenes." 18 578 682 48
$save = Add-Control Button 'Save' 574 630 122 34
$cancel = Add-Control Button 'Cancel' 446 630 120 34
$cancel.DialogResult = 'Cancel'
$form.CancelButton = $cancel
$ui=@{dirty=$false; loading=$false; root=''}
function Update-Summary {
  $summary.Text=Get-ScenerySummary @($boxes | Where-Object Checked).Count
}
function Set-Choices([bool]$Enabled) {
  $general.Enabled=$all.Enabled=$Enabled
  foreach ($box in $boxes) { $box.Enabled=$Enabled -and $box.Tag.status -in 'Verified','Experimental' }
}
Set-Choices $false
foreach ($box in $boxes) {
  $box.Add_CheckedChanged({ if (!$ui.loading) { $ui.dirty=$true; Update-Summary } })
}
$save.Enabled = $false
$path = Join-Path $State 'scenery.json'
$saved = $null
if (Test-Path -LiteralPath $path) {
  $saved = Read-SceneryJson $path
  if (!$saved.PSObject.Properties['schemaVersion']) { throw 'A legacy profile is present. Preserve it before configuring a new field profile.' }
  if ($saved.schemaVersion -ne 2) { throw 'Unsupported profile version. Your settings were preserved.' }
  $folder.Text = $saved.packRoot
}
function Show-Inventory {
  if (!(Confirm-SceneryRescan $ui.dirty {
    param($question)
    [Windows.Forms.MessageBox]::Show($form,$question,'Discard changes?','YesNo','Question','Button2') -eq 'Yes'
  })) {
    $ui.loading=$true
    $folder.Text=$ui.root
    $ui.loading=$false
    Set-Choices ([bool]$ui.root)
    $save.Enabled=$true
    $status.Text='Your selections were kept.'
    Update-Summary
    return
  }
  $ui.loading=$true
  $ui.dirty=$false
  $ui.root=''
  Set-Choices $false
  $summary.Text=''
  foreach ($box in $boxes) { $box.Checked=$false; $box.Enabled=$false; $box.Tag=$null; $box.Text='' }
  $save.Enabled=$false
  $status.Text='Checking JARs offline...'
  $form.UseWaitCursor=$true
  $form.Refresh()
  try {
    $candidate=Resolve-SceneryPackInput $folder.Text
    $rows = @(Get-SceneryInventory $candidate $State $JavaHome)
    $folder.Text=$candidate
    $ui.root=$candidate
    for ($i=0; $i -lt $rows.Count; $i++) {
      $row=$rows[$i]
      $box=$boxes[$i]
      $box.Tag=$row
      $label = (Get-Culture).TextInfo.ToTitleCase($row.id.Replace('_',' '))
      if ($row.id -eq 'later_scenery') { $label = 'Discs 2-4 scenery' }
      if ($row.id -eq 'disc1_scenery') { $label = 'Disc 1 scenery' }
      $box.Text = "$($row.group)    /    $label    ($($row.status))"
      $box.Enabled = $row.status -in 'Verified','Experimental'
      $box.Checked = $box.Enabled -and @($saved.modules | Where-Object {
        $_.id -ceq $row.id -and $_.enabled -and $_.sha256 -ceq $row.sha256
      }).Count -eq 1
    }
    Set-Choices $true
    Update-Summary
    $status.Text='Verified files match the versions checked with Player. Experimental files need your approval. Missing files cannot be selected.'
    $save.Enabled=$true
  } catch { $status.Text=$_.Exception.Message } finally { $form.UseWaitCursor=$false; $ui.loading=$false }
}
function Select-PackFolder {
  # Windows PowerShell 5.1 uses .NET Framework, before FolderBrowserDialog
  # supported the Explorer picker. Use the Windows Common Item Dialog.
  try {
    if (!('SceneryFolderPicker' -as [type])) {
      Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class SceneryFolderPicker {
  [ComImport, Guid("42f85136-db7e-439c-85f1-e4075d135fc8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IFileDialog {
    [PreserveSig] int Show(IntPtr parent);
    void SetFileTypes(); void SetFileTypeIndex(); void GetFileTypeIndex();
    void Advise(); void Unadvise();
    void SetOptions(uint options); void GetOptions(out uint options);
    void SetDefaultFolder(); void SetFolder(); void GetFolder(); void GetCurrentSelection();
    void SetFileName(); void GetFileName();
    void SetTitle([MarshalAs(UnmanagedType.LPWStr)] string title);
    void SetOkButtonLabel(); void SetFileNameLabel();
    void GetResult(out IShellItem result);
  }
  [ComImport, Guid("43826d1e-e718-42ee-bc55-a1e261c37bfe"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IShellItem {
    void BindToHandler(); void GetParent();
    void GetDisplayName(uint type, [MarshalAs(UnmanagedType.LPWStr)] out string path);
  }
  public static string Pick(IntPtr parent) {
    var dlg = (IFileDialog)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("dc1c5a9c-e88a-4dde-a5a1-60f82a20aef7")));
    IShellItem item = null;
    try {
      uint flags;
      dlg.GetOptions(out flags);
      dlg.SetOptions(flags | 0x20 | 0x40 | 0x100000); // folders, filesystem, no link dereferencing
      dlg.SetTitle("Choose the extracted 4K pack folder");
      int result = dlg.Show(parent);
      if (result == unchecked((int)0x800704C7)) return null;
      Marshal.ThrowExceptionForHR(result);
      dlg.GetResult(out item);
      string path;
      item.GetDisplayName(0x80058000, out path);
      return path;
    } finally {
      if (item != null) Marshal.ReleaseComObject(item);
      Marshal.ReleaseComObject(dlg);
    }
  }
}
'@
    }
    return [SceneryFolderPicker]::Pick($form.Handle)
  } catch {
    $dialog = [Windows.Forms.FolderBrowserDialog]::new()
    try {
      $dialog.ShowNewFolderButton=$false
      $dialog.Description='Choose the extracted 4K pack folder'
      if ($dialog.ShowDialog($form) -eq 'OK') { return $dialog.SelectedPath }
    } finally { $dialog.Dispose() }
  }
}
$folder.Add_TextChanged({
  if ($ui.loading) { return }
  Set-Choices $false
  $save.Enabled=$false
  $summary.Text='Press Enter or Rescan to check this folder before saving.'
  $status.Text='Previous selections cannot be used until the folder is checked.'
})
$folder.Add_KeyDown({
  if ($_.KeyCode -eq 'Enter') { $_.SuppressKeyPress=$true; Show-Inventory }
})
$browse.Add_Click({
  $selected=Select-PackFolder
  if ($selected) { $folder.Text=$selected; Show-Inventory }
})
$scan.Add_Click({ Show-Inventory })
$off.Add_Click({
  foreach ($box in $boxes) { $box.Checked=$false }
  $ui.dirty=$true
  $save.Enabled=$true
  Update-Summary
})
$general.Add_Click({ foreach ($box in $boxes) { $box.Checked=($box.Tag.status -eq 'Verified' -and $box.Tag.group -eq 'General') } })
$all.Add_Click({ foreach ($box in $boxes) { $box.Checked=($box.Tag.status -eq 'Verified') } })
$save.Add_Click({
  try {
    $selection=@($boxes | Where-Object Checked | ForEach-Object { $_.Tag })
    $approved=@()
    if ($selection.Count -and (!$ui.root -or (Resolve-SceneryPackInput $folder.Text) -cne $ui.root)) {
      throw 'Check the folder again before saving.'
    }
    foreach ($row in $selection) {
      if ($row.status -eq 'Experimental' -and !(Test-SceneryConsent $State $row)) {
        $warning="Unverified $($row.id) can run Java code with your account's permissions. Compatibility is unknown." +
          [Environment]::NewLine + $row.sha256 + [Environment]::NewLine + 'Trust this exact version?'
        if ([Windows.Forms.MessageBox]::Show($form,$warning,'Experimental module','YesNo','Warning','Button2') -ne 'Yes') { return }
        $approved += $row.sha256
      }
      $leaf = @{disc1_scenery='Disc1-4K';later_scenery='Discs2-4-4K'}[$row.id]
      if ($leaf) { $null = Resolve-SceneryPath (Join-Path $folder.Text $leaf) $true }
    }
    $preset = if (!$selection.Count) { 'off' } elseif ($selection.Count -eq 10) { 'complete' }
      elseif ($selection.Count -eq 2 -and !($selection | Where-Object group -ne 'General')) { 'essentials' } else { 'custom' }
    Save-SceneryProfile $State $ui.root $selection $approved $preset
    $null=[Windows.Forms.MessageBox]::Show($form,'Settings saved. Open Play HD to start the game.','HD Backgrounds','OK','Information')
    $form.DialogResult = 'OK'
  } catch { $status.Text=$_.Exception.Message }
})
$form.Add_Shown({ if ($folder.Text) { Show-Inventory } })
try { [void]$form.ShowDialog() } finally { $form.Dispose() }
