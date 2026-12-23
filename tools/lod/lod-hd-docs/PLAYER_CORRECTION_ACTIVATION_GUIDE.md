# Install a battle correction in Play HD

Use a compatible `.animcorr.json` export with LOD HD Player. Open the installed game folder and create `state/corrections` if necessary. Place the file directly in `corrections` or in the matching character folder, for example `state/corrections/albert`. Start **Play HD** normally and reach the animation in your campaign. The normal launcher runs without a Studio connection.

Studio users can point **File → Set Game Corrections Folder** at this directory. **Export for the Game** suggests a filename that identifies the character and animation. Keep your `.animproj.json` separately so you can resume editing. Close the game before restarting with an updated export.

## Confirm activation

The startup console reports resource verification, runtime preparation and correction discovery. The first count is the number of files found. The game checks source, body calibration, supported correction scope and weapon identity when it loads the relevant battle body. A correction applies only when the animation's decoded identity and frame counts match. See `state/debug.log` for validation, rejection and application messages.

One correction can affect every Addition that shares its native animation. Studio lists the affected Additions at export. If more than one compatible file targets the same animation, the game uses production for that animation and continues to load compatible corrections for other animations. Move the duplicate versions outside the corrections folder and restart. Invalid files are ignored individually. Use the reported reason to obtain or export a compatible file.

## Disable, restore and retain your files

- Close the game and rename `state/corrections` to `state/corrections.disabled`. Start **Play HD** to use production animation. Rename the folder back after closing the game to enable your corrections again.
- To disable one file, move it outside `state/corrections` and restart.
- **Play Native** ignores user corrections. Repair, uninstall, and in-place upgrades via `Update.cmd` preserve your files under `state/corrections`. When a release recalibrates built-in models, existing corrections saved against older models no longer load and must be re-created.
