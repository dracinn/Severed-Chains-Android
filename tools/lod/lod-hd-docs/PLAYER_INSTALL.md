# Install and Play on Windows (`LOD HD Player v0.1.8-beta`)

> **Only need one download from this project:** Go to **[LOD-HD-Player `v0.1.8-beta`](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.8-beta)** and download [**`LOD-HD-Player-v0.1.8-beta-win64.zip`**](https://github.com/daemon2007/LOD-HD-Player/releases/download/v0.1.8-beta/LOD-HD-Player-v0.1.8-beta-win64.zip) (`792.3 MiB`). You do **not** need the source ZIPs or LOD Character Studio just to play. *(Already on `v0.1.5-beta` or later? Just run `Update.cmd` in your existing install.)*

---

## 1. What You Need Before Starting

1. **Windows 10/11 (64-bit)** — uses built-in Windows PowerShell 5.1 (works whether launched by double-click or from PowerShell 7).
2. **Official [Severed Chains 3.0.0 (Windows x64)](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains/releases/tag/release-3.0.0)** — unzip it into its own folder (keep its `gfx/intro.mp4` and `patches/replacements/chester.tim` files intact).
3. **[Java 25 (Windows x64)](https://docs.aws.amazon.com/corretto/latest/corretto-25-ug/downloads-list.html)** — if you already ran official Severed Chains, Setup can automatically detect and reuse its Java 25.
4. **Your own 4 NTSC-U PS1 discs** (`.bin` disc images) — *or* an already extracted Severed Chains `files` folder. ([Upstream media guidance](https://legendofdragoon.org/projects/severed-chains/))
5. **Free disk space:** About `7.5 GiB` free for a fresh 4-disc extraction (or `~2.5 GiB` if reusing an existing `files` folder).

---

## 2. Install (5 Steps)

1. **Unzip** `LOD-HD-Player-v0.1.8-beta-win64.zip` into its own writable folder (separate from your Severed Chains 3.0.0 folder).
2. **Double-click `Setup.cmd`** and answer the prompts to select:
   - Your official Severed Chains 3.0.0 folder
   - Java 25 (if not detected automatically)
   - Your 4 disc `.bin` images (or your existing extracted `files` folder)
3. **Wait for setup to finish.** By default, the Player installs to `%LOCALAPPDATA%\LOD HD Player`.
4. *(Optional)* **Double-click `HD Backgrounds.cmd`** in your installed Player folder to configure `qmqz`'s external 4K field background pack (see Section 4 below).
5. **Play:** Double-click **`Play HD.cmd`** (or **`Play Native.cmd`** anytime to return to original PS1 models and backgrounds).

> **Important notes for first-time players:**
> - **Windows SmartScreen:** Beta scripts/binaries are not yet code-signed. If Windows shows *"Windows protected your PC"*, click **More info → Run anyway**.
> - **First launch takes several minutes:** Setup and each launch verify your game files (`114,307` files) before opening the game window. Leave the console window open until the title screen appears.

---

## 3. Upgrading from an Earlier Beta

- **From `v0.1.5-beta` or later:** Double-click **`Update.cmd`** inside your existing `%LOCALAPPDATA%\LOD HD Player` folder. It downloads `v0.1.8-beta`, verifies its SHA-256 checksum, and upgrades in place while preserving your saves, `scenery.json`, `scenery-trust/`, settings, and user files.
- **From `v0.1.4-beta` or earlier:** Download [`LOD-HD-Player-v0.1.8-beta-win64.zip`](https://github.com/daemon2007/LOD-HD-Player/releases/download/v0.1.8-beta/LOD-HD-Player-v0.1.8-beta-win64.zip), extract it into a new folder, and run **`Setup.cmd`** (upgrades in place or installs side by side and offers to copy your saves).
- **Saved pose corrections:** Pose corrections saved against pre-`v0.1.6` built-in models no longer load; re-create them on the updated models if needed. Your game saves are unaffected.

---

## 4. Optional 4K Field Backgrounds (Credit: `qmqz`)

Optional 4K field background artwork is provided separately by **`qmqz`**. Both links below carry the same file:

- **Official download:** https://drive.google.com/drive/folders/1CxU0UhbBCANn4AnsIKWYmYQwGX2cTgZl
- **Alternate download (approved by qmqz):** https://drive.google.com/file/d/116NG_674djfnOzG64J9LFJxvcxrS74uX/view

1. Extract the pack to its own folder **outside** your Player installation. Do **not** copy its JARs into `state/mods`.
2. Open **`HD Backgrounds.cmd`** beside `Play HD.cmd` in your installed Player folder.
3. Paste the extracted folder path (or click **Browse**) and press Enter to scan the folder containing `mods`.
4. Choose **General** (verified disc backgrounds) or **All verified**, adjust individual boxes as needed, and click **Save** (saving with no boxes checked turns backgrounds off).
5. Launch **`Play HD.cmd`** to use your selection offline, or **`Play Native.cmd`** anytime for original PS1 models and backgrounds (no scenery properties or JARs are staged).

**Ten-fingerprint verification & security:** Player ships ten pinned SHA-256 fingerprints (and no pack data or JARs) in `runtime/scenery-seed.json`: `disc1_scenery`, `later_scenery`, `seles_village`, `seles_overlook`, `seles_parents`, `fletz_entrance`, `fletz_canal_bridge`, `fletz_crystal_shop`, `fletz_city`, and `donau_city`. Any module whose SHA-256 differs is flagged **Experimental** and requires explicit consent before loading. A changed JAR can execute arbitrary Java code with your Windows account permissions — only approve Experimental versions from a source you trust. The external pack has visible seams in some areas and significantly increases graphics memory (VRAM) usage.

---

## 5. Launcher Shortcuts

| Action | Double-click |
| --- | --- |
| Play with HD models & lighting enabled | `Play HD.cmd` |
| Play with original PS1 models & backgrounds | `Play Native.cmd` |
| Configure optional 4K field backgrounds | `HD Backgrounds.cmd` |
| Update in place to newer releases | `Update.cmd` |
| Check / repair installed files | `Repair or Verify.cmd` |
| Uninstall (keeps your saves & settings) | `Uninstall.cmd` |

---

<details>
<summary><strong>Advanced: Command-Line Setup, Save Import &amp; Checksum Verification</strong></summary>

### Custom install path / repeatable PowerShell setup
```powershell
.\Setup.cmd -JavaHome 'D:\Java\jdk25' `
  -LocalSupport 'D:\Local Severed Chains' -NativeDestination 'D:\Dart Retail Data' `
  -DiscFolder 'D:\Discs'
```
To reuse existing extracted game data, pass `-RetailFiles 'D:\Existing Local Data\files'` in place of `-NativeDestination` and `-DiscFolder`. Pass the same `-InstallRoot` to other commands if you changed the default (`%LOCALAPPDATA%\LOD HD Player`).

### Verify ZIP checksum
```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath '.\LOD-HD-Player-v0.1.8-beta-win64.zip'
```
Compare against `LOD-HD-Player-v0.1.8-beta-SHA256SUMS.txt` (`3e7325ae4a7d9e33348c3888e6eef8d2f51d7ebdc7baa230e4b9b1dfd8f5bfc0`).

### Manual save import
```powershell
& "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass `
  -File '.\Release-Manager.ps1' -Action ImportSave `
  -SaveSource 'D:\Old Player\state\saves\My Campaign\start.dsav' `
  -SaveDestination 'My Campaign/start.dsav'
```

### Troubleshooting
- **`Canonical Ogg digest mismatch`:** Fixed in `v0.1.8-beta`. Download it, extract it into a new folder, and run `Setup.cmd` with the `files` folder you already have. If Setup still names an audio file, extract your discs again with this version.
- **Profile mismatch:** Setup requires an exact NTSC-U version-5 retail profile (`114,307` files — four raw 2352-byte-sector `.bin` images or a matching extraction). The 41 converted music and voice files may differ slightly between PCs; Setup accepts them if they are complete, undamaged and the right length.
- **Interrupted setup:** Keep the scratch diagnostic folder, rerun against the same install root, and pick a fresh `-NativeDestination` if the previous folder is occupied.
- **Repair:** `Release-Manager.ps1 -Action Repair` preserves modified files; if it flags a modified managed file, move your copy aside before retrying.

</details>

---

[Install Community Animation Fixes](PLAYER_CORRECTION_ACTIVATION_GUIDE.md) · [Known Limitations](KNOWN_LIMITATIONS.md) · [LOD Character Studio (`v0.4.0-beta`)](STUDIO_FIRST_STEPS.md)
