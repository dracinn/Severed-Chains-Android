# Known Limitations & Community Beta QA

This is an initial **Community Beta** (Windows x64). **LOD HD Player `v0.1.8-beta`** and **LOD Character Studio `v0.4.0-beta`** (formerly HD Pose Studio) were each checked on one existing Windows x64 machine; neither was tested on an entirely fresh Windows installation. Testing across diverse Windows setups, CPUs, GPUs, and drivers is part of **Community Beta QA**.

If you hit a setup, startup, or rendering issue, please open a bug report with your Windows build, CPU/GPU, driver version, install path, and exact steps.

## LOD HD Player (`v0.1.8-beta`)

- **Optional 4K field backgrounds (credit: `qmqz`):** External artwork downloaded separately ([official link](https://drive.google.com/drive/folders/1CxU0UhbBCANn4AnsIKWYmYQwGX2cTgZl) · [alternate link approved by qmqz](https://drive.google.com/file/d/116NG_674djfnOzG64J9LFJxvcxrS74uX/view) — both carry the same file) has **visible seams in some areas** and **significantly increases graphics memory (VRAM) usage** compared to native PS1 backgrounds. Modified JARs flagged **Experimental** can execute arbitrary Java code with your Windows account permissions. Hosted background catalog updates and revocation are deferred to a later release.
- **Cut 57:** Not separately seen in owner playtesting; uses the same module as cut 725 (dropped as a standalone release requirement).
- **Kongol battle armor & chin crease:** Kongol's stomach armor can break slightly in some battle poses, and some extreme poses leave a small crease under Kongol's chin.
- **Unverified or unexercised cases:** Unarmed field **Miranda** was not reached during live review (unverified in-game); **Dragoon Dart** remains unexercised on V3.
- **Unarmed outside-battle motion changes:** Outside battle, the eight characters besides Dart now follow the game's own native animations when unarmed (earlier hand-made idle, walk/run, and turn overrides no longer play on those forms). Armed forms and Meru's winged form look and move as before, so a character can move slightly differently when switching between armed and unarmed forms.
- **Earlier saved pose corrections:** Pose corrections saved against pre-`v0.1.6` built-in models no longer load; re-create them on the updated models if needed. Game saves are unaffected.
- **Updating from an earlier beta:** `v0.1.5-beta` and later can upgrade to `v0.1.8-beta` in place using `Update.cmd`. From `v0.1.4-beta` or earlier, download `v0.1.8-beta` and run `Setup.cmd`.
- **Native fallbacks by design:** HD models cover the **9 playable characters** in supported overworld scenes and normal battles, plus **Urobolus**, **cloaked Lloyd** (Hellena & Indels Castle), **Feyrbrand** (opening), **Kongol at Hoax**, **Fruegel** (outside battle), and **Emperor Doel** (first form in Black Castle). **Dragoon forms**, **scripted native battle cinematics**, **other enemies**, and certain unsupported story/costume variants intentionally fall back to native PS1 models.
- **Known scene limits:**
  - **Urobolus:** Tail passes through the cave wall as it emerges from the opening.
  - **Kongol at Hoax:** During the finishing cinematic, the model and axe briefly switch to original PS1 models.
  - **Emperor Doel:** The figure standing in the throne room before the fight, one special attack effect, and his Dragoon form use original models.
- **Folder names with non-English letters:** The launcher uses Windows short (8.3) names for non-ASCII temp/account paths; this does not work on drives where 8.3 names are disabled.
- **Qualification summary & carried advisories:** `releaseInfrastructureTest` passed `63/63` (`0` failed, `0` errors, `0` skipped), `packagingChecksTest` `13/13`, `apiCompatibilityCheck` OK, `Test-PlayerUpdater.ps1` `20/20`, and `Test-SceneryCatalog.ps1` passed. Four bundled third-party OSV advisories carry over from `v0.1.7-beta`; the bundled libraries are identical, so the scan was not repeated.
- **Strict retail data verification:** Setup verifies an exact NTSC-U version-5 retail profile (`114,307` files). Use your own 4 original NTSC-U `.bin` disc images or a matching extraction.
- **Converted audio files:** The 41 converted music and voice files may differ slightly between PCs. They are accepted if complete, undamaged and the right length. This check looks at structure, not sound, so it cannot tell if an intact file was deliberately edited. The fix was tested with re-converted audio, not on an AMD PC; please report problems in [Issue #11](https://github.com/daemon2007/LOD-HD-Player/issues/11).
- **Native rollback:** Launching `Play Native.cmd` always restores unmodified native PS1 models and ignores all user animation corrections.

## LOD Character Studio (`v0.4.0-beta`)

- **Scope & exclusions:** Custom **battle and outside-battle (field)** character import works for all nine playable characters (outside-battle weapons and wings stay the game's own; prisoner Albert, the King, and cloaked Lloyd are not covered). Custom **battle weapons and animated bows** are supported. **Replacing NPC models** and **batch auto-fix across many clips at once** are not in this release.
- **Recalibrating earlier imports:** Characters imported in earlier Studio versions retain their old calibration until you recalibrate or import them again. Hand-made weight repairs are not applied automatically to a new import of the same model.
- **Safe-fix Apply not exercised on screen:** In animation diagnostics, **Preview safe fixes…** ran in the rebuilt app image, but the tested sample produced no accepted repair to apply (automated unit and asset tests cover the apply/undo paths; `EngineReplayAudit` passed `28,704` samples with `0` failures).
- **Deferred diagnostics follow-ups (planned for the next release):** Over-rejection of safe fixes on built-in battle rigs carrying a weapon has not been separately audited, and extra fixtures for edge-case safe-fix paths (key removal, key-keeping fallback, and sibling-drift rejection) are deferred to the next release.
- **Live preview of a battle correction not exercised:** Packaged `v0.4.0-beta` Live Game verification exercised an outside-battle field scene through disconnect and clean exit (`Live Game.cmd` exit `0`); live preview of a battle correction was not exercised in the packaged `v0.4.0-beta` smoke.
- **Host-limited symlink tests:** 3 Windows `FilesystemPrivilege` symlink tests were skipped on the qualification host (the host lacks Windows file-symlink privilege; NTFS junction tests passed `6/6`, and all other mandatory Studio tiers passed with `0` skips: Unit `56`, Asset `428`, PackagedGui `12`, Interactive `7`).
- **Interactive Academy v27 limits:** Updated for `v0.4.0-beta` with nine new screenshots, but **four pictures are still from `v0.3`** (`blending.png`, `package-confirmed.png`, `live-session-box.png`, and `live-connected.png`), and Node-based Academy browser checks were not run on the qualification host.
- **Companion HD mode:** Works with **[LOD HD Player `v0.1.6-beta`](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.6-beta), [`v0.1.7-beta`](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.7-beta) or [`v0.1.8-beta`](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.8-beta)** (`%LOCALAPPDATA%\LOD HD Player\runtime`); Setup's prompt text still says `v0.1.6-beta` but accepts all three. `v0.1.5-beta` and earlier Player versions are refused.
- **Companion audio check:** The Companion still has the older, stricter audio check. If you needed Player `v0.1.8-beta` to get past `Canonical Ogg digest mismatch`, the Companion's Setup will stop with the same error until a Studio update, and its message wrongly blames the Player version.
- **Studio does not self-update:** There is no `Update.cmd` for Studio; download new releases from the Releases page.
- **Setup & authoring notes:** Extract the Studio Starter Assets before first launch. Install Studio into a plain ASCII path. Shana and Miranda require `LeftForeArm`, `LeftHand`, and `RightHand` (finger joints optional, open hand by default) and support body-joint corrections only. Native previews approximate PS1 rendering. Original-game-derived battle timelines are not hosted; generate them locally ([policy](https://github.com/daemon2007/LOD-HD-Assets/blob/main/BATTLE_CLIP_LIBRARY_POLICY.md)). Binaries are not code-signed.

## Known Studio UI issues

- The import wizard can pause briefly while preparing animations.
- Walk corrections appear only while walking (running is default; hold **Shift** on keyboard to walk).
- A correction placed between frames (fractional keyframe) is refused by safe fixes with `"Spike is not caused by an active authored keyframe"`; the Head is not in the verified joint set for safe fixes.
- Once, at 200% display scaling, the Pose inspector showed the previous joint's values; switching tabs refreshes it.
- Do not reopen a project that holds a view-only draft in an earlier `v0.3` build.
