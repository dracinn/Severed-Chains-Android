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

## Running on macOS (verified arm64)

Python tools share one venv (created at `tools/lod/.venv`, gitignored):

    cd tools/lod
    python3.14 -m venv .venv          # 3.14: tkinter + wheels for PyQt6/scipy
    .venv/bin/pip install PyQt6 Pillow numpy pygltflib scipy TkToolTip
    # shim: tools import `tktooltip` but the package ships module `TkToolTip`
    printf 'from TkToolTip import *\nfrom TkToolTip import ToolTip, ToolTipStatus\n' \
      > .venv/lib/python3.14/site-packages/tktooltip.py

Launch (from each tool's dir so its relative imports resolve):

    cd assets-manager    && ../.venv/bin/python main_gui.py      # PyQt6 GUI
    cd texture-converter && ../.venv/bin/python main_gui.py      # tkinter GUI
    cd tmd-converter     && ../.venv/bin/python tlod_tmd_converter.py

Java/Gradle (JDK 25 via Homebrew; both detect `natives-macos-arm64`):

    cd lod-studio    && ./gradlew run          # wrapper copied from repo root
    cd lod-hd-player && ./gradlew run          # ships its own wrapper

`blender-anim/blender_to_saf.py` — Blender addon (verified on Blender 5.3.1,
`brew install --cask blender`): Edit > Preferences > Add-ons > Install… pick
the file, enable "Blender to SAF", panel appears in View3D sidebar.

`lod-hd-assets/tools/` scripts need only PIL+numpy (already in the venv).

**assets-manager carries a local macOS patch**: upstream hardcodes Windows
`\\` path separators (~74 literals incl. deliberate `.replace('/','\\')`
normalizers). All were converted to `/` — uniform, keeps split/join
consistent, and Windows accepts `/` paths anyway. After a subtree pull of
`assets-manager`, re-apply:

    find tools/lod/assets-manager -name "*.py" -not -path "*__pycache__*" \
      -exec sed -i '' 's/\\\\/\//g' {} +

**Studio runtime data** lives in `tools/lod/AI_Models/` (gitignored) —
populated from LOD-HD-Assets release `v0.1.0-beta`
(`STUDIO_STARTER_ASSETS` + `AUTHORING_ASSETS_01/02`): rigs/payloads for all
9 characters + outfit variants. `posestudio.rig`/`saveDir` system props in
`PoseStudioApp.java` default to `../AI_Models/Kongol/...` relative to the
lod-studio dir.

## Updating

    git subtree pull --prefix tools/lod/<dir> <upstream-url> main --squash

The `files/` models/backgrounds themselves are game data and do NOT belong
here — keep this dir to source/tooling only.
