# Optional 4K field backgrounds (`HD Backgrounds.cmd`)

Optional 4K field background artwork is provided separately by **`qmqz`**. All three links below carry the same file:

- **Official download:** https://drive.google.com/drive/folders/1CxU0UhbBCANn4AnsIKWYmYQwGX2cTgZl
- **Alternate download (approved by qmqz):** https://drive.google.com/file/d/116NG_674djfnOzG64J9LFJxvcxrS74uX/view
- **Second alternate download (OneDrive, approved by qmqz):** https://1drv.ms/u/c/b3012d88a0f49a69/IQCChYJ-1MfYTKGD2Kwjxk19AUSH_IOK_4qnl7ZhiYafLEo?e=VddH4W

## Recommended setup (`HD Backgrounds.cmd`)

1. Extract the pack to its own folder **outside** your Player installation (ordinary directories and files, no junctions or symbolic links). Keep the pack outside `state/mods` to avoid conflicts.
2. Open **`HD Backgrounds.cmd`** beside `Play HD.cmd` in your installed Player folder.
3. Paste the extracted folder path (or click **Browse**) and press Enter to scan the folder containing `mods`.
4. Choose **General** (verified disc backgrounds) or **All verified**, adjust individual boxes as needed, and click **Save** (saving with no boxes checked turns backgrounds off).
5. Launch **`Play HD.cmd`** to use your selection offline, or **`Play Native.cmd`** anytime for original PS1 models and backgrounds (no scenery properties or JARs are staged).

### Ten-fingerprint verification (`runtime/scenery-seed.json`)

Packaged Player releases ship **ten pinned SHA-256 fingerprints** (and **no** pack data or JARs) in `runtime/scenery-seed.json` so `HD Backgrounds.cmd` can mark matching modules as **Verified**:
`disc1_scenery`, `later_scenery`, `seles_village`, `seles_overlook`, `seles_parents`, `fletz_entrance`, `fletz_canal_bridge`, `fletz_crystal_shop`, `fletz_city`, and `donau_city`.

- Modules whose SHA-256 differs from the pinned fingerprint are flagged **Experimental** and require explicit user consent before loading.
- **Security notice:** Scenery modules run Java code with your Windows account permissions. Only approve Experimental versions from a source you trust.
- **Known limits:** The external 4K pack has visible seams in some areas and significantly increases graphics memory (VRAM) usage compared to native PS1 backgrounds. Hosted background catalog updates and revocation are deferred to a later release.

## Advanced: Manual `scenery.json` and `-SceneryPack`

For automated or custom external scenery layouts, manual profiles and `-SceneryPack` still work. Keep the external directory separate from the Player installation, state, retail data, and Java installation, and use ordinary directories without junctions or symbolic links.

Create a UTF-8 `scenery.json` file in the Player's `state` directory. The `disc1`, `later`, and `arena` directory keys are individually optional; when present, each must be a direct child of your external scenery root. Each module file must contain one module and sit one directory below the root.

```json
{
  "disc1": "first",
  "later": "remaining",
  "arena": "surfaces",
  "modules": [
    {
      "id": "example_field",
      "file": "extensions/example.jar",
      "sha256": "<64 lowercase hex characters>"
    }
  ]
}
```

Including `"sha256"` (64 lowercase hex characters) is recommended: the launcher hashes each module before startup and refuses to launch on a mismatch or malformed value. When omitted, the module loads without fingerprint verification. Omit `modules` for a texture-path-only launch. Leave managed modules out of `state/mods`.

From the Player folder, launch with:

```powershell
& ".\Play HD.cmd" -SceneryPack "<external scenery root>"
```

The contributor and release PowerShell launchers also accept `-SceneryPack`. Plain `Play HD` uses the saved configurator profile (if any); `Play Native` ignores scenery completely and rejects `-SceneryPack`. All modes share the same saves.

A managed launch stages selected modules and ordinary mod JARs together in a temporary directory (removing stale `scenery-*` directories from prior crashed launches on startup). Use unique filenames and module IDs, and check free disk space. A missing file, a duplicate filename, or a provider mismatch can prevent startup. Back up existing saves before changing mods. Managed IDs stay out of campaign preferences and mod selection. If you previously installed a provider as a regular mod, remove that copy and open the campaign once with the managed profile to refresh its saved selection before switching modes. Check your provider's scene activation messages in the game log; a discovery message alone cannot confirm external textures were displayed.
