<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/hero-dark.jpg" />
  <source media="(prefers-color-scheme: light)" srcset="assets/hero-light.jpg" />
  <img alt="LOD HD Player — The Legend of Dragoon Community Remaster" src="assets/hero-dark.jpg" width="100%" />
</picture>

<br /><br />

<a href="https://github.com/daemon2007/LOD-HD-Player/releases/latest"><img src="assets/btn-download-player.svg" alt="Download HD Player" height="40" /></a>
&nbsp;
<a href="https://daemon2007.github.io/LOD-HD-Player/"><img src="assets/btn-live-showcase.svg" alt="Interactive Showcase" height="40" /></a>
&nbsp;
<a href="https://www.youtube.com/watch?v=Z8pGTjOpOmM"><img src="assets/btn-watch-demo.svg" alt="Watch Demo" height="40" /></a>
&nbsp;
<a href="https://github.com/daemon2007/LOD-Studio"><img src="assets/btn-lod-studio.svg" alt="LOD Character Studio" height="40" /></a>

<br /><br />

<sub><b>Windows 10/11 x64</b> &nbsp;·&nbsp; Built on <a href="https://github.com/Legend-of-Dragoon-Modding/Severed-Chains">Severed Chains 3.0.0</a> &nbsp;·&nbsp; <b>v0.1.8-beta</b> &nbsp;·&nbsp; <a href="LICENSE">AGPL-3.0</a></sub><br />
<sub>Unofficial, noncommercial community beta. No original PS1 game files are included — supply your own NTSC-U <i>The Legend of Dragoon</i> discs.</sub>

</div>

<br />

## Visual Comparison

Explore the full **[Interactive Before / After Drag Showcase →](https://daemon2007.github.io/LOD-HD-Player/#compare)**

<table>
  <tr>
    <td width="50%">
      <a href="https://daemon2007.github.io/LOD-HD-Player/#compare">
        <img src="assets/compare-queenfury.jpg" alt="Queen Fury Party 4K Native PS1 vs HD Remaster" width="100%" />
      </a>
    </td>
    <td width="50%">
      <a href="https://daemon2007.github.io/LOD-HD-Player/#compare">
        <img src="assets/compare-albert.jpg" alt="Albert and Dart 4K Native PS1 vs HD Remaster" width="100%" />
      </a>
    </td>
  </tr>
</table>

<p align="center">
  <a href="https://www.youtube.com/watch?v=Z8pGTjOpOmM">
    <img src="assets/video-thumb.jpg" alt="Watch the Legend of Dragoon HD Remaster Showcase on YouTube" width="100%" />
  </a>
</p>

---

## Highlights

<table>
  <tr>
    <td width="33.3%" valign="top">
      <h3>9-Hero Roster + HD Lighting</h3>
      <p>Recalibrated battle and unarmed outside-battle models for <b>Dart (V3)</b> and all 8 companions, select story bosses including <b>Fruegel (field)</b>, and <b>HD character &amp; rigid-prop lighting on by default</b> in <code>Play HD</code> (plus the locale-neutral XA Opus fix).</p>
    </td>
    <td width="33.3%" valign="top">
      <h3>Optional 4K Field Backgrounds</h3>
      <p>Configure <b>qmqz</b>'s external 4K background pack offline via <code>HD Backgrounds.cmd</code> beside <code>Play HD.cmd</code>, with pinned SHA-256 verification. <code>Play Native.cmd</code> ignores backgrounds and HD models completely.</p>
    </td>
    <td width="33.3%" valign="top">
      <h3>Custom Weapons &amp; In-Place Updates</h3>
      <p>Use custom battle models, weapons, animated bows, and <code>.animcorr.json</code> fixes built in <a href="https://github.com/daemon2007/LOD-Studio">LOD Character Studio v0.4.0-beta</a>. Update in place from <code>v0.1.5-beta</code> or <code>v0.1.6-beta</code> with <code>Update.cmd</code>.</p>
    </td>
  </tr>
</table>

---

## Quick Start

1. **Download** [`LOD-HD-Player-v0.1.8-beta-win64.zip`](https://github.com/daemon2007/LOD-HD-Player/releases/download/v0.1.8-beta/LOD-HD-Player-v0.1.8-beta-win64.zip) (792.3 MiB) from [Releases](https://github.com/daemon2007/LOD-HD-Player/releases/latest) and extract into a writable folder.
2. **Run `Setup.cmd`** — point it to your official [Severed Chains 3.0.0](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains/releases/tag/release-3.0.0) folder and your 4 NTSC-U `.bin` discs (or existing extracted `files` folder).
3. *(Optional)* **Run `HD Backgrounds.cmd`** in your installed Player folder to configure qmqz's 4K field background pack (see below).
4. **Launch `Play HD.cmd`** to play in HD, or **`Play Native.cmd`** anytime for original PS1 models and backgrounds.

## Optional 4K Field Backgrounds (Credit: `qmqz`)

Optional 4K field background artwork is provided separately by **`qmqz`**. All three links below carry the same file:

- **Official download:** https://drive.google.com/drive/folders/1CxU0UhbBCANn4AnsIKWYmYQwGX2cTgZl
- **Alternate download (approved by qmqz):** https://drive.google.com/file/d/116NG_674djfnOzG64J9LFJxvcxrS74uX/view
- **Second alternate download (OneDrive, approved by qmqz):** https://1drv.ms/u/c/b3012d88a0f49a69/IQCChYJ-1MfYTKGD2Kwjxk19AUSH_IOK_4qnl7ZhiYafLEo?e=VddH4W

Extract the pack **outside** your Player folder (do **not** copy its JARs into `state/mods`), open **`HD Backgrounds.cmd`** beside `Play HD.cmd`, select the extracted folder containing `mods`, pick **General** or **All verified**, and click **Save**. Player ships ten pinned SHA-256 fingerprints in `runtime/scenery-seed.json` (and no pack data or JARs); modified modules are flagged **Experimental** and require explicit consent because JARs can run arbitrary Java code with your Windows account permissions. Known limits: visible seams in some areas and higher VRAM usage. Full guide: [External Scenery Guide](docs/external-scenery.md).

<details>
<summary><b>Requirements, Lighting Options &amp; Known Limits</b></summary>
<br />

- **OS:** Windows 10 or Windows 11 (64-bit) — uses built-in Windows PowerShell 5.1 (works whether launched by double-click or from PowerShell 7).
- **Game Media:** Your own 4 NTSC-U PS1 discs (`.bin` images) or an existing Severed Chains extracted `files` folder.
- **Base Engine:** Official [Severed Chains 3.0.0 (Windows x64)](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains/releases/tag/release-3.0.0), unzipped into its own folder.
- **Java 25:** [Windows x64 Java 25](https://docs.aws.amazon.com/corretto/latest/corretto-25-ug/downloads-list.html) — if you already ran official Severed Chains, `Setup.cmd` automatically reuses its Java 25.
- **SmartScreen &amp; Verification:** Beta binaries are unsigned (click **More info → Run anyway** if SmartScreen prompts). Setup and each launch verify your game files (`114,307` files) before opening — leave the console window open until the title screen appears.
- **HD character &amp; rigid-prop lighting (on by default in `Play HD`):** `hd.lighting` defaults to `lit` (colour scale `1.0`) and `hd.lighting.propPartRotation` defaults to `true`. Opt out with `-Dhd.lighting=unlit`, adjust scale with `-Dhd.lighting.scale=<float>` in `(0, 2]`, or restore character-root lighting for rigid props with `-Dhd.lighting.propPartRotation=false` (or `-HdPropRootLighting` in HD mode on `Launch-ContributorLive.ps1`). Bodies, two-part props, legacy rendering, and Native mode are unaffected by the prop-rotation setting.
- **Known limits (`v0.1.8-beta`):** External 4K backgrounds have visible seams in some areas and higher VRAM usage; cut 57 was not separately seen (same module as cut 725); Kongol's stomach armor can break slightly in some battle poses and extreme poses can leave a small crease under his chin; unarmed field Miranda was not reached in live review; Dragoon Dart remains unexercised on V3; hosted background catalog updates &amp; revocation are deferred to a later release; LOD Character Studio `v0.4.0-beta` still has the older, stricter audio check; 4 carried dependency advisories (bundled libraries unchanged since `v0.1.7-beta`). See [Known Limitations](https://github.com/daemon2007/LOD-HD-Documentation/blob/main/KNOWN_LIMITATIONS.md).

</details>

<details>
<summary><b>Upgrading from an Earlier Beta</b></summary>
<br />

- **From `v0.1.5-beta` or later:** Run **`Update.cmd`** in your existing `%LOCALAPPDATA%\LOD HD Player` install. It downloads `v0.1.8-beta`, verifies its SHA-256, and upgrades in place while preserving your saves, `scenery.json`, `scenery-trust/`, settings, and user files.
- **From `v0.1.4-beta` or earlier:** Download [`LOD-HD-Player-v0.1.8-beta-win64.zip`](https://github.com/daemon2007/LOD-HD-Player/releases/download/v0.1.8-beta/LOD-HD-Player-v0.1.8-beta-win64.zip), extract it into a new folder, and run **`Setup.cmd`** (upgrades in place or installs side by side and offers to copy your saves).
- **If an earlier version stopped with `Canonical Ogg digest mismatch`:** Download `v0.1.8-beta`, extract it into a new folder, and run **`Setup.cmd`** with the `files` folder you already have. Most players won't need to extract their discs again.
- **Saved pose corrections:** Pose corrections saved against pre-`v0.1.6` built-in models no longer load; re-create them on the updated models if needed. Game saves are unaffected.

</details>

<details>
<summary><b>Verification &amp; Release Checksums (v0.1.8-beta)</b></summary>
<br />

| File | Size | SHA-256 |
| --- | ---: | --- |
| `LOD-HD-Player-v0.1.8-beta-win64.zip` | 830,768,226 bytes (792.3 MiB) | `3e7325ae4a7d9e33348c3888e6eef8d2f51d7ebdc7baa230e4b9b1dfd8f5bfc0` |
| `latest.json` | 521 bytes | `fbf3fb7dfbe944a5ae02c56552ae044c217ea7b9bafab60b762d837c66226490` |
| `LOD-HD-Player-v0.1.8-beta-engine-source.zip` | 3,479,628 bytes (3.3 MiB) | `5aa8f6b54360317066bbe8efd8ce7bc3856f401b050efed8747435ce2f311dad` |
| `LOD-HD-Player-v0.1.8-beta-third-party-source.zip` | 78,245,081 bytes (74.6 MiB) | `c86e4bd22bc6f4958fcd9408aa65161bf5201066112b5d80a3a4974187598f8e` |
| `LOD-HD-Player-v0.1.8-beta-SHA256SUMS.txt` | 405 bytes | `e05c56f20ba5f575fa96cff467e1ad03aa5d085c899b9b89a67b3d7883ecb4c9` |

Engine source corresponds to commit `bd3e12f2a5fcd5a3d3b0a82af29bc2ede594d013`. The third-party source archive is byte-identical to `v0.1.7-beta`.

</details>

<p><sub><b>Developer docs:</b> Prepared NPC replacement infrastructure (not active in <code>v0.1.8-beta</code>; no NPC packages or rules ship) is documented in <a href="docs/npc-rule-preview.md">NPC Rule Preview</a>.</sub></p>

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
    <a href="https://github.com/daemon2007/LOD-HD-Documentation/blob/main/PLAYER_INSTALL.md">Install &amp; Play Guide</a> &nbsp;·&nbsp;
    <a href="https://github.com/daemon2007/LOD-HD-Documentation/blob/main/KNOWN_LIMITATIONS.md">Known Limitations</a> &nbsp;·&nbsp;
    <a href="docs/external-scenery.md">External Scenery</a> &nbsp;·&nbsp;
    <a href="docs/npc-rule-preview.md">NPC Rule Preview</a> &nbsp;·&nbsp;
    <a href="BUILD_AND_PACKAGE.md">Build &amp; Package</a> &nbsp;·&nbsp;
    <a href="CONTRIBUTING.md">Contributing</a> &nbsp;·&nbsp;
    <a href="LICENSE">License</a> &nbsp;·&nbsp;
    <a href="CREDITS">Credits</a> &nbsp;·&nbsp;
    <a href="THIRD_PARTY.md">Third-Party Notices</a>
  </sub>
</p>
