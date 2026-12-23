"""Stage the local Player v0.1.4 capture folder (tmp/v014-v3-dart) from a built engine jar.

Local qualification only: nothing is packaged or published. Every catalog asset and state file is hash-checked, no saves are copied, and an
existing target folder is refused. Run from anywhere:

    python -I stage_player_v014.py <Windows x64 Java 25 folder>
"""
import hashlib
import json
import pathlib
import shutil
import subprocess
import sys

ENGINE = pathlib.Path(__file__).resolve().parents[2]
WORKSPACE = ENGINE.parents[1]
BASE = WORKSPACE / "tmp" / "v013-player" / "cove" / "Player"
OUT = WORKSPACE / "tmp" / "v014-v3-dart"
V3 = WORKSPACE / "AI_Models" / "Dart" / "V3"
NEW_ASSETS = {
    "assets/p218/runtime-rig-v3": V3 / "Field" / "Derivatives" / "runtime-rig-v3",
    "assets/p219/battle-rig-v1": V3 / "Battle" / "Derivatives" / "battle-rig-v1",
}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def copy_checked(source, target, expected):
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    if sha(target) != expected:
        sys.exit(f"Hash mismatch: {source}")


def source_of(name):
    for prefix, folder in NEW_ASSETS.items():
        if name.startswith(prefix + "/"):
            return folder / name[len(prefix) + 1:]
    return BASE / "runtime" / name


def main():
    if len(sys.argv) != 2 or not (pathlib.Path(sys.argv[1]) / "bin" / "java.exe").is_file():
        sys.exit("Give the Windows x64 Java 25 folder.")
    jdk = str(pathlib.Path(sys.argv[1]).resolve()).replace("'", "''")
    if OUT.exists():
        sys.exit(f"{OUT} already exists; refusing to overwrite.")
    git = ["git", "-C", str(ENGINE)]
    if subprocess.check_output(git + ["status", "--porcelain", "--", "src/main", "build.gradle"]).strip():
        sys.exit("Commit the engine sources before staging.")
    commit = subprocess.check_output(git + ["rev-parse", "HEAD"], text=True).strip()
    jar = ENGINE / "build" / "libs" / "lod-game-snapshot.jar"
    catalog = json.loads((ENGINE / "src/main/resources/legend/game/release/release-catalog-v1.json").read_text(encoding="utf-8"))
    runtime, state = OUT / "runtime", OUT / "state"

    for name, expected in catalog["assets"].items():
        copy_checked(source_of(name), runtime / name, expected)
    for name, expected in catalog["state_files"].items():
        copy_checked(BASE / "state" / name, state / name, expected)
    for name in (".hd-state-v1", "config.conf", "log4j2.xml"):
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

    launcher = f"""#requires -Version 5.1
param([switch]$VerifyOnly, [switch]$Native)
$ErrorActionPreference = 'Stop'
$retail = (Get-Item (Join-Path $PSScriptRoot '..\\m3-3-qualification\\New Retail Data*\\files')).FullName
$play = @{{ JavaHome = '{jdk}'; State = (Join-Path $PSScriptRoot 'state'); RetailFiles = $retail
  TrustedRuntimeLockSha256 = '{sha(runtime / "runtime-lock.json")}'; VerifyOnly = [bool]$VerifyOnly; Native = [bool]$Native }}
& (Join-Path $PSScriptRoot 'runtime\\Launch-HDRelease.ps1') @play
exit $LASTEXITCODE
"""
    (OUT / "Play.ps1").write_text(launcher, encoding="ascii", newline="\r\n")
    for label, switch in (("Play HD", ""), ("Play Native", " -Native")):
        body = f'@echo off\npowershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Play.ps1"{switch} %*\nif errorlevel 1 pause\n'
        (OUT / f"{label}.cmd").write_text(body, encoding="ascii", newline="\r\n")
    (OUT / "BUILD.json").write_text(json.dumps({"engine": commit, "jar_sha256": sha(runtime / name),
        "runtime_lock_sha256": sha(runtime / "runtime-lock.json")}, indent=2), encoding="utf-8")
    print(f"STAGED_OK engine={commit} assets={len(catalog['assets'])}")


if __name__ == "__main__":
    main()
