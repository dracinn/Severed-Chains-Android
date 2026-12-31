# Severed Chains — Multi-Platform Port

Agent and contributor guide for this repository. Read this before touching
any build file or platform directory.

## What this repo is

An in-tree multi-platform port of
[Severed Chains](https://github.com/Legend-of-Dragoon-Modding/Severed-Chains),
the fan-made Java rebuild of The Legend of Dragoon. Android is the reference
port; iOS, Windows and Linux use the same pattern when their subprojects
land. (A macOS subproject existed briefly and was removed — the upstream
desktop jar already covers macOS dev.)

## The one rule that matters

**`src/main/java` (and `src/main/resources`) stays byte-for-byte upstream.**
Platform code never lives in the shared tree. Every platform gets its own
Gradle subproject that stages, transforms, compiles and packages the shared
sources. This keeps `git subtree pull` / upstream merges trivial and lets
upstream bugfixes and features flow through untouched.

## Repository layout

```
src/main/java            upstream engine — PRISTINE, never edited here
src/main/resources       upstream resources — PRISTINE
third_party/*/src        vendored upstream mods (git subtree)
own_mods/*/src           local mods, same treatment
gfx/, patches/, lang/    upstream runtime assets staged into builds
tools/fontgen/           OFL TTF + atlas generator (:generateCopyrightFont → build/generated-gfx, staged into gfx/)
isos/                    local dev discs ONLY (.gitignore '*')

android/                 Android subproject (reference implementation)
ios/                     future iOS subproject
windows/                 future Windows subproject
linux/                   future Linux subproject
```

## The platform subproject pattern

Every platform module implements the same pipeline. Names shown are the
Android ones; other platforms use the same names.

1. **`stageSharedSources` (Sync)** — copy the shared source roots
   (`src/main/java`, vendored mod roots) into
   `<platform>/build/shared-sources-unpatched`.
2. **`patchSharedSources` (Sync)** — copy staged sources into
   `shared-sources` and apply `sharedLiteralTransforms`.
3. **Transform contract** — `sharedLiteralTransforms` maps
   path-relative-to-staged-root → `{literal: replacement}` pairs:
   - A literal that no longer matches **fails the build loudly**
     ("upstream changed; update sharedLiteralTransforms") — transforms are
     never silently dropped.
   - Transforms are **idempotent** — re-running a patch on already-patched
     text is a no-op.
   - **Never duplicate a file key** — later entries overwrite earlier ones
     (Android build.gradle guards this explicitly).
   - Prefer the smallest literal that uniquely anchors the change.
4. **Compile** — staged shared sources + platform glue under
   `<platform>/src/main/java` compile together into the platform jar /
   classes. Platform glue lives in `legend.game.<platform>.*` (e.g.
   `legend.game.android.MainActivity`) or shadows upstream classes in the
   same package when upstream expects them (e.g. Android's LWJGL/OpenAL
   shims).
5. **Package** — each platform produces its native artifact (APK, .ipa,
   .exe/.msi, AppImage/deb) from `build/dist` (or the platform's standard
   output dir).

## Platform: android/ (reference)

`android/build.gradle` + `android/src/main/java` (68 glue classes,
`legend.game.android.*` + shaded `org.lwjgl`/`org.lwjgl.openal` shims for
the missing desktop APIs).

- **Toolchain**: AGP app module. `minSdk 26`, `compileSdk/targetSdk 37`,
  `arm64-v8a` + `x86_64`. App runs on Android's Java 17 runtime; engine
  sources stay at upstream's Java 25 level via desugaring-compatible
  compilation of the staged tree.
- **Exclusions**: upstream desktop-only files are dropped at staging
  (`SdlWindow`, `SdlInput`, updater/debugger classes, etc.) and replaced by
  `AndroidPlatformManager`/`AndroidWindow`/`AndroidInput` glue.
- **Rendering**: OpenGL ES via the device driver; `GlesCompat` +
  `patchGfxShaders`/`transpileShaders` adapt upstream shaders;
  `ShaderBinaryCache` + `ShaderWarmup` cut first-run hitching.
- **Input**: `TouchControlsView` — movable/resizable glass-and-gold
  controls (floating stick, d-pad, face cluster, shoulders); PlayStation/
  Xbox/Switch prompt sets; physical gamepads pass through upstream's path.
- **Tooling/inspection**: `GameInspector` exposes a loopback live-text
  screen feed + accessibility nodes so automated testing works without
  screenshots; `CrashReporter` relays crash logs; `LauncherView` is the
  single pre-launch screen — normal mode offers Launch + renderer/driver
  sheets, setup mode (no unpacked game data or `force_setup`) stages disc
  images (SAF picker + internal `isos/` fallback) behind the same shell.
  Launch/Start first runs the game-data prep (unpack + script patches)
  in the launcher via `AndroidEnv.prepareGameData` — a real progress bar
  fed by staged `unpackProgress`/`patchProgress` hooks in Unpacker and
  ScriptPatcher — then `isGameDataPrepared()` makes the GameEngine
  transform skip its own INIT_LOCK prep block (it still runs as the
  fallback when `skip_launcher` bypasses the launcher). The bundled
  `assets/lang/unpacker.en.lang` is fed through
  `GameEngine.addLangOverrides` for status text, since LANG isn't
  initialized until mod boot.
- **Diagnostics** (`legend.game.android.diagnostics.*`): embedded
  diagnostics/logging subsystem — session-scoped `.log` + `.jsonl` pairs
  under `logs/sessions/` (`DiagnosticsManager` + bounded async drain),
  engine-log bridging categorised into ENGINE/GRAPHICS/AUDIO/INPUT/
  STORAGE/MODS/RUNTIME/JNI/PERFORMANCE/ANDROID/LIFECYCLE/NETWORK,
  GL-thread graphics info, frame-time + heap sampling from
  `AndroidWindow.tick`, ANR watchdog, and a native signal handler
  (`diag_jni.c` in `scopus`, writes a crash marker file). Storage goes
  through `DiagnosticsStorage` (MediaStore vs plain dirs, same as
  `GameLog` — which now delegates to it). UI = `diagnostics/ui/*`:
  player `DiagnosticsActivity` (overview/issues/crashes/report ZIP
  export) plus dev `LogViewerActivity`/`DeveloperDiagnosticsActivity`/
  `PerformanceActivity`/`CrashHistoryActivity`, all launchable without
  the engine (`MainActivity --ez diagnostics true`, `adb root` can start
  the non-exported sub-activities directly). Access gating:
  `DiagnosticsManager.access()` = DEVELOPER for debuggable builds or
  after the hidden unlock (7 taps on the version footer in the launcher
  or diagnostics screen → `dev_diagnostics` pref); players see
  FATAL/ERROR/WARN only. Shares go through `ShareProvider` (staged
  cache copies — MediaStore URIs leak the numeric row id as filename);
  report ZIP = `reports/report-<ts>.zip` (manifest.json, report.json,
  device/, sessions/, performance/samples.csv — never saves/ISOs).
- **Storage**: `Documents/Severed Chains/` is the default home for the
  user-facing dirs — `Saves/`, `ISOs/`, `logs/` (newest 10 files) and
  `drivers/` (Vulkan driver drop-ins). One pref (`save_location`:
  auto/internal/documents/sd — the in-game "Storage location" entry)
  moves all of them together: `auto`/`documents` → Documents when the
  all-files grant exists (logs fall back to MediaStore without it), `sd`
  → `<sd>/Severed Chains/` (app-private SD dir when the volume root
  isn't writable), `internal` → filesDir. `AndroidEnv.sdSubdir()`,
  `isoDirs()`, `isoDestDir()`, `driversDirs()` and `logsDir()` are the
  resolution points; ISO and driver *scanning* covers every accessible
  location regardless of the pick. `files/` and config state live in
  the app-private filesDir via `JdkCompat.base`; there is no user mods
  dir (bundled mods load via the classpath `legend` scan). `AndroidEnv`
  handles legacy-dir migration and the public-dir sync.
- **Game-data location** (`game_data_location` pref: auto/internal/sd):
  the multi-GB `files/` tree can live on the app-private SD dir
  (`getExternalFilesDirs()[1+]`, write-probed — an ro-mounted card counts
  as unavailable). All `files/` paths in staged sources route through
  `AndroidEnv.gameFilesDir()` — update the transform, never add a new
  `Path.of("files...")`. Selecting a new root flags
  `game_data_migrate_from`; `MainActivity` runs the copy pre-boot with a
  progress screen via `DataMigration` (verify-then-delete; failures
  revert the pref). Patches/config/ISOs/saves stay where they were —
  saves have their own picker.
- **Dual-screen / foldables**: `SecondaryDisplayController` attaches a
  `PartyDashboard` `Presentation` to `DISPLAY_CATEGORY_PRESENTATION`
  displays (AYN Thor etc.); while a panel is attached the touch controls
  are suppressed and the IconTurnOrder mod renders regardless of config so
  the dashboard gets icon art. On foldables a `TYPE_HINGE_ANGLE` sensor
  (API 30+, 30–160° = half-opened) triggers the same dashboard as an
  in-window sibling — book-style devices only: the window must be
  landscape (laptop posture), which excludes flip-style foldables whose
  flex posture stays portrait — game surface on the top half, dashboard
  centred 4:3
  in the bottom half, touch controls split into the side strips (SEL left,
  STA right) via `TouchControlsView.setFolded`. Both paths feed data
  through `PartyFeed`/`LiveParty` (`AndroidWindow.onDraw` ticks it) — the
  `second_screen` config gates both.
- **Signing**: release/debug share the keystore from
  `releaseKeystorePath`/env vars (`SIGNING_*`); `perf` build type exists
  for profiling.
- **CI**: `.github/workflows/android.yml` builds/stamps releases.
- **Build**: `./gradlew :android:assembleRelease` (or `assembleDebug`).

## Platform: android/ ANGLE (Vulkan backend)

Android reuses the same ANGLE checkout but Android targets only build on
Linux — `.github/workflows/angle-android.yml` (dispatch-only) does a
shallow pinned sync + `autoninja libEGL libGLESv2` on an ubuntu runner
and uploads `libEGL_angle.so`/`libGLESv2_angle.so` as the
`angle-android-arm64` artifact. The pinned rev is `f64775b0d`.

- **Bundling**: `bundleAngleLibs` copies the libs into
  `assets/angle/arm64-v8a/`; the APK builds pull them from
  `-PangleAndroidLibsDir` (default `/Volumes/Storage/angle-build/
  out/Android`). `android.yml` downloads the workflow artifact for CI
  builds; locally, download the artifact into that dir once via
  `gh run download -n angle-android-arm64`.
- **Keep the `_angle` filenames** — ANGLE's libEGL is a loader that
  dlopens `libGLESv2_angle.so` from its own module dir; renaming breaks
  the sibling lookup.
- **Runtime**: `AngleLibs` extracts the libs to filesDir (assets rather
  than jniLibs so the sonames can't shadow system libs); `GlNative`
  (generated by `android/tools/gen_gl_jni.py`) dlopens them and resolves
  all ~104 GLES entry points via dlsym — ANGLE's `eglGetProcAddress`
  segfaults before `eglInitialize`, so it must not be used pre-init.
  `eglGetPlatformDisplay` takes `EGLAttrib` pairs (64-bit), not EGLint.
- **Selection**: `renderer_backend` config (auto/gles/vulkan) in
  Graphics options, mirrored to an AndroidEnv pref. AUTO tries Vulkan
  when ANGLE is bundled and the last boot didn't die during ANGLE init;
  any failure falls back to the system GLES driver.
- **Pre-launch picker**: `LauncherView` runs before every engine boot
  (skipped via the `skip_launcher` pref / its own switch; `-e
  force_launcher 1` reopens) with backend + `vulkan_driver` pickers.
  `vulkan_driver` = `auto` / `system` / a `vulkan.*.so` filename —
  `TurnipLibs.resolve()` maps auto to the driver matching the SoC's
  Adreno generation (`/sys/class/kgsl/kgsl-3d0/gpu_model` → `ad06xx`/
  `ad07xx`/`ad08xx` token). `AndroidWindow.createAngleContext` exports
  `SC_TURNIP_DIR`/`SC_TURNIP_NAME` before `GlNative.init`; the `libscvk`
  shim forwards ANGLE's dlopened `libvulkan.so` into the
  libadrenotools-poisoned private loader with that driver, or passes
  through to stock when the name is `system`.
- **Driver pool**: `TurnipLibs` extracts bundled `assets/turnip/
  vulkan.*.so` (HAL modules from e.g. KIMCHI Mesa builds — the `ad07xx`
  filename is convention, check the compiled device table) AND imports
  user-dropped `vulkan.*.so` from `Documents/Severed Chains/drivers/`
  into `files/turnip/` (shared storage is noexec → copy required).
  That's the whole story for other Adreno SoCs — no APK change needed.
- **Turnip caveat**: the old KIMCHI r8 build's deferred-swapchain path
  was broken (NULL-deref in the internal WSI bind); the bundled
  Banners-Turnip Mesa 27 build handles DEFERRED correctly, so no ANGLE
  feature override is needed. Turnip gets ES 3.2 + `GL_EXT_geometry_shader`
  in the extension string but GS caps report 0 on a610; the vendor GLES
  driver natively does ES 3.2 + real geometry shaders on this device.
  Driver sources: github.com/The412Banner/Banners-Turnip (per-SoC Mesa
  main builds), github.com/K11MCH1/AdrenoToolsDrivers (Turnip + extracted
  vendor builds), github.com/v3kt0r-87/Mesa-Turnip-Builder (stable Mesa).
- **Capability note**: ANGLE's Vulkan backend reports ES 3.1 on the Moto
  G Play (Adreno 610) over stock kgsl Vulkan — no geometry shaders, same
  `-310` shader variant path as the system driver. The feature's value
  is a second driver path for vendor GL bugs + Vulkan perf, not extra
  ES features.

## Platform: ios/ (planned)

GLES-over-Metal (ANGLE is mandatory — iOS has no system GL) with Android's
input layer.

- **Structure**: `ios/build.gradle` + `ios/src/main/java/legend/game/ios/`
  — `BundleMain` (sandbox container wiring) + `AngleContext` (iOS ANGLE
  build, EGL-on-CAMetalLayer).
- **Rendering**: staged `SdlWindow` transforms hooking context creation;
  iOS Metal has no geometry shaders so the GS-free TMD path (vertex-shader
  sibling-carry + face cull) applies.
- **Input**: port `TouchControlsView` + `AndroidInput` logic into
  `IosInput`/`IosWindow` — the layout/prompt-set feature set carries over.
- **Storage**: app-container `Documents/` (already the sandbox's
  user-visible dir) — same symlink indirection, minus a home dir.
- **Packaging**: `.ipa` via Xcode project wrapping the jpackage runtime
  (or GraalVM/AOT if the runtime-size story requires it); Xcode handles
  signing/provisioning rather than Gradle.

## Platform: windows/ (planned)

- **Structure**: `windows/build.gradle` +
  `windows/src/main/java/legend/game/windows/` — `BundleMain` (writes
  `Documents/Severed Chains` or `%APPDATA%` indirection) + `AngleContext`
  variant using `libEGL.dll`/`libGLESv2.dll` (ANGLE D3D11 backend — the
  most-compatible path on Windows) or upstream GL where present.
- **Packaging**: jpackage `--type msi`/`exe` (or portable zip), same
  staging/`user.dir` trick, same JVM flags.

## Platform: linux/ (planned)

Lightest port — upstream already targets desktop Linux GL 3.3.

- **Structure**: `linux/build.gradle` + minimal glue — likely no rendering
  transform at all; the interesting transforms are storage redirection
  (`~/.local/share/Severed Chains` per XDG) and packaging.
- **Packaging**: AppImage or tarball via jpackage `app-image`; no signing.

## Cross-cutting rules

- **Never ship ISOs.** `isos/` is `.gitignore`d (`*`), excluded from every
  `assets.srcDirs`, jpackage input and CI artifact. Discs reach devices/
  bundles only via `adb push` or manual copy into the platform's
  `Documents/Severed Chains` dir.
- **Never edit `src/main/java` for platform behaviour.** If a platform
  needs an upstream hook, add a staged transform + glue class — the way
  `GlesCompat`/`BattleHud` hooks work on Android.
- **Transforms fail loudly.** If `patchSharedSources` throws after an
  upstream pull, update `sharedLiteralTransforms` to match the new
  upstream text — don't weaken the check.
- **Match upstream feature-for-feature.** The shared jar still builds via
  `./gradlew jar` and `./gradlew run` — platform modules must not break it.
- **Java versions**: engine = Java 25 (upstream). Android runtime = 17
  (platform constraint). Platform glue follows its own toolchain.
- **External layout**: ANGLE lives at `/Volumes/Storage/angle-build`;
  Android SDK/AVDs/Gradle home are symlinked into `/Volumes/Storage/
  dev-env/` — internal-disk builds of anything big are wrong.

## Quick reference

```
./gradlew :android:assembleRelease      # APK
./gradlew jar && ./gradlew run          # vanilla upstream desktop build

# ANGLE (external checkout, depot_tools on PATH):
cd /Volumes/Storage/angle-build
autoninja -C out/Release libEGL libGLESv2   # or bare 'autoninja -C out/Release'
```
