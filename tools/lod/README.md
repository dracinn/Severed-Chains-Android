# LoD modding tools

Vendored upstream modding/authoring tools (git subtree, squashed). These are
dev-time utilities for building custom content — they are NOT staged into any
platform build and NOT part of the mod classpath scan.

## Character model pipeline (daemon2007's LOD-HD ecosystem)

| Dir | Upstream | Role |
|-----|----------|------|
| `lod-studio` | daemon2007/LOD-Studio | **LOD Character Studio** — imports custom battle/field models (glTF 2.0 `.glb`, 40–80 joints, `Hips` root V3 rig, ≤4 influences/vertex, embedded texture), calibration + `.animcorr.json` fixes, Live Game preview |
| `lod-hd-assets` | daemon2007/LOD-HD-Assets | Authoring rigs + starter asset packs (retarget targets — don't build a skeleton blind) |
| `lod-hd-docs` | daemon2007/LOD-HD-Documentation | Install guides, Academy, known limitations |
| `lod-hd-player` | daemon2007/LOD-HD-Player | Modified SC 3.0.0 engine w/ the HD model loader — **AGPL reference** if we graft V3-model support into the staged-transform tree |

## Official converters (Legend-of-Dragoon-Modding)

| Dir | Upstream | Role |
|-----|----------|------|
| `assets-manager` | TLoD-Assets-Manager | Extract native models→glTF 2.0 (skeleton/proportions/animations baseline); round-trips back. PyQt6 GUI |
| `tmd-converter` | TLoD-TMD-Converter | TMD↔DAE (Collada) |
| `blender-anim` | Blender-Anim-To-TLoD | Blender→SAF animation export |
| `texture-converter` | TLoD-Texture-Converter | TIM↔PNG |

## Typical faithful-model flow

1. `assets-manager` → extract native model `.glb` (rig + animations baseline)
2. Sculpt/remodel in Blender on the extracted V3 skeleton (or a `lod-hd-assets` authoring rig)
3. `lod-studio` → import `.glb`, calibrate, package → preview in LOD-HD-Player
4. `tmd-converter` / `blender-anim` / `texture-converter` for native-format work

## Updating

    git subtree pull --prefix tools/lod/<dir> <upstream-url> main --squash

The `files/` models/backgrounds themselves are game data and do NOT belong
here — keep this dir to source/tooling only.
