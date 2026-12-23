"""Stage versioned, locally supplied Studio regression inputs into a scratch clone."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile


def fingerprint(file: Path) -> tuple[int, str]:
    with file.open("rb") as data:
        return file.stat().st_size, hashlib.file_digest(data, "sha256").hexdigest()


def checked_file(root: Path, name: str) -> Path:
    relative = Path(name)
    if relative.is_absolute() or relative.drive or ".." in relative.parts:
        raise ValueError(f"Fixture path must be relative to its input directory: {name}")
    target = root / relative
    if target.resolve(strict=True) != target or not target.is_file():
        raise ValueError(f"Fixture must be a regular file without path redirection: {target}")
    return target


def prepare(checkout: Path, source: Path, manifest: Path) -> None:
    checkout = checkout.resolve(strict=True)
    source = source.resolve(strict=True)
    if not (checkout / ".git").is_dir() or checkout.name.casefold() == "pose-studio":
        raise ValueError("Use an independent scratch clone for asset qualification.")
    if source.is_relative_to(checkout):
        raise ValueError("Provide an independent source directory for the fixture inputs.")
    outputs = checkout / "outputs"
    if outputs.exists() or outputs.is_symlink():
        raise FileExistsError(f"Use a fresh clone with no outputs directory: {outputs}")
    data = json.loads(manifest.read_text(encoding="utf-8"))
    if data["version"] != 1 or not data["files"]:
        raise ValueError("Expected a nonempty version 1 fixture manifest.")
    records = data["files"]
    if len({record["path"].casefold() for record in records}) != len(records):
        raise ValueError("Fixture manifest has duplicate paths.")
    with tempfile.TemporaryDirectory(prefix=".studio-fixtures-", dir=checkout) as staging:
        prepared = Path(staging) / "outputs"
        for row in records:
            file = checked_file(source, row["path"])
            target = prepared / row["path"]
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(file, target)
            if fingerprint(target) != (row["bytes"], row["sha256"]):
                raise ValueError(f"Fixture input changed or does not match the manifest: {file}")
        prepared.rename(outputs)
    print(f"Prepared {len(records)} verified fixture inputs in {outputs}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", required=True, type=Path)
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--manifest", type=Path, default=Path(__file__).with_name("asset-fixtures-v1.json"))
    args = parser.parse_args()
    prepare(args.checkout, args.source, args.manifest)
