# Release and replay-audit runners

Two PowerShell runners (Windows PowerShell 5.1 or later, JDK 25). Neither runs on a bare clone: both need
your own extracted retail game files, which are not part of this repository. For the public hermetic checks
see [CONTRIBUTING.md](../../CONTRIBUTING.md). Both check that `-JavaHome` (or `JAVA_HOME`) is a JDK 25 folder
and that the retail folder matches the pinned Dart combat model before doing anything else.

Both runners test the repository that contains the script. Pass `-EngineRoot` to test another checkout.

## Run-ReleaseTests.ps1

Runs `releaseInfrastructureTest` with its six `-Dm32b.*` inputs.

| Property | Runner parameter | What it is |
|---|---|---|
| `m32b.package` | `-Build` (`<Build>\runtime`) | Runtime folder of a staged Player test build (`tools/release/stage_player_v016.py`). |
| `m32b.state` | `-Build` (`<Build>\state`) | State folder of the same staged build. |
| `m32b.retail` | `-RetailFiles` | Your extracted retail `files` folder. Its Dart combat model must match the hash pinned in `RetailNativeProfile`. |
| `m32b.java` | `-JavaHome` or `JAVA_HOME` | JDK 25 folder. |
| `m32b.development` | `-DevelopmentFiles` | Read-only extracted `files` folder of an existing installation. Never written. |
| `m32b.runtimeLock` | derived | SHA-256 of `<Build>\runtime\runtime-lock.json`. |

Example (replace the quoted paths with your own):

```powershell
$build  = 'D:\lod\player-test-build'
$retail = 'D:\lod\retail\files'
$dev    = 'D:\lod\installation\files'
.\tools\release\Run-ReleaseTests.ps1 -Build $build -RetailFiles $retail -DevelopmentFiles $dev
```

Output: the failed and skipped test lines, the Gradle build result and `EXIT=<code>`. Passing tests are listed
only in the full log, which defaults to `build\release-tests.log` (change with `-Log`). Gradle runs `--offline`
unless you pass `-Online`.

## Run-ReplayAudit.ps1

Compiles `tools/posestudio/EngineReplayAudit.java` and replays calibrated clips through the engine, reporting
matrix and root-travel differences. Compile the tree first, from the repository root:

```powershell
.\gradlew.bat jar poseStudioJar poseStudioLibs compileTestJava
```

| Input | Runner parameter | What it is |
|---|---|---|
| Retail files | `-RetailFiles` | Same extraction and pin check as above. |
| Models | `-ModelsRoot` | Folder of character model families (`STUDIO_PARITY_MODELS`). |
| Clips | `-Clips` | One or more calibrated `*.anim.json` files, as an array. |
| JDK | `-JavaHome` or `JAVA_HOME` | JDK 25 folder. |

Example:

```powershell
$retail = 'D:\lod\retail\files'
$models = 'D:\lod\models'
$clips  = @('D:\lod\clips\walk-1.anim.json', 'D:\lod\clips\idle-0.anim.json')
.\tools\release\Run-ReplayAudit.ps1 -RetailFiles $retail -ModelsRoot $models -Clips $clips
```

Work files and the log go to `build\replay-audit` (change with `-OutDir`). The commit recorded with the result is
`git rev-parse HEAD` of the engine root, so that folder must be a Git checkout, unless you pass `-EngineHead`.
The exit code is the audit's.
