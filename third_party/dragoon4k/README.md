# Dragoon 4K (qmqz seraphim texture readers)

Android texture readers for the 4K field/NPC/title/arena artwork from qmqz's
"Severed Chains 1816" HD pack, vendored as source (not a git subtree — the
upstream repo ships the loader only as a release archive).

- **Source:** `Loader-source.zip` inside `Dragoon-4K-Test01.zip`,
  [qmqz/LoDMobile release `test-01`](https://github.com/qmqz/LoDMobile/releases/tag/test-01)
- **License:** AGPL-3.0 (`LICENSE`)
- **Provenance:** `src/` entries are the release's "pre-adapted" Java files —
  authoritative per its `BUILD.txt`. `META-INF/sc/annotation-index.txt` from
  `build/extras.zip` was dropped during vendoring; the Android build's
  `generateAnnotationIndex` produces the index it needs itself.

## Layout

- `src/main/java/seraphim/**` — one `@Mod` per pack (seles_village, fletz_*,
  disc1_scenery, later_scenery, arenahd, legacy_ui, title_background_4k, …)
  plus `seraphim.pixel.Art` — the ZIP/PNG texture reader. Registers on
  `SubmapEnvironmentTextureEvent` & friends, swaps in 4K textures.
- `src/main/resources/**` — scene `index.txt`, NPC/prop `routes.txt`,
  per-mod `lang/en.lang`, `palettes.bin`/`sky.bin` lookup data.

`tools/make-android-4k.py` — POSIX port of upstream's `Make Android 4K.cmd`
(same embedded 1816 inventory in `tools/inventory.csv`, same move/delete
semantics + rollback). Run it on a fresh pack extraction to produce
`Dragoon4K/` — no Windows or PowerShell needed.

## Runtime data (NOT vendored)

The artwork itself is ~16 GB and lives on-device at
`Documents/Severed Chains/Dragoon4K/`:

    Dragoon4K/
      Disc1-4K/        203 zips
      Discs2-4-4K/     588 zips
      ArenaHD/Sky/     73 PNGs
      Packs/           18 zips

Produced by running `Make Android 4K.cmd` on a fresh extraction of the
desktop "Legend of Dragoon HD - Severed Chains 1816" pack (qmqz, Google
Drive) and copying the resulting folder to the device. Without that folder
the mods log misses and the retail textures show — safe fallback by design.
