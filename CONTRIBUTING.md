# Contributing to the Legend of Dragoon HD Remaster

Community participation is the heart of this beta — whether you are testing on your PC, polishing a single battle animation, or extending the engine and editor.

## 1. Report a Bug or Hardware QA Result
- **In-game rendering, setup, or Play HD issues:** Open an issue in **[LOD-HD-Player](https://github.com/daemon2007/LOD-HD-Player/issues)**.
- **LOD Character Studio UI, editing, or Live Game issues:** Open an issue in **[LOD-Studio](https://github.com/daemon2007/LOD-Studio/issues)**.
- **Guide or Academy clarifications:** Open an issue or PR in **[LOD-HD-Documentation](https://github.com/daemon2007/LOD-HD-Documentation/issues)**.
- Please include: Windows version, CPU & GPU, driver version, Java version (if applicable), the release ZIP SHA-256, and exact steps to reproduce. **Redact personal paths, credentials, and save identifiers.** Never upload original PS1 game files, ISOs, or saves.

## 2. Share a Battle Animation Correction (`.animcorr.json`)
You don't need to write code to improve the remaster:
1. Follow [Studio First Steps](STUDIO_FIRST_STEPS.md) and the [Battle Clip Library Policy](https://github.com/daemon2007/LOD-HD-Assets/blob/main/BATTLE_CLIP_LIBRARY_POLICY.md) to edit an animation in **LOD Character Studio**.
2. Export your fix with **Export for the Game** (`.animcorr.json`) and test it in ordinary **Play HD** (`state/corrections/<character>/`).
3. Open an **Animation Correction** issue in **[LOD-HD-Assets](https://github.com/daemon2007/LOD-HD-Assets/issues)** with:
   - Character, animation name/slot, and before/after screenshot or short clip.
   - Your exported `.animcorr.json` (and optional `.animproj.json` if you want others to refine it).
   - Confirmation that it loads cleanly in ordinary **Play HD** with no calibration mismatch.

## 3. Continue Engine, Studio, or Asset Development
- **Engine (`LOD-HD-Player`):** Build from source with Windows x64 Java 25 and Gradle 9.1.0 (`BUILD_AND_PACKAGE.md`). Keep original PS1 assets outside the repository and preserve native-mode fallback.
- **Editor (`LOD-Studio`):** Build from source (`BUILD.md`) and run `studioUnitTest` before opening a PR.
- **Assets (`LOD-HD-Assets`):** Start from the approved production rigs/weapons, keep master assets intact, and document provenance and SHA-256 hashes for any new derivative.
