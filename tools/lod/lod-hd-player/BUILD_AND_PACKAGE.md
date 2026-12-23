# Build and test

## Current source build (contributors)

Use Windows x64, JDK 25 and the Gradle wrapper in this repository (Gradle 9.1.0). No game data is needed for these steps. Keep your original game data separate.

```powershell
.\gradlew.bat jar
.\gradlew.bat studioUnitTest
```

- `jar` builds the project JAR into `build/libs`, with dependency JARs in `build/libs/libs`. A newly built JAR can differ in ZIP metadata from a released one, so treat it as a development build.
- `studioUnitTest` is the hermetic test tier. The ordinary `test` task runs nothing; name the tier you want.
- Tasks that read extracted game data or private model folders (asset, packaged and Junction tiers, trials) are not supported on a bare clone. The Junction tier currently has one test that needs fixtures that are not published, so it is not green here yet.
- [Player installation](https://github.com/daemon2007/LOD-HD-Documentation/blob/main/PLAYER_INSTALL.md) · [Gradle distributions](https://gradle.org/releases/)

## Historical note

The original `v0.1.0-beta` media reassembly guide and `release-inputs/` records are archived at the [`v0.1.0-beta` tag](https://github.com/daemon2007/LOD-HD-Player/tree/v0.1.0-beta).
