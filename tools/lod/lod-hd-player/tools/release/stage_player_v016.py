"""Stage a local Player v0.1.6 test folder (tmp/v016-test-build) from a clean jar build of the committed engine sources.

Local qualification only: nothing is packaged or published. The published v0.1.5 runtime is the base; assets new since then come from the
accepted AI_Models derivative folders. Every catalog asset and state file is hash-checked, no saves are copied, and an existing target folder
is refused. Run from anywhere:

    python -I stage_player_v016.py <Windows x64 Java 25 folder> <retail files folder>
"""
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import zipfile

ENGINE = pathlib.Path(__file__).resolve().parents[2]
WORKSPACE = ENGINE.parents[1]
BASE = WORKSPACE / "tmp" / "v033-qual-companion" / "player-v015"
OUT = WORKSPACE / "tmp" / "v016-test-build"
# Derivative folder names promoted since v0.1.5.
PROMOTED = ("battle-rig-v2", "runtime-rig-v4", "native-field-runtime-v2")


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def copy_checked(source, target, expected):
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    if sha(target) != expected:
        sys.exit(f"Hash mismatch: {source}")


ENGINE_INPUTS = ("src/main", "build.gradle", "settings.gradle", "gradle")
# Copied into the staged runtime as it is on disk, so it must be committed too.
STAGED_SCRIPTS = tuple("tools/release/" + name for name in (
    "Launch-HDRelease.ps1", "Scenery-Configuration.ps1", "scenery-seed.json"))


def jar_commit(jar):
    """The commit recorded in a jar's manifest, or None."""
    with zipfile.ZipFile(jar) as archive:
        text = archive.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n ", "").replace("\n ", "")
    for line in text.splitlines():
        if line.startswith("Implementation-Commit: "):
            return line.split(": ", 1)[1].strip()
    return None


def build_jar(jdk, commit):
    """A clean offline jar build of the committed sources; never reuses whatever jar happens to be on disk."""
    environment = dict(os.environ, JAVA_HOME=str(jdk))
    environment.setdefault("GRADLE_USER_HOME", str(ENGINE.parent / ".gradle-user-home"))
    subprocess.run([str(ENGINE / "gradlew.bat"), "-p", str(ENGINE), "--offline", "--no-daemon", "clean", "jar",
                    f"-PbuildCommit={commit}", "--console=plain"], cwd=ENGINE, env=environment, check=True)
    jar = ENGINE / "build" / "libs" / "lod-game-snapshot.jar"
    if jar_commit(jar) != commit:
        sys.exit("The built jar does not record the commit it was built from.")
    return jar


def promoted_files():
    found = {}
    for folder in (WORKSPACE / "AI_Models").rglob("*"):
        if folder.is_dir() and folder.name in PROMOTED:
            for path in folder.rglob("*"):
                if path.is_file():
                    found[(path.parent.name, path.name, sha(path))] = path
    return found


def source_of(name, expected, promoted):
    base = BASE / "runtime" / name
    if base.is_file():
        return base
    key = (name.split("/")[-2], name.split("/")[-1], expected)
    if key not in promoted:
        sys.exit(f"No accepted source for {name}")
    return promoted[key]


def main():
    if len(sys.argv) != 3 or not (pathlib.Path(sys.argv[1]) / "bin" / "java.exe").is_file() or not pathlib.Path(sys.argv[2]).is_dir():
        sys.exit("Give the Windows x64 Java 25 folder and the retail files folder.")
    retail = str(pathlib.Path(sys.argv[2]).resolve()).replace("'", "''")
    jdk = str(pathlib.Path(sys.argv[1]).resolve()).replace("'", "''")
    if OUT.exists():
        sys.exit(f"{OUT} already exists; refusing to overwrite.")
    git = ["git", "-C", str(ENGINE)]
    if subprocess.check_output(git + ["status", "--porcelain", "--", *ENGINE_INPUTS, *STAGED_SCRIPTS]).strip():
        sys.exit("Commit the engine sources before staging.")
    commit = subprocess.check_output(git + ["rev-parse", "HEAD"], text=True).strip()
    jar = build_jar(pathlib.Path(sys.argv[1]).resolve(), commit)
    catalog = json.loads((ENGINE / "src/main/resources/legend/game/release/release-catalog-v1.json").read_text(encoding="utf-8"))
    runtime, state = OUT / "runtime", OUT / "state"

    promoted = promoted_files()
    for name, expected in catalog["assets"].items():
        copy_checked(source_of(name, expected, promoted), runtime / name, expected)
    for name, expected in catalog["state_files"].items():
        copy_checked(BASE / "state" / name, state / name, expected)
    for name in (".hd-state-v1", "config.conf", "log4j2.xml"):
        if (BASE / "state" / name).is_file():  # config.conf only exists once a Player has run
            shutil.copyfile(BASE / "state" / name, state / name)
    (state / "saves").mkdir(exist_ok=True)

    lock = json.loads((BASE / "runtime" / "runtime-lock.json").read_text(encoding="utf-8-sig"))
    for entry in lock["classpath"][1:]:
        copy_checked(BASE / "runtime" / entry["path"], runtime / entry["path"], entry["sha256"])
    if (BASE / "runtime" / "notices").is_dir():
        shutil.copytree(BASE / "runtime" / "notices", runtime / "notices")
    name = f"lod-game-{commit}.jar"
    shutil.copyfile(jar, runtime / name)
    lock["classpath"][0].update(component=commit, file=name, path=name, bytes=(runtime / name).stat().st_size, sha256=sha(runtime / name))
    (runtime / "runtime-lock.json").write_text(json.dumps(lock, indent=2), encoding="utf-8", newline="\n")
    shutil.copyfile(ENGINE / "tools/release/Launch-HDRelease.ps1", runtime / "Launch-HDRelease.ps1")
    for helper in ("Scenery-Configuration.ps1", "scenery-seed.json"):
        source = ENGINE / "tools/release" / helper
        copy_checked(source, runtime / helper, sha(source))

    launcher = f"""#requires -Version 5.1
param([switch]$VerifyOnly, [switch]$Native)
$ErrorActionPreference = 'Stop'
$retail = '{retail}'
$play = @{{ JavaHome = '{jdk}'; State = (Join-Path $PSScriptRoot 'state'); RetailFiles = $retail
  TrustedRuntimeLockSha256 = '{sha(runtime / "runtime-lock.json")}'; VerifyOnly = [bool]$VerifyOnly; Native = [bool]$Native }}
& (Join-Path $PSScriptRoot 'runtime\\Launch-HDRelease.ps1') @play
exit $LASTEXITCODE
"""
    (OUT / "Play.ps1").write_text(launcher, encoding="utf-8-sig", newline="\r\n")
    for label, switch in (("Play HD", ""), ("Play Native", " -Native")):
        body = f'@echo off\npowershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Play.ps1"{switch} %*\nif errorlevel 1 pause\n'
        (OUT / f"{label}.cmd").write_text(body, encoding="ascii", newline="\r\n")
    (OUT / "BUILD.json").write_text(json.dumps({"engine": commit, "jar_sha256": sha(runtime / name),
        "runtime_lock_sha256": sha(runtime / "runtime-lock.json")}, indent=2), encoding="utf-8")
    print(f"STAGED_OK engine={commit} assets={len(catalog['assets'])}")


if __name__ == "__main__":
    main()
