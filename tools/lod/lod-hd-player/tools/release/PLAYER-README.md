# Install and play LOD HD Player

1. Extract the LOD HD Player ZIP to its own folder on Windows x64.
2. Extract the official [Severed Chains 3.0.0 Windows x64 ZIP](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains/releases/tag/release-3.0.0) to a separate folder. Have your four original NTSC-U BIN images or an existing version-5 `files` folder ready.
3. Double-click `Setup.cmd`. Select your Severed Chains folder and choose the media you have. If the stock launcher has already downloaded a compatible Java 25 installation, setup can reuse it. Otherwise, select a [Windows x64 Java 25 installation](https://docs.aws.amazon.com/corretto/latest/corretto-25-ug/downloads-list.html).
4. For optional field backgrounds, open `HD Backgrounds.cmd` in your installed Player folder before playing. Follow the instructions below.
5. Double-click `Play HD.cmd` or `Play Native.cmd`. The launcher checks your retail data before the game opens.

Player v0.1.4 and later install to `%LOCALAPPDATA%\LOD HD Player` by default. On a fresh install, Setup offers to copy saves from an earlier v0.1.3 or v0.1.2 Player folder if it finds any. The old folder stays available.

## Update the installed Player

Close the game, then run `Update.cmd` from the installed Player folder. It shows the available release, download size and summary, then asks whether to download the full ZIP. The updater checks the ZIP and its distribution index before applying the release. You can also extract a newer release to a separate folder and run its `Setup.cmd` against your managed install.

Upgrades leave your saves, settings, mods, corrections and imported packages in `state` as they are. Setup makes a one-time save backup in `.hd-control\saves-before-first-upgrade`. If you edited a file that came with the previous release (a runtime file, or a packaged `state` file such as `gamecontrollerdb.txt`), the upgrade installs the new release's copy, preserves yours in `.hd-control\preserved` and prints its exact path. If an update is interrupted, run a Player command again to recover the installation.

<details>
<summary>Advanced / CLI</summary>

- The batch files use Windows PowerShell 5.1. Ordinary setup uses a folder you can write to without elevation.
- Your original NTSC-U game media, or an existing qualified extracted version-5 `files` folder. Fresh setup takes four raw 2352-byte-sector BIN images, one per disc. It reads the images in place and creates a separate local extraction. Keep the original installation and discs outside the new install folder.
- The official [Severed Chains 3.0.0 Windows x64 ZIP](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains/releases/tag/release-3.0.0) supplies the required `gfx/intro.mp4` and `patches/replacements/chester.tim`. Unpack that ZIP in its own folder and give setup that folder as `-LocalSupport`, or select it when prompted. Setup verifies and copies both files by their expected relative paths. Keep the HD installation and any new native extraction outside the support folder.

## Setup options

Extract the release into a download folder separate from the install folder. Pass `-InstallRoot` to use a custom folder. Commands inside the installed folder select that folder automatically. Retain the download or the archive for repairs. Each play verifies the full native profile before enabling the game. `Play Native.cmd` uses zero HD properties.

To stream the objects from the ZIP, extract only the command files and `Release-Manager.ps1` to the download folder, then pass the full archive path to `Setup.cmd -Archive <path>` or to the PowerShell manager. Keep source and output roots disjoint.

To supply the disc folder on the command line, open Windows PowerShell in the download folder and use the example below. Set `-NativeDestination` to a new folder separate from your HD install, local support installation and disc images.

```powershell
.\Setup.cmd -JavaHome 'D:\Java\jdk25' `
  -LocalSupport 'D:\Local Severed Chains' -NativeDestination 'D:\Dart Retail Data' `
  -DiscFolder 'D:\Discs'
```

Fresh extraction requires at least 5 GiB free at the destination volume after allowing for the package and hydrated files. Budget about 7.3 GiB if the HD ZIP, installation and fresh extraction share a volume and you stream the objects from the ZIP. Existing-data intake needs the ZIP and approximately 2 GiB for hydration. Keep extra space for external prerequisites, player data and logs. Use shorter absolute paths if Windows rejects the selected locations.

## Use a battle animation correction

1. Download a compatible `.animcorr.json` or export one from LOD Character Studio.
2. Create `state/corrections` inside your install folder and place the file there. You can also use a single character subfolder, such as `state/corrections/albert`. The folder supports up to 512 correction files of up to 1 MiB each.
3. Run `Play HD.cmd`. The launcher reports how many files it discovered. The game logs whether a correction passed validation when its HD battle body loads and whether the matching animation applied it.

Restart Play HD after adding, replacing or moving corrections. The game matches corrections by character, calibrated HD body and decoded native animation. Additions that share the same native animation share its correction. When two compatible files target the same animation, the game uses the production animation for that scope. Move the extra file outside `state/corrections` and restart. Other compatible corrections can still apply.

To disable all user corrections, close the game and rename `state/corrections` to `state/corrections.disabled` (or create an empty file named `state/corrections.disabled` beside `state/corrections`), then restart Play HD. Rename the folder back (or remove the empty marker file) and restart to re-enable them. Play Native ignores user corrections.

## Verify, repair and remove

`Repair or Verify.cmd` verifies the active installation and the native-data profile without starting gameplay. For repair, run the manager with `-Action Repair` and the original archive or the extracted download. Repair restores missing managed files. If it reports a changed file, move that file aside yourself before retrying. The installer preserves modified or unknown files. If setup is interrupted, rerun Setup against the same install folder and media. Failed fresh extractions stay in the displayed scratch directory for diagnosis. Choose a new native destination for a subsequent fresh setup.

`Uninstall.cmd` removes only unchanged files recorded as owned by the installer. Saves, configuration, mods, user corrections, modified files, logs, external extracted data, Java and original media remain available. The local control folder may remain for recovery. For a new release installed alongside an older one, copy compatible corrections into the new installation's `state/corrections` directory.

Copy saves explicitly using `-Action ImportSave` or `-Action ExportSave`. For import, give `-SaveSource` a full path to an external `.dsav` and `-SaveDestination` a relative campaign path such as `My Campaign/start.dsav`. For export, pass that relative path as `-SaveSource` and a new full `.dsav` path as `-SaveDestination`. Existing destinations are preserved.

```powershell
& "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass `
  -File '.\Release-Manager.ps1' -Action ImportSave `
  -SaveSource 'D:\Old Player\state\saves\My Campaign\start.dsav' `
  -SaveDestination 'My Campaign/start.dsav'
```

Use `Get-FileHash -Algorithm SHA256 -LiteralPath 'D:\Downloads\LOD-HD-Player-v0.1.8-beta-win64.zip'` and compare the result with the checksum in `LOD-HD-Player-v0.1.8-beta-SHA256SUMS.txt`.

</details>

Diagnostics stay local. Report the release ID, scenario and steps to the HD project maintainer after reviewing your logs for private information. Read `runtime/notices` in the installed files for upstream license and attribution texts and the embedded third-party notices collected from the runtime dependencies.
## Optional field backgrounds

Open `HD Backgrounds.cmd` beside `Play HD.cmd` in your installed Player folder. The earlier `runtime\HD Backgrounds.cmd` shortcut still works. Download the [4k mod from qmqz](https://drive.google.com/drive/folders/1CxU0UhbBCANn4AnsIKWYmYQwGX2cTgZl?usp=drive_link), extract it outside Player, then select its folder containing `mods`. Leave the pack in that folder. Copying these JARs to Player's ordinary mods folder can cause conflicts.

Paste the extracted folder path or use Browse. Press Enter to check a pasted path. General selects the verified disc backgrounds. All verified also includes verified locations. Adjust individual boxes as needed and save. Saving with no boxes checked turns backgrounds off. Play HD uses the selection offline. Play Native ignores it. Select Off to disable all backgrounds. The external pack has known seams in some areas. A changed JAR can run arbitrary Java code with your account's permissions. Only approve experimental versions from a source you trust.
