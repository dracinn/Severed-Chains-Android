param([Parameter(Mandatory)][string]$Launcher)
$ErrorActionPreference = 'Stop'
if(-not ('StudioLauncherManifest' -as [type])) {
  Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;

public static class StudioLauncherManifest {
  private static readonly IntPtr Manifest = new IntPtr(24);
  private static readonly IntPtr App = new IntPtr(1);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
  private static extern IntPtr LoadLibraryEx(string file, IntPtr handle, uint flags);
  [DllImport("kernel32.dll", SetLastError=true)]
  private static extern bool FreeLibrary(IntPtr module);
  private delegate bool LanguageCallback(IntPtr module, IntPtr type, IntPtr name, ushort language, IntPtr data);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
  private static extern bool EnumResourceLanguages(IntPtr module, IntPtr type, IntPtr name, LanguageCallback callback, IntPtr data);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
  private static extern IntPtr FindResourceEx(IntPtr module, IntPtr type, IntPtr name, ushort language);
  [DllImport("kernel32.dll", SetLastError=true)]
  private static extern int SizeofResource(IntPtr module, IntPtr resource);
  [DllImport("kernel32.dll", SetLastError=true)]
  private static extern IntPtr LoadResource(IntPtr module, IntPtr resource);
  [DllImport("kernel32.dll", SetLastError=true)]
  private static extern IntPtr LockResource(IntPtr resource);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
  private static extern IntPtr BeginUpdateResource(string file, bool discardExisting);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
  private static extern bool UpdateResource(IntPtr handle, IntPtr type, IntPtr name, ushort lang, byte[] data, int length);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
  private static extern bool EndUpdateResource(IntPtr handle, bool discard);

  public static byte[] Read(string path, out ushort language) {
    IntPtr module = LoadLibraryEx(path, IntPtr.Zero, 2);
    if (module == IntPtr.Zero) throw new Win32Exception();
    try {
      int count = 0;
      ushort selected = 0;
      LanguageCallback collect = (handle, type, name, lang, arg) => { selected = lang; count++; return true; };
      if (!EnumResourceLanguages(module, Manifest, App, collect, IntPtr.Zero)) throw new Win32Exception();
      if (count != 1) throw new InvalidOperationException("Expected one launcher manifest resource.");
      language = selected;
      IntPtr resource = FindResourceEx(module, Manifest, App, language);
      if (resource == IntPtr.Zero) throw new Win32Exception();
      IntPtr content = LockResource(LoadResource(module, resource));
      if (content == IntPtr.Zero) throw new Win32Exception();
      byte[] bytes = new byte[SizeofResource(module, resource)];
      Marshal.Copy(content, bytes, 0, bytes.Length);
      return bytes;
    } finally { FreeLibrary(module); }
  }

  public static void Write(string path, ushort language, byte[] bytes) {
    IntPtr update = BeginUpdateResource(path, false);
    if (update == IntPtr.Zero) throw new Win32Exception();
    if (!UpdateResource(update, Manifest, App, language, bytes, bytes.Length)) {
      int error = Marshal.GetLastWin32Error();
      EndUpdateResource(update, true);
      throw new Win32Exception(error);
    }
    if (!EndUpdateResource(update, false)) throw new Win32Exception();
  }
}
'@
}
$path = (Resolve-Path -LiteralPath $Launcher).Path
[uint16]$language = 0
$encoding = [Text.UTF8Encoding]::new($false)
[xml]$manifest = $encoding.GetString([StudioLauncherManifest]::Read($path, [ref]$language)).Trim([char]0xfeff, [char]0)
$applicationNs = 'urn:schemas-microsoft-com:asm.v3'
$codePageNs = 'http://schemas.microsoft.com/SMI/2019/WindowsSettings'
$application = $manifest.DocumentElement.GetElementsByTagName('application', $applicationNs) | Select-Object -First 1
if(-not $application) {
  $application = $manifest.CreateElement('asmv3', 'application', $applicationNs)
  $null = $manifest.DocumentElement.AppendChild($application)
}
$settings = $application.GetElementsByTagName('windowsSettings', $applicationNs) | Select-Object -First 1
if(-not $settings) {
  $settings = $manifest.CreateElement('asmv3', 'windowsSettings', $applicationNs)
  $null = $application.AppendChild($settings)
}
$active = $settings.GetElementsByTagName('activeCodePage', $codePageNs) | Select-Object -First 1
if(-not $active) {
  $active = $manifest.CreateElement('activeCodePage', $codePageNs)
  $null = $settings.AppendChild($active)
}
$active.InnerText = 'UTF-8'
$file = Get-Item -LiteralPath $path
$readOnly = $file.IsReadOnly
try {
  $file.IsReadOnly = $false
  [StudioLauncherManifest]::Write($path, $language, $encoding.GetBytes($manifest.OuterXml))
} finally {
  (Get-Item -LiteralPath $path).IsReadOnly = $readOnly
}
