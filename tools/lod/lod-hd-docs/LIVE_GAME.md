# Live Game (`v0.4.0-beta`)

Live Game connects **LOD Character Studio** (formerly HD Pose Studio) to the **`v0.4.0-beta` companion game runtime** on this computer only. The standalone Player does not offer this. Set the companion up first: [First Steps](STUDIO_FIRST_STEPS.md#companion-game-to-play-your-changes).

## Connect

1. Start `Live Game.cmd` in the companion. With a Player `v0.1.6-beta` to `v0.1.8-beta` configured it runs in HD; without one it runs Native.
2. In Studio, open the **Live Game** tab and click **Connect**. Studio finds a single running game by itself; if several are running, it asks you to choose.

**If Studio does not find the game:** set View to **Advanced**, expand **Live Game diagnostics** in the **Live Game** tab, paste the full path of this file into **Session file (optional)**, press Enter, then choose **Connect**:

```
%LOCALAPPDATA%\LOD HD Studio Companion 0.4.0\state\.launch\live-session.json
```

Type your real folder in place of `%LOCALAPPDATA%`. The file holds a short-lived credential; keep it private.

## What it is for

- Native actor inspection: live party, NPC and enemy instances, textured preview, skeleton and native animations.
- Previewing supported HD animation corrections and restoring the game baseline.

In `v0.4.0-beta`, packaged Live Game verification exercised an outside-battle field scene through disconnect and clean exit; **live preview of a battle correction was not exercised** in the packaged `v0.4.0-beta` smoke (prior live battle preview was checked on imported Lavitz and Shana in `v0.3.2-beta`). Arbitrary NPC or enemy replacement is not supported.
