#!/usr/bin/env python3
"""Validate deterministic CycloneDX 1.5 dependency inventories and monitor OSV advisories.

Supports:
  --mode offline  Validate local SBOM schema, determinism (no timestamp/serialNumber),
                  SHA-256 integrity fields, purl coverage, and optional local OSV snapshot age.
  --mode osv      Query https://api.osv.dev/v1/querybatch for Maven purls and write a
                  timestamped UTC JSON snapshot and Markdown summary without modifying builds.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
OSV_BATCH_URL = "https://api.osv.dev/v1/querybatch"
OSV_VULN_URL = "https://api.osv.dev/v1/vulns/"


def validate_sbom(path: Path) -> tuple[list[dict], dict]:
  if not path.is_file():
    raise ValueError(f"Missing SBOM file: {path}")
  data = json.loads(path.read_text(encoding="utf-8"))
  if data.get("bomFormat") != "CycloneDX" or data.get("specVersion") != "1.5":
    raise ValueError(f"Invalid CycloneDX header in {path}")
  if "serialNumber" in data or ("metadata" in data and "timestamp" in data["metadata"]):
    raise ValueError(f"Non-deterministic metadata (serialNumber/timestamp) in {path}")
  comps = data.get("components")
  if not isinstance(comps, list) or not comps:
    raise ValueError(f"SBOM has no components: {path}")

  purls = 0
  seen_refs: set[str] = set()
  for comp in comps:
    ctype = comp.get("type")
    if ctype not in ("library", "application"):
      raise ValueError(f"Unexpected component type {ctype!r} in {path}")
    if not comp.get("name") or not comp.get("version"):
      raise ValueError(f"Missing name/version in {path}: {comp}")
    hashes = comp.get("hashes") or []
    sha = next((h.get("content") for h in hashes if h.get("alg") == "SHA-256"), "")
    if not SHA256_RE.match(sha):
      raise ValueError(f"Invalid SHA-256 for {comp.get('name')} in {path}: {sha!r}")
    purl = comp.get("purl", "")
    if ctype == "library":
      if not purl.startswith("pkg:maven/"):
        raise ValueError(f"Library component missing Maven purl in {path}: {comp.get('name')}")
      purls += 1
    ref = comp.get("bom-ref", f"{comp.get('group','')}:{comp.get('name')}:{comp.get('version')}:{sha[:8]}")
    if ref in seen_refs:
      raise ValueError(f"Duplicate component ref {ref} in {path}")
    seen_refs.add(ref)

  return comps, {
      "path": str(path),
      "components": len(comps),
      "maven_purls": purls,
  }


def http_json(url: str, payload: dict | None = None) -> dict:
  headers = {"Accept": "application/json", "User-Agent": "LOD-HD-SBOM-Check/1.0"}
  body = None
  if payload is not None:
    headers["Content-Type"] = "application/json"
    body = json.dumps(payload).encode("utf-8")
  req = urllib.request.Request(url, data=body, headers=headers, method="POST" if body else "GET")
  with urllib.request.urlopen(req, timeout=30) as resp:
    return json.loads(resp.read().decode("utf-8"))


def base_maven_purl(purl: str) -> str:
  # Strip classifier/type qualifiers so OSV matches coordinate+version cleanly while preserving provenance in SBOM.
  return purl.split("?", 1)[0]


def run_osv(sbom_paths: list[Path], out_json: Path, summary_out: Path | None) -> dict:
  sbom_stats = []
  purl_to_sources: dict[str, set[str]] = {}
  for path in sbom_paths:
    comps, stats = validate_sbom(path)
    sbom_stats.append(stats)
    for comp in comps:
      purl = comp.get("purl")
      if purl and purl.startswith("pkg:maven/"):
        key = base_maven_purl(purl)
        purl_to_sources.setdefault(key, set()).add(f"{path.name}:{comp.get('name')}@{comp.get('version')}")

  unique_purls = sorted(purl_to_sources.keys())
  queries = [{"package": {"purl": p}} for p in unique_purls]
  vuln_to_purls: dict[str, set[str]] = {}

  for i in range(0, len(queries), 100):
    chunk = queries[i:i + 100]
    resp = http_json(OSV_BATCH_URL, {"queries": chunk})
    for idx, res in enumerate(resp.get("results", [])):
      purl = unique_purls[i + idx]
      for v in res.get("vulns") or []:
        vid = v.get("id")
        if vid:
          vuln_to_purls.setdefault(vid, set()).add(purl)

  advisories = []
  for vid in sorted(vuln_to_purls.keys()):
    detail = http_json(OSV_VULN_URL + vid)
    affected_pkgs = sorted(vuln_to_purls[vid])
    sev_list = [f"{s.get('type')}:{s.get('score')}" for s in (detail.get("severity") or [])]
    db_sev = (detail.get("database_specific") or {}).get("severity")
    advisories.append({
        "id": vid,
        "aliases": detail.get("aliases") or [],
        "severity": db_sev or (", ".join(sev_list) if sev_list else "UNSPECIFIED"),
        "summary": (detail.get("summary") or detail.get("details") or "").strip().splitlines()[0][:200],
        "affected_purls": affected_pkgs,
        "affected_sources": sorted({src for p in affected_pkgs for src in purl_to_sources[p]}),
    })

  queried_utc = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
  snapshot = {
      "schema": "lod-hd-osv-snapshot-v1",
      "queried_utc": queried_utc,
      "source": "https://api.osv.dev/v1/querybatch",
      "sboms": sbom_stats,
      "unique_maven_purls": len(unique_purls),
      "advisory_count": len(advisories),
      "advisories": advisories,
  }
  out_json.parent.mkdir(parents=True, exist_ok=True)
  out_json.write_text(json.dumps(snapshot, indent=2) + "\n", encoding="utf-8")

  if summary_out is not None:
    lines = [
        "# OSV Local Vulnerability Monitoring Summary",
        "",
        f"- **Queried UTC:** `{queried_utc}`",
        f"- **SBOMs checked:** `{len(sbom_stats)}` (`{len(unique_purls)}` unique base Maven purls)",
        f"- **Advisories found:** `{len(advisories)}`",
        "",
        "| SBOM | Components | Maven PURLs |",
        "|---|---:|---:|",
    ]
    for st in sbom_stats:
      lines.append(f"| `{Path(st['path']).name}` | {st['components']} | {st['maven_purls']} |")
    if advisories:
      lines += ["", "| ID | Severity | Summary | Affected |", "|---|---|---|---|"]
      for adv in advisories:
        lines.append(f"| `{adv['id']}` | `{adv['severity']}` | {adv['summary']} | {', '.join(adv['affected_sources'])} |")
    else:
      lines += ["", "No known OSV advisories reported for queried Maven coordinates."]
    summary_out.parent.mkdir(parents=True, exist_ok=True)
    summary_out.write_text("\n".join(lines) + "\n", encoding="utf-8")

  return snapshot


def run_offline(sbom_paths: list[Path], snapshot_path: Path | None) -> None:
  total_comp = 0
  total_purls = 0
  for path in sbom_paths:
    _comps, stats = validate_sbom(path)
    total_comp += stats["components"]
    total_purls += stats["maven_purls"]
    print(f"SBOM_OK path={path} components={stats['components']} maven_purls={stats['maven_purls']}")

  if snapshot_path is not None:
    if not snapshot_path.is_file():
      raise ValueError(f"Missing local OSV snapshot: {snapshot_path}")
    snap = json.loads(snapshot_path.read_text(encoding="utf-8"))
    queried = dt.datetime.strptime(snap["queried_utc"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)
    age_hours = (dt.datetime.now(dt.timezone.utc) - queried).total_seconds() / 3600.0
    print(
        f"OSV_SNAPSHOT_OK queried_utc={snap['queried_utc']} age_hours={age_hours:.2f} "
        f"unique_purls={snap['unique_maven_purls']} advisories={snap['advisory_count']}"
    )
  print(f"OFFLINE_INVENTORY_OK sboms={len(sbom_paths)} total_components={total_comp} total_maven_purls={total_purls}")


def main() -> int:
  parser = argparse.ArgumentParser(description="Validate deterministic CycloneDX 1.5 SBOMs and check OSV advisories.")
  parser.add_argument("--mode", choices=("offline", "osv"), required=True)
  parser.add_argument("--sbom", action="append", required=True, help="Path to CycloneDX 1.5 JSON file (repeatable).")
  parser.add_argument("--snapshot", help="OSV snapshot JSON path (verified in offline mode, written in osv mode).")
  parser.add_argument("--summary-out", help="Optional Markdown summary path in osv mode.")
  args = parser.parse_args()

  sboms = [Path(p) for p in args.sbom]
  try:
    if args.mode == "offline":
      run_offline(sboms, Path(args.snapshot) if args.snapshot else None)
    else:
      out = Path(args.snapshot) if args.snapshot else Path("tmp/technical-debt/td-b4/osv-snapshot.json")
      summary = Path(args.summary_out) if args.summary_out else None
      snap = run_osv(sboms, out, summary)
      print(
          f"OSV_SCAN_OK queried_utc={snap['queried_utc']} sboms={len(sboms)} "
          f"unique_purls={snap['unique_maven_purls']} advisories={snap['advisory_count']}"
      )
    return 0
  except (ValueError, urllib.error.URLError) as exc:
    print(f"ERROR: {exc}", file=sys.stderr)
    return 1


if __name__ == "__main__":
  sys.exit(main())
