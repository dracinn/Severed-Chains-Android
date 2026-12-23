# First Steps in LOD Character Studio (`v0.4.0-beta`)

> **Just want to play the HD game?** Use [**LOD HD Player (`v0.1.8-beta`)**](PLAYER_INSTALL.md) instead.

**LOD Character Studio** (formerly HD Pose Studio) lets you inspect native PS1 actors, edit HD animations, check animation diagnostics with single-clip safe-fix preview, import **custom battle weapons and animated bows**, and import custom rigged 3D models for **all nine playable characters** — in **battle and outside battle (field)** (outside-battle weapons and wings remain the game's own). No previous Studio installation is required.

---

## Part 1: Install Studio (Standalone — No Player Needed)

*Java is bundled inside Studio. Studio does not have an `Update.cmd`; download new releases from the Releases page.*

1. **Download two ZIPs:**
   - [**`LOD-Character-Studio-v0.4.0-beta-win64.zip`**](https://github.com/daemon2007/LOD-Studio/releases/download/v0.4.0-beta/LOD-Character-Studio-v0.4.0-beta-win64.zip) (`63.4 MiB`) from [LOD-Studio `v0.4.0-beta`](https://github.com/daemon2007/LOD-Studio/releases/tag/v0.4.0-beta)
   - [**`M3-4B1_STUDIO_STARTER_ASSETS.zip`**](https://github.com/daemon2007/LOD-HD-Assets/releases/download/v0.1.0-beta/M3-4B1_STUDIO_STARTER_ASSETS.zip) (`43.7 MiB`) from [LOD-HD-Assets `v0.1.0-beta`](https://github.com/daemon2007/LOD-HD-Assets/releases/tag/v0.1.0-beta)
2. **Unzip Studio** into a new, writable folder with a simple path (e.g., `C:\Tools\LOD-Character-Studio` — avoid `Program Files`, non-English characters, or extracting over an older Studio).
3. **Unzip Starter Assets** into the **same folder** containing `LOD Character Studio.exe`.
4. **Launch:** Double-click **`Launch Studio.cmd`** and select your extracted NTSC-U game `files` folder (`SCUS_944.91`). *(Leave blank to open Studio for offline editing only.)*
   - *Windows SmartScreen:* Beta binaries are unsigned — click **More info → Run anyway**.
5. **Press `F1`** on any panel to open the built-in **Interactive Academy v27** lesson.

---

<a id="companion-game-to-play-your-changes"></a>

## Part 2: Companion Game (Optional — Play Your Changes In-Game)

You need:
- [**`LOD-Character-Studio-v0.4.0-beta-companion-win64.zip`**](https://github.com/daemon2007/LOD-Studio/releases/download/v0.4.0-beta/LOD-Character-Studio-v0.4.0-beta-companion-win64.zip) (`109.7 MiB`)
- Windows x64 **[Java 25](https://docs.aws.amazon.com/corretto/latest/corretto-25-ug/downloads-list.html)**, official **[Severed Chains 3.0.0 (Windows x64)](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains/releases/tag/release-3.0.0)**, your NTSC-U `files` folder or four `.bin` disc images, and **[LOD HD Player (`v0.1.6-beta` to `v0.1.8-beta`)](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.8-beta)** for HD mode *(Setup's prompt still prints `v0.1.6-beta` but accepts versions up to `v0.1.8-beta`; `v0.1.5-beta` and earlier are refused; without a Player, the Companion runs Native. If the Companion's Setup stops with `Canonical Ogg digest mismatch`, that is its older audio check, not your Player version; it needs a Studio update)*.

**Install & wire up:**
1. Unzip the Companion ZIP into its own folder and double-click **`Setup.cmd`**. It auto-detects `%LOCALAPPDATA%\LOD HD Player\runtime` and installs to `%LOCALAPPDATA%\LOD HD Studio Companion 0.4.0` without modifying your Player.
2. Launch with **`Play HD.cmd`**, **`Play Native.cmd`**, or **`Live Game.cmd`**.
3. Studio automatically finds your Companion (default folder, running game, or custom folder). Use **File → Character Replacements** to switch any character (In battle / Outside battle) or custom battle weapon between your custom package and the built-in model anytime.

[Live Game Guide](LIVE_GAME.md) · [Known Limitations](KNOWN_LIMITATIONS.md)

---

<a id="upgrading-from-v03-beta"></a>

## Upgrading from `v0.3.3-beta` or Older

1. Close Studio and any running game.
2. Unzip Studio `v0.4.0-beta` into a **new** folder and extract `M3-4B1_STUDIO_STARTER_ASSETS.zip` into it.
3. Copy (do not move) `state` and `library\pose-studio\outputs` (if present) from your old Studio folder into the new one.
4. Run `Setup.cmd` from the `v0.4.0-beta` Companion. It installs side by side into `%LOCALAPPDATA%\LOD HD Studio Companion 0.4.0` and copies your saves, packages, corrections, and settings from an earlier `v0.3.x` Companion.
5. Re-select the new Companion's `state` folder in the Package tab and in **File → Set Game Corrections Folder…** if copied settings still point to an older folder.
6. **Recalibrate earlier imports:** Characters imported in earlier Studio versions retain their old calibration until you recalibrate or import them again. Hand-made weight repairs are not applied automatically to a new import of the same model.
