# Build LOD Character Studio

> **Note — source version on `main`:** The source tree currently checked in on `LOD-Studio` `main` is the historical **`HD Pose Studio v0.3.1-beta`** projection (`ed08fab7da23f7f69f8be370d077d0dd7cffe7c9`). It is **not** `v0.4.0-beta`. A full refresh of `LOD-Studio` `main` to `v0.4.0-beta` is tracked on the project backlog.
>
> **For `LOD Character Studio v0.4.0-beta` corresponding source**, download the release archives from **[LOD-Studio `v0.4.0-beta`](https://github.com/daemon2007/LOD-Studio/releases/tag/v0.4.0-beta)**:
> - `LOD-Character-Studio-v0.4.0-beta-studio-source.zip` — Studio source (`dd4ef06f6`, SHA-256 `298787755aee92e234d92ea56c6a415d328eea17051a5ed7abafa34d7095c802`)
> - `LOD-Character-Studio-v0.4.0-beta-engine-source.zip` — Companion Engine source (`eeabd8025`, SHA-256 `8c279b4e8599d02808b56f04c44a2af4a4e53fe8966e9556a816454387af882b`)
> - `LOD-Character-Studio-v0.4.0-beta-companion-third-party-source.zip` — Companion third-party libraries source (SHA-256 `c86e4bd22bc6f4958fcd9408aa65161bf5201066112b5d80a3a4974187598f8e`)
> - `LOD-Character-Studio-v0.4.0-beta-academy-v27-learner.zip` — Interactive Academy v27 learner archive (SHA-256 `b858742a8b7ed6af72833ca84dc095fb30aa3273086471148c5b64ddfc87eb3c`)

## Historical: building the `v0.3.1-beta` source on `main`

Use Windows x64 JDK 25 with `jpackage` and `jmods`, PowerShell 7 and Gradle 9.1.0. See [SOURCE-README.md](SOURCE-README.md).

```powershell
gradle wrapper --gradle-version 9.1.0
.\gradlew.bat poseStudioJar poseStudioLibs --no-daemon
.\tools\posestudio\Build-PoseStudioExe.ps1 -Jdk 'D:\Java\jdk-25' -AcademyZip 'D:\Downloads\LOD-Character-Studio-v0.3.2-beta-academy-v26.1-learner.zip' -OutputDir 'D:\Studio-Build-Output'
```

The historical Academy archive is attached to the [`v0.3.2-beta` release](https://github.com/daemon2007/LOD-Studio/releases/tag/v0.3.2-beta). The build runs Gradle itself, so run it where the wrapper above was generated. To use the released `v0.4.0-beta` binaries, download them from [Releases](https://github.com/daemon2007/LOD-Studio/releases/tag/v0.4.0-beta).
