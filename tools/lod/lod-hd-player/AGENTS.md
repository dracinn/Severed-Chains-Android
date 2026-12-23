# Contributor agent instructions

- Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Keep changes focused, preserve
  existing behavior, and add targeted regression tests for changed behavior.
- Validate with JDK 25 and `gradlew.bat --no-daemon jar studioUnitTest` on Windows.
  Plain `test` does not run Studio tests. Report failed, skipped, and unavailable
  checks separately.
- Keep game data, saves, disc images, private assets, credentials, and personal
  paths out of public changes and logs. Use synthetic inputs for public tests.
- Keep fork PR checks on `pull_request`, with a read-only token and GitHub-owned
  actions. Never run fork code with repository secrets, a write token, or
  `pull_request_target`. Do not change release automation or branch protections
  as part of an unrelated contribution.
