# LOD Character Studio v0.4.0-beta companion game runtime

This Windows x64 package is the game that LOD Character Studio v0.4.0 (formerly HD Pose Studio) works with. It plays the packages and corrections you
make in Studio. It is separate from the LOD HD Player and never changes it.

## Limits of this beta

- Battle and field replacement packages work for all nine playable characters. Field replacement of characters other than Dart has had little testing in the game.
- A replacement keeps the character's weapon, using the HD weapon from the installed Player, or your own battle weapon made in Studio.
- See the release notes for what was and was not checked.

## You need

- Windows x64 and Java 25. If you have run Severed Chains once, Setup uses the Java it downloaded (`jdk25`).
- Your own extracted NTSC-U `files` folder, or your four original disc images.
- The extracted official Severed Chains 3.0.0 Windows x64 folder (two support files are copied from it).
- For HD: an installed **LOD HD Player v0.1.6-beta**. See below. Without it you can still play Native.

## HD uses the current Player, v0.1.6-beta

The companion reads HD character assets from your installed Player. Install the Player first:

1. Download it from <https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.6-beta> and run its
   `Setup.cmd`. By default it installs to `%LOCALAPPDATA%\LOD HD Player`.
2. When the companion's Setup finds the Player there, press Enter to use it. If you installed it elsewhere, type that
   installation's `runtime` folder.

The HD assets stay in the Player's folder. Keep it installed while you use the companion. Assets from older Players
(`v0.1.5-beta` and earlier) are not accepted, and you do not need an older Player.

## Upgrading from the v0.3.3, v0.3.2, v0.3.1 or v0.3 companion

Close the old game and run the new `Setup.cmd`. This companion installs **beside** the old one, into
`%LOCALAPPDATA%\LOD HD Studio Companion 0.4.0`, and copies your saves, corrections, packages and settings across. It
only reads the old installation, so the old one keeps working until you remove it with its own `Uninstall.cmd`.

If you installed the old companion somewhere else, name it: `.\Setup.cmd -UpgradeFrom "D:\your\old companion"`. To
start empty, use `.\Setup.cmd -NoUpgrade`.

## Install

Unzip into a temporary folder and run `Setup.cmd`. It installs to `%LOCALAPPDATA%\LOD HD Studio Companion 0.4.0`.
Keep the unzipped folder: the commands below are in it.

| Command | Does |
|---|---|
| `Play HD.cmd` | Plays with HD assets, your active replacement packages and corrections |
| `Play Native.cmd` | Plays the original models |
| `Live Game.cmd` | Same as Play HD, with the local-only bridge that Studio connects to |
| `Repair or Verify.cmd` | Checks the installed files |
| `Uninstall.cmd` | Removes installed files and keeps your saves, packages and corrections |

To restore missing files run `Setup.cmd` again. A file you changed is never overwritten; move it aside first.

## Use with Studio

Studio finds this companion in the default folder, while it is running, or in a `LOD HD Studio Companion` folder
beside the default one. Otherwise choose this installation, or its `state` folder,
in Studio's Package tab, and its `corrections` folder with **File → Set Game Corrections Folder…**
(create it if needed).

To connect Studio to a running game, start `Live Game.cmd`, open Studio's **Live Game** tab and choose **Connect**.
Studio finds one running game by itself. If it does not, set View to **Advanced**, expand **Live Game diagnostics**
and enter the full path of `state\.launch\live-session.json` as the **Session file**. The bridge listens on this
computer only. Keep the session file private.

Saves are separate from your Player. Copy one across with the command below. Write the destination with a forward
slash; a backslash is refused.

```powershell
.\Release-Manager.ps1 -Action ImportSave -SaveSource "C:\path\to\save.dsav" -SaveDestination "My Campaign/save.dsav"
```
