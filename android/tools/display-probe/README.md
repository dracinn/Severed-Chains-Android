# Thor display probe

Standalone diagnostic APK. No game assets, permissions or game signing key required. From the repository root in Windows PowerShell with Android Studio, SDK platform 37.0 and build tools 36.0.0 installed, run

    .\android\tools\display-probe\build.ps1
    $adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
    & $adb install -r android/build/display-probe/probe.apk
    & $adb shell am start -W --display 0 -n legend.game.android.displayprobe/.ProbeActivity

Check that the lower clock advances. Press A, tap the lower screen, then press X. Check the event sequence with adb logcat -d -s SCDisplayProbe:I. Launch the game on the top panel to test coexistence. The probe deliberately keeps its presentation while backgrounded for this test. Stop it afterwards with

    & $adb shell am force-stop legend.game.android.displayprobe

The disposable signing key lives under android/build. After cleaning, uninstall only the probe package if its signature changes.

## USB test on 2026-12-19

AYN Thor, Android 13, Thor_V1.0.0.492_20261211_194829_user. Stock secondary launcher running, no settings changes. Both panels were already on. Display 0 was 1920 x 1080 at 369 dpi. Screen-2 was display 4, 1240 x 1080 at 320 dpi. Both reported rotation 1. Discover by presentation category each time, as IDs can change.

A non-focusable Presentation filled the lower panel. ADB gamepad A and X reached the primary probe activity on either side of an injected lower tap. With Severed Chains 0.1.42 foreground, a lower screenshot confirmed the independent counter. SurfaceFlinger game frame timestamps continued advancing and another lower tap left display 0 focused on MainActivity. Stopping the probe restored the lower launcher.

Use Presentation in MainActivity for phase 2. No secondary Activity needed on this firmware. Physical controller play, panel power cycling and same-process lifecycle behavior remain to be verified.

## Phase 2 lifecycle test

Build and install as above. Start a fresh activity in lifecycle mode using the production SecondaryDisplayController.

    & $adb shell am force-stop legend.game.android.displayprobe
    & $adb shell am start -W --display 0 -n legend.game.android.displayprobe/.ProbeActivity --ez lifecycle true
    & $adb logcat -s SC-Display:I

Tap the primary screen to enable or disable the panel. With it enabled, press Home and reopen the existing task, then sleep and wake the device. Expect one release and one connection per cycle. With multiple presentation displays, choose a target and disconnect it. Check that the old window disappears and select the remaining display. Disable the panel and confirm the secondary launcher returns.

On 2026-12-19 the Thor passed ten Home/resume cycles and ten sleep/wake cycles. SurfaceFlinger showed one probe presentation after each series and none after disabling. A temporary Android simulated display exercised selection and removal. The original overlay setting was restored. These tests exercised the controller in the probe. Physical controls, independent lower-panel power and persistence via the game menu still require in-game testing.

## Phase 3 dashboard fixtures

    & $adb shell am force-stop legend.game.android.displayprobe
    & $adb shell am start -W --display 0 -n legend.game.android.displayprobe/.ProbeActivity --ez dashboard true

Tap the upper panel to cycle from three members through empty, one and two members. The three-member fixture includes a long name, KO, poison, critical HP, zero MP, unavailable SP and eight text-only turns. The other fixtures hide the turn strip. Back exits the preview.

Verified all four states on the Thor lower display at 1240 x 1080 on 2026-12-19. The game waits for real data. Only the probe supplies sample values.

## Phase 4 live game verification

On the Thor, use a separately signed test package with private save copies. Enable Graphics > Second screen and restart. The title should show an empty party. Confirm the values below against the upper menu or battle HUD. Leave the original campaign untouched.

- South of Serdio on the world map showed level 2 Dart at 60/60.
- The converted Town of Hoax campaign showed Dart at 210/210, Lavitz at 231/231 and Shana at 144/144. Replace Shana with Rose and check level 8, 168/168 HP, 20/20 MP and 0/100 SP.
- Return to title and verify the panel clears. Load Hellena Prison 2 and confirm only Dart appears at 25/90. A potion raised HP to 70. The Hellena Warden encounter reduced HP to 65 and then 58. After victory the field panel still showed 58/90.

Verified on 2026-12-19. Dragoon transformation and resource consumption remain untested.

## Phase 5 Icon Turn Order

Enable Graphics > Second screen and Gameplay > Icon Turn Order in a campaign with the mod loaded. Disable User Interface > Show Turn Order for an isolated test. In Hellena Prison 2, encounter a Warden and target it. Each occurrence should have a gold border. Cancel targeting and verify all borders disappear. Watch the strip advance on attacks and remove the Warden at KO. After battle, only party stats should remain.

On 2026-12-19 the Thor matched all eight positions before handoff was enabled. With automatic handoff the primary icon column disappeared, including the target markers. Introducing a temporary virtual display and cancelling the chooser released the panel and restored the upper overlay. Removing that display restored the lower strip and removed the upper overlay again. The virtual display setting was restored. The Flanvel and Kashua saves loaded with Dart, Meru and Rose. Their field stats matched the menu. Forced and targeted flags were checked together using synthetic input. Live interrupts and multi-enemy combat remain unverified.

## Dart transformation and battle menu regression

On a debug build with GL debug output enabled, load InKadessa2 in Forbidden Land with a full SP gauge. Guard with Meru and Rose, select Transform on Dart's turn and wait through the full particle animation. Check that the battle returns to the command menu and the lower card says DRAGOON. Check logcat for a CheckJNI abort during glGenBuffersA. The GL driver can call Java synchronously, so generated GL wrappers must never hold a critical array pin across a GL call.

In Dashboard Settings toggle Upper Battle Status Bar while a command is selected. The bar, text and glow should move together, returning to their original height when the upper status panel appears. Check that Icon Turn Order defaults on for an unset campaign option and still respects an explicit off setting.

## Thor controls regression

Use the built-in Odin Controller in native mode and set Gamepad Button Labels to Auto. With default bindings and confirm/cancel swapping off, check A (right) to confirm and B (bottom) to cancel. Check X (top) and Y (left) against their assigned actions. Native mode sends the printed letter, so selecting Switch labels would swap the prompts twice.

Check that no virtual controls appear at boot, after a screen tap, or after resume. Tap a menu on the top panel and open settings on the lower panel. Both should still accept touches and leave controller prompts visible. Controls should omit touch movement and opacity options. Check the attack and counter prompts during an Addition.

## Character sheets and transition checks

Load a campaign and tap each party row, including with portraits disabled. Compare the equipped Addition, current XP, next threshold, level, hits, SP and damage with the Additions menu. A mastered Addition shows a star. Check empty equipment and a character without Additions. Tap Party to return.

During battle, check that the double gold border and gold dot beside the name move with the command owner and clear on enemy turns. Use Speed Up and check that the remaining duration decreases on the affected character's turn. Opening a sheet should restore the primary HUD and one forecast when both providers are enabled. Closing it should restore the selected routing.

At a field transition the previous party can remain for up to five seconds from the last valid sample. Enemy cards, the active marker and turn order should clear immediately. After a longer gap, at title or game over, or on changing the game state object, no previous party should remain.

## Exploration and equipment checks

- Tap the Stardust count. Compare the full list and Missing Only with the Goods tracker, including the last page. The current area highlights on an exact location match. The header follows the save counter and the checklist reads individual pickup flags.
- Tap a character and then a slot. Check the equipped item and cycle through eligible inventory alternatives. Verify base item differences and descriptions against Equipment. No gear changes should occur.
- In a field, tap Map. Check geometry and position while moving, try Zoom In and Fit Room, then switch to Atlas and back. The local view projects walkable collision strips onto the X/Z plane. It only covers the loaded room and can overlap floors. Exit, blocker and service colors depend on the transition flags set by scripts. Treasure and save points are not inferred from geometry.

## Linked room maps

Open Map in Forbidden Land 398 and move up the walkway to 399. The white player marker should travel upward. Tap S to identify the save point. Tap the green return arrow in 399 to inspect 398, then Current to return. Rooms cycles the visited layouts. Map browsing never moves the character.

Camera orientation is sampled when loading a room. Visited layouts and links are kept in memory for the current area and save session. Links inferred from travel show the observed connection, without guaranteeing reverse travel. T identifies a visible object whose script calls the chest award function. It does not establish that the chest is unopened. Scripted rewards outside those objects can be missed. Multi-level geometry inside a single room remains projected onto one plane.

In Lohan, monitor adb logcat -s SC-GL. The namespace fallback diagnostic should appear once and every 100 occurrences. Other GL errors should still reach the engine.
