#!/usr/bin/env python3
"""Prunes obsolete fuel-price release assets after fuel-manifest.json has been uploaded.

Keeps every file referenced by the current or previous manifest plus fuel-manifest.json itself,
and deletes older country bundles only after they have aged past the phone manifest cache lifetime.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import subprocess
import sys


def parse_iso_epoch(raw: str) -> int | None:
    text = raw.strip()
    if not text:
        return None
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(text)
    except ValueError:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return int(dt.timestamp())


def read_manifest_files(path: Path | None) -> set[str]:
    if path is None or not path.is_file():
        return set()
    manifest = json.loads(path.read_text(encoding="utf-8"))
    return {str(item["file"]) for item in (manifest.get("countries") or []) if item.get("file")}


def select_obsolete_assets(
    assets: list[dict[str, object]],
    active_files: set[str],
    now_epoch: int,
    min_age_seconds: int,
    previous_files: set[str] | None = None,
) -> list[str]:
    keep = set(active_files) | set(previous_files or ()) | {"fuel-manifest.json"}
    obsolete: list[str] = []
    for asset in assets:
        name = str(asset.get("name") or "")
        if not name or name in keep or not name.endswith(".json.gz"):
            continue
        ts = parse_iso_epoch(str(asset.get("updatedAt") or asset.get("createdAt") or ""))
        if ts is None:
            continue
        if now_epoch - ts >= min_age_seconds:
            obsolete.append(name)
    return sorted(obsolete)


def main() -> int:
    parser = argparse.ArgumentParser(description="Delete obsolete fuel-price assets after manifest upload.")
    parser.add_argument("--manifest", required=True, type=Path)
    parser.add_argument("--previous-manifest", type=Path, default=None)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--tag", default="fuel-prices")
    parser.add_argument("--min-age-seconds", type=int, default=3600)
    args = parser.parse_args()

    active_files = read_manifest_files(args.manifest)
    previous_files = read_manifest_files(args.previous_manifest)
    raw_assets = subprocess.check_output(
        ["gh", "release", "view", args.tag, "-R", args.repo, "--json", "assets"],
        text=True,
    )
    assets = json.loads(raw_assets).get("assets") or []
    now_epoch = int(datetime.now(timezone.utc).timestamp())
    obsolete = select_obsolete_assets(
        assets,
        active_files,
        now_epoch,
        args.min_age_seconds,
        previous_files=previous_files,
    )
    for name in obsolete:
        subprocess.run(
            ["gh", "release", "delete-asset", args.tag, name, "-R", args.repo, "-y"],
            check=True,
        )
        print(f"pruned obsolete asset: {name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
