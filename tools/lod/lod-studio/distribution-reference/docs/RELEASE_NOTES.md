# HD Pose Studio v0.3.1-beta

Compatibility fix for v0.3-beta, with Interactive Academy v26.1 and a companion game runtime.

## What changed since v0.3-beta

- **HD play uses the current Player, v0.1.2-beta.** v0.3-beta asked for the superseded v0.1.0-beta. You no longer need it.
- The companion installs beside the v0.3 one and copies your saves, packages, corrections and settings.
- The companion now carries third-party licences and notices, and their source is a separate download.
- Studio itself has no new features. Instructions and the Academy pages about setup were updated.

## Before you download

- **HD in the game needs LOD HD Player [v0.1.2-beta](https://github.com/daemon2007/LOD-HD-Player/releases/tag/v0.1.2-beta).** Studio itself does not need a Player.
- **New character import is for Dart only** (battle normal form, or standing field form), and the game activates only Dart packages. v0.2-beta offered other characters for Studio-side calibration; v0.3 does not.
- **Studio does not find a running game by itself.** Connect it by hand, as described below.

## What v0.3 added since v0.2-beta

- **Import your own character for Dart.** Bring in a rigged model, assign it to Dart's battle or field form, calibrate it, and check it with diagnostics before using it.
- **Replace Dart in the game.** Build a package from a calibrated import and activate it for Play HD, in battle or in nine supported field models. Roll it back at any time. Play Native always shows the original.
- **Package your corrections.** Pick saved game exports from a list. Incompatible, conflicting, linked or oversized files are not selected or read.
- **Safer editing.** Auto Key shows whether it is recording. Keying while a correction is blended no longer weakens it. Uncommitted drafts are kept and never exported.
- **Simpler layout.** Two rows of inspector tabs, shorter captions, quick buttons for import and packaging, and a history of status messages.
- **Interactive Academy** covers import, calibration, packaging and the game connection.

## Downloads

| File | What it is |
|---|---|
| `HD-Pose-Studio-v0.3.1-beta-win64.zip` | Studio with the Academy. Java is bundled. |
| `HD-Pose-Studio-v0.3.1-beta-live-engine-win64.zip` | Companion game runtime that plays your packages and corrections. |
| `HD-Pose-Studio-v0.3.1-beta-academy-v26.1-learner.zip` | The Academy alone. Studio already contains it. |
| `…-studio-source.zip`, `…-engine-source.zip` | Source of the two programs. |
| `…-companion-third-party-source.zip` | Source of third-party libraries bundled in the companion: FFmpeg, LAME, OpenAL Soft, OpenJFX, Mod Loader, Script Recompiler and Dig Dabas. |
| `…-SHA256SUMS.txt` | Checksums of the files above. |

## Install Studio

1. Unzip into a new, writable folder with a plain (ASCII) path. Do not unzip over an older Studio, into Program Files, or into a game folder.
2. Download the Studio Starter Assets (`M3-4B1_STUDIO_STARTER_ASSETS.zip`) from [LOD-HD-Assets v0.1.0-beta](https://github.com/daemon2007/LOD-HD-Assets/releases/tag/v0.1.0-beta) and extract them into the folder that contains `HD Pose Studio.exe`.
3. Run **Launch Studio.cmd** and enter your extracted game files folder (the one that contains `SCUS_944.91`). Importing, original animations and packaging need it.

## Install the companion (to play your changes)

It needs Windows x64 Java 25, your own extracted NTSC-U `files` folder or four disc images, the official Severed Chains 3.0.0 Windows x64 folder and, for HD, Player v0.1.2-beta. Unzip it and run `Setup.cmd`; its README has the details. It installs to `%LOCALAPPDATA%\LOD HD Studio Companion 0.3.1` and does not change your Player.

**Coming from v0.3-beta:** the companion's Setup copies your saves, packages, corrections and settings and only reads the old installation. For Studio, copy `state` and `library\pose-studio\outputs` from the old Studio folder into the new one, then choose the new corrections folder and companion `state` folder again. For a project made with an imported character, open that character first, then the project.

- Before exporting corrections for a package, choose **File → Set Game Corrections Folder…** and select a `corrections` folder inside the companion's `state` folder (create it if needed).
- **Live Game:** start `Live Game.cmd`. In Studio set View to **Advanced**, open the **Live Game** tab, expand **Live Game diagnostics**, paste the full path of `…\LOD HD Studio Companion 0.3.1\state\.launch\live-session.json` into **Session file (optional)**, press Enter, then choose **Connect**.

## What was and was not checked

Checked for v0.3.1, on one machine:

- A fresh Player v0.1.2-beta install, then the companion installed from its `Setup.cmd` over an existing v0.3 companion with sample user files: files copied, old installation unchanged, v0.1.0-beta and altered asset files refused.
- `Play HD`, `Play Native` and `Live Game` started, and Studio's Live Game client connected to the new engine.
- Scripted battles with all nine characters' HD models and weapons, a Dart battle replacement, and a draw check of Albert's two field spears. These were set up by a test harness, not reached by playing.
- Copied v0.3 Studio data: one imported-character project opened after loading its character.
- Engine release tests (20) and shared Engine–Studio contract checks.

Carried over from v0.3-beta, not repeated: the Studio application is the same build, so its automated tests, the independent review of RC4 and the packaged import-to-game run were not rerun.

Not checked:

- No field gameplay by playing, no natural story battle, and no live preview editing in this release.
- Visual quality of replacement models and corrections has not been formally accepted.
- No unaided run by a new user, covering import, battle and field, has been recorded.
- Academy v26 content was accepted at a provisional 94.75/100. Its offline browser checks were run only by the agent that built it; **no independent browser verification** was done. Some lessons show earlier screenshots, and the Albert Harpoon live-preview exercise was not repeated with this companion.
- The Academy names application build `f4ea92249`. The released Studio contains that same application JAR; only packaging, version number and documents changed afterwards.
- One Windows file-symlink protection case could not be exercised on the test machine.
- The app is not code-signed and was tested on one machine.

## Known issues

- The import wizard can stop responding for a few seconds while it prepares animations.
- A walk correction shows only while walking. Running is the default; on a keyboard, hold Shift.
- With no animation open, Studio restores the last pose at the next start even if you chose Discard when closing.
- Once, at 200% display scaling, the Pose inspector showed the previous joint's values. Switching tabs corrected it.
- Do not reopen a project that holds a view-only draft in an earlier v0.3 build.

This independent fan project uses AI-assisted development and generated replacement artwork. It is unaffiliated with Sony, the original developers and the Severed Chains team. No game data is included. Keep local retail references and exports private.
