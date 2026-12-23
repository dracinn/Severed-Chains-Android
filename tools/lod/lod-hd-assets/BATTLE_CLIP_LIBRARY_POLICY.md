# Battle Clip Library Policy & Local Generation (Option A — Approved)

## Distribution Decision

**Option A (Local Generation) is approved by the project owner.** Original-game-derived battle animation timelines (`.anim.json`) and production reference captures (`.production.anim.json`) are **not** distributed as public release downloads. The historical 264-entry `M3-4B1_STUDIO_BATTLE_CLIP_LIBRARY.zip` is **superseded and excluded from public distribution**.

Contributors generate prepared battle timelines locally from their own extracted Legend of Dragoon retail game data (`files/`) using the shipped `ExportBattleAnimation` tool in `LOD-HD-Player`.

## Prerequisites

1. Extracted NTSC-U Legend of Dragoon retail data (`files/`, version-5 profile) from your own original discs.
2. Windows x64 Java 25 and Gradle 9.1.0 (from `LOD-HD-Player` source).
3. Authoring character rigs and weapons extracted from `M3-4B1_AUTHORING_ASSETS_01.zip` and `M3-4B1_AUTHORING_ASSETS_02.zip` into your Studio `library/AI_Models/` directory.
4. Animation slot coordinates from `ADDITION_COVERAGE_MATRIX.csv`, `BATTLE_TIMELINE_IDENTITY_CROSSWALK.csv`, and `STANDARD_BATTLE_ANIMATION_INVENTORY.csv` in this repository.

## Generating Prepared Native Timelines (`.anim.json`)

From the `LOD-HD-Player` source root, run the `exportBattleAnimation` Gradle task (`legend.game.submap.fieldparty.ExportBattleAnimation`):

```powershell
.\gradlew.bat exportBattleAnimation -PexportAnimArgs="--rig|<path-to-battle-rig>|--character|<character>|--anim|<path-to-retail-anim-file>|--model|<path-to-retail-model-file>|--weapon|<path-to-weapon-dir>|--out|<studio-library>\library\pose-studio\outputs\battle-clips\<character>\<clip>.anim.json|--clip-type|<idle|addition|standard>|--slot|<slot>|--addition-id|<addition_id>|--drgn-dir|<drgn_dir>"
```

- **Standard battle clips** (e.g., idle slot 0, damage, guard, victory): pass `--anim <retail>\files\characters\<char>\models\combat\<slot>` and `--clip-type standard` (or `idle`).
- **Normal Additions** (all 35 normal Additions across all 9 characters): pass `--anim <retail>\files\SECT\DRGN0.BIN\<drgn_dir>\<slot>`, `--clip-type addition`, `--addition-id <id>`, and `--drgn-dir <drgn_dir>` using the exact coordinates in `BATTLE_TIMELINE_IDENTITY_CROSSWALK.csv`.
- **Verified coverage:** Running `ExportBattleAnimation` across the coordinates in `BATTLE_TIMELINE_IDENTITY_CROSSWALK.csv` and `STANDARD_BATTLE_ANIMATION_INVENTORY.csv` reproduces all **350 prepared native timelines** (all 35 normal Additions + standard combat clips) for both V3 rigs and Dart V2.

## Limitation: Production Reference Captures (`.production.anim.json`)

- The three verified Albert TD-86 production references (idle slot 0, Harpoon slot 16, Harpoon slot 17) used during M3-4B.2 engineering qualification were generated offline by `ExportProductionPreview` (`.\gradlew.bat exportProductionPreview`) from retained engine draw captures (`RigBattleHdModel` draw-capture logs) rather than from retail files alone.
- **Disclosed beta limitation:** Contributors generating timelines strictly from retail files via `ExportBattleAnimation` obtain verified **Native references** (which Studio explicitly labels as `Native reference`). Reproducing `.production.anim.json` siblings requires running a draw-capture session in the engine first and feeding that capture to `exportProductionPreview`. All 350 timelines remain fully authorable, previewable, and exportable to Play HD using Native references.
