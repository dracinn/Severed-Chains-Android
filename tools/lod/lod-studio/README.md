<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/hero-dark.jpg" />
  <source media="(prefers-color-scheme: light)" srcset="assets/hero-light.jpg" />
  <img alt="LOD Character Studio — The Legend of Dragoon Modding Suite" src="assets/hero-dark.jpg" width="100%" />
</picture>

<br /><br />

<a href="https://github.com/daemon2007/LOD-Studio/releases/latest"><img src="assets/btn-download-studio.svg" alt="Download LOD Studio" height="40" /></a>
&nbsp;
<a href="https://github.com/daemon2007/LOD-HD-Player"><img src="assets/btn-player.svg" alt="LOD HD Player" height="40" /></a>
&nbsp;
<a href="https://github.com/daemon2007/LOD-HD-Assets/releases"><img src="assets/btn-assets.svg" alt="Starter Assets" height="40" /></a>
&nbsp;
<a href="https://daemon2007.github.io/LOD-HD-Player/"><img src="assets/btn-live-showcase.svg" alt="Interactive Showcase" height="40" /></a>

<br /><br />

<sub><b>Windows 10/11 x64</b> &nbsp;·&nbsp; Portable Java 25 Bundled &nbsp;·&nbsp; <b>v0.4.0-beta</b> &nbsp;·&nbsp; Paired with Player <b>v0.1.6-beta to v0.1.8-beta</b></sub><br />
<sub><b>LOD Character Studio</b> (formerly HD Pose Studio) — unofficial, noncommercial character import, weapon &amp; animation suite for <i>The Legend of Dragoon HD Remaster</i>.</sub>

</div>

<br />

## Workspace Preview

<p align="center">
  <img src="assets/studio-workspace.jpg" alt="LOD Character Studio Workspace Preview" width="100%" />
</p>

---

## Capabilities

<table>
  <tr>
    <td width="33.3%" valign="top">
      <h3>9-Character &amp; Weapon Import</h3>
      <p>Import custom battle and field models for all 9 playable characters with updated <code>12B.1-8</code> calibration, improved unarmed field hands, reversible skin-weight optimization, and custom battle weapons &amp; animated bows.</p>
    </td>
    <td width="33.3%" valign="top">
      <h3>Diagnostics &amp; Live Game</h3>
      <p>Inspect animation diagnostics with single-clip safe-fix preview and undo, apply default walk/run fixes shared with Player, connect to the Companion runtime for Live Game preview, and export portable <code>.animcorr.json</code> fixes.</p>
    </td>
    <td width="33.3%" valign="top">
      <h3>Interactive Academy v27</h3>
      <p>Bundled offline learning track updated for <code>v0.4.0-beta</code>, all 9 characters, custom battle weapons/bows, and Player <code>v0.1.6-beta</code> — press <b>F1</b> anytime inside Studio to launch.</p>
    </td>
  </tr>
</table>

---

## Quick Start

1. **Download Studio:** Get [`LOD-Character-Studio-v0.4.0-beta-win64.zip`](https://github.com/daemon2007/LOD-Studio/releases/download/v0.4.0-beta/LOD-Character-Studio-v0.4.0-beta-win64.zip) (63.4 MiB) from [Releases](https://github.com/daemon2007/LOD-Studio/releases/latest) and extract into a new, writable ASCII folder. *(Studio does not have an `Update.cmd`; download new releases here.)*
2. **Add Starter Assets:** Download **Kongol Starter Assets** (`M3-4B1_STUDIO_STARTER_ASSETS.zip`) from [LOD-HD-Assets Releases](https://github.com/daemon2007/LOD-HD-Assets/releases) and extract into the same folder as `LOD Character Studio.exe`.
3. **Launch &amp; Learn:** Double-click **`Launch Studio.cmd`** and press **F1** (or **Help → Open the full user manual**) to start **Interactive Academy v27**.
4. **Live Preview (Optional):** Download [`LOD-Character-Studio-v0.4.0-beta-companion-win64.zip`](https://github.com/daemon2007/LOD-Studio/releases/download/v0.4.0-beta/LOD-Character-Studio-v0.4.0-beta-companion-win64.zip) (109.7 MiB) and run `Setup.cmd`. For HD mode, point it to your installed Player `v0.1.6-beta`, `v0.1.7-beta` or [`v0.1.8-beta`](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.8-beta) runtime folder *(Setup's prompt still says `v0.1.6-beta` but accepts versions up to `v0.1.8-beta`; `v0.1.5-beta` and earlier are refused. If the Companion's Setup stops with `Canonical Ogg digest mismatch`, that is its older audio check, not your Player version; it needs a Studio update)*.

<details>
<summary><b>Upgrading, Authoring Packs &amp; Known Beta Limits (v0.4.0-beta)</b></summary>
<br />

- **Recalibrate earlier imports:** Characters imported in earlier Studio versions keep their old calibration until you recalibrate or import them again. Hand-made weight repairs are not applied automatically to a new import of the same model.
- **Full 9-Character Authoring:** Extract **Authoring Assets Part 1 &amp; 2** from [LOD-HD-Assets Releases](https://github.com/daemon2007/LOD-HD-Assets/releases) into your Studio root and generate prepared battle timelines locally per the [Battle Clip Library Policy](https://github.com/daemon2007/LOD-HD-Assets/blob/main/BATTLE_CLIP_LIBRARY_POLICY.md).
- **Not in this release:** Replacing NPC models, and batch auto-fix across many clips at once.
- **Known limits:** Safe-fix Apply was not exercised on screen (Preview ran, sample produced no accepted repair); live preview of a battle correction was not exercised in the packaged `v0.4.0` smoke (outside-battle field Live Game passed with clean exit); 3 Windows `FilesystemPrivilege` symlink tests were skipped on the qualification host; four Academy v27 pictures remain from `v0.3` (`blending.png`, `package-confirmed.png`, `live-session-box.png`, `live-connected.png`); safe-fix over-rejection audit on built-in battle rigs carrying a weapon and extra edge-case safe-fix fixtures are deferred to the next release. See [Known Limitations](https://github.com/daemon2007/LOD-HD-Documentation/blob/main/KNOWN_LIMITATIONS.md).

</details>

<details>
<summary><b>Release Checksums (v0.4.0-beta)</b></summary>
<br />

| File | Bytes | SHA-256 |
| --- | ---: | --- |
| `LOD-Character-Studio-v0.4.0-beta-win64.zip` | 66,477,540 | `38260bae0ce3e72afa98d3080b424b49688b5f3c4a1ca925b3c602bd2095c864` |
| `LOD-Character-Studio-v0.4.0-beta-companion-win64.zip` | 115,024,983 | `e8017eb4d4239dd701d83e63b97a3a366e90932cd7b1659bf2790d6b295b9705` |
| `LOD-Character-Studio-v0.4.0-beta-academy-v27-learner.zip` | 16,380,611 | `b858742a8b7ed6af72833ca84dc095fb30aa3273086471148c5b64ddfc87eb3c` |
| `LOD-Character-Studio-v0.4.0-beta-studio-source.zip` | 2,566,979 | `298787755aee92e234d92ea56c6a415d328eea17051a5ed7abafa34d7095c802` |
| `LOD-Character-Studio-v0.4.0-beta-engine-source.zip` | 2,678,059 | `8c279b4e8599d02808b56f04c44a2af4a4e53fe8966e9556a816454387af882b` |
| `LOD-Character-Studio-v0.4.0-beta-companion-third-party-source.zip` | 78,245,081 | `c86e4bd22bc6f4958fcd9408aa65161bf5201066112b5d80a3a4974187598f8e` |
| `LOD-Character-Studio-v0.4.0-beta-SHA256SUMS.txt` | 717 | `1ce32baa028b66bcf1ca09ae8d737b4ac036849c20ca99fab34f80920e123e1d` |

</details>

---

## Project Ecosystem

| Repository | Purpose | Latest |
| --- | --- | --- |
| **[LOD-HD-Player](https://github.com/daemon2007/LOD-HD-Player)** | Modified Severed Chains engine, Windows Player installer &amp; updater | [`v0.1.8-beta`](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.8-beta) |
| **[LOD-Studio](https://github.com/daemon2007/LOD-Studio)** | LOD Character Studio (formerly HD Pose Studio): 9-character &amp; weapon importer, animation diagnostics &amp; Interactive Academy v27 | [`v0.4.0-beta`](https://github.com/daemon2007/LOD-Studio/releases/tag/v0.4.0-beta) |
| **[LOD-HD-Assets](https://github.com/daemon2007/LOD-HD-Assets)** | Starter packs, 9-character authoring rigs, weapons &amp; clip policy | [Releases](https://github.com/daemon2007/LOD-HD-Assets/releases) |
| **[LOD-HD-Documentation](https://github.com/daemon2007/LOD-HD-Documentation)** | Install guides, Academy onboarding, known limitations &amp; contributing | [Handbook](https://github.com/daemon2007/LOD-HD-Documentation) |

<p align="center">
  <sub>
    <a href="https://github.com/daemon2007/LOD-HD-Documentation/blob/main/STUDIO_FIRST_STEPS.md">Studio First Steps</a> &nbsp;·&nbsp;
    <a href="https://github.com/daemon2007/LOD-HD-Documentation/blob/main/ACADEMY_PRACTICE.md">Academy Practice</a> &nbsp;·&nbsp;
    <a href="BUILD.md">Build from Source</a> &nbsp;·&nbsp;
    <a href="LICENSE">License</a> &nbsp;·&nbsp;
    <a href="CREDITS">Credits</a> &nbsp;·&nbsp;
    <a href="THIRD_PARTY.md">Third-Party Notices</a>
  </sub>
</p>
