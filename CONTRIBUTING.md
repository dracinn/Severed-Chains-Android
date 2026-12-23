# Contributing to LOD HD Player

Use a branch in your fork and open a pull request against `main`. Keep each PR
focused on one change. Explain the problem, link the issue if there is one, and
report what you tested and what you could not run. Draft PRs are welcome when
you want feedback before the change is ready.

## Build and test without game data

On Windows x64 with JDK 25, run from a fresh checkout:

```powershell
.\gradlew.bat --no-daemon jar studioUnitTest
```

Contributor CI runs the same tasks and points `-Dposestudio.tmpdir` at the
runner's temporary directory. If Gradle rejects your local temporary directory,
pass `"-Dposestudio.tmpdir=<absolute directory>"` before the task names. Use an
existing writable directory outside the checkout's parent directory.

The first run needs network access for Gradle and dependencies. The default `test` task does not run the
Studio suite; name `studioUnitTest` explicitly. See [Build and Package](BUILD_AND_PACKAGE.md)
for build outputs and the historical release instructions.

The required job also runs two packaging checks, which need no game data:

```powershell
.\gradlew.bat --no-daemon packagedArtifactCheck apiCompatibilityCheck
```

- `packagedArtifactCheck` fails if the Studio JAR lacks a class or resource its own code uses (including classes
  named only in field or method signatures), or if a Player class uses a Studio-only class.
- `apiCompatibilityCheck` fails if the Player JAR removes, narrows (public to protected, newly final or abstract)
  or changes public API of an upstream Severed Chains class listed in `api/player-api-baseline.txt`, which would
  stop compiled mods from linking. Keep the old member
  where possible. For an intended break, add the exact baseline line plus ` # reason` (not blank)
  to `api/player-api-waivers.txt` so it is visible in review. Regression tests for both checks
  (`packagingChecksTest`) run first.

Contributor CI also runs `studioFilesystemJunctionTest` in a separate,
non-required Windows job. This suite uses a synthetic package fixture and
does not need a game extraction. To run it locally, use Windows PowerShell
and substitute `studioFilesystemJunctionTest` for `studioUnitTest` above.

## Checks that need local inputs

- In-game Player smoke tests and Studio native actor, scene, or animation
  checks need a compatible NTSC-U game extraction from your own discs (or an
  existing compatible extraction). See the [Player setup guide](https://github.com/daemon2007/LOD-HD-Documentation/blob/main/PLAYER_INSTALL.md).
- To verify the v1 Opus identity after XA extractor changes, use the retained
  raw `LODXA00.XA` archive from your own NTSC-U extraction:
  `.\gradlew.bat "-Dxa.locale.fixture=<absolute path to LODXA00.XA>" xaLocaleFixtureTest`.
  The task is not part of contributor CI, which has no retail data. When run
  explicitly, it reports a missing fixture as a local skip and fails in CI.
- The Studio asset and packaged GUI tiers need prepared asset fixtures and a
  compatible extraction for their retail-backed checks. Packaged and interactive
  GUI checks also need a suitable Windows desktop. Some approved rigs and golden
  fixtures are not part of this repository.
- File-symlink privilege checks are separate from the Junction tier and
  depend on the host's privileges.
  Report these and other unrun checks explicitly; do not present skips as passes.

Keep disc images, extracted game files, saves, private models, and historical
fixtures out of commits, attachments, and workflow artifacts. Share the affected
version, reproduction steps, and sanitized logs instead. Report security issues
privately as described in [SECURITY.md](SECURITY.md); do not post credentials or private data in an issue.

## License

This repository is licensed under the [GNU Affero General Public License v3.0](LICENSE). By
opening a pull request you agree that your contribution is licensed under the same terms.
