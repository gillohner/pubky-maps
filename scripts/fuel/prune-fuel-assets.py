#!/usr/bin/env python3
"""Prunes obsolete fuel-price release assets after fuel-manifest.json has been uploaded.

Keeps every file referenced by the current or previous manifest plus fuel-manifest.json itself,
and deletes older country bundles only after they have aged past the phone manifest cache lifetime.
Pruning runs after every price file is published, so a failed or unreadable list or a failed delete
is only a warning (so is an answer that is not an object or whose `assets` is missing or not a list, even an
empty `{}`; a listed entry that is not an object is skipped with a warning): the files it leaves are kept by
no manifest and the next scheduled run takes them again. A file that is still there a day after it
could first be deleted fails the run, so a delete that never works is seen.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import subprocess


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
    parser.add_argument("--fail-after-seconds", type=int, default=86400)
    args = parser.parse_args()

    active_files = read_manifest_files(args.manifest)
    previous_files = read_manifest_files(args.previous_manifest)
    try:
        raw_assets = subprocess.check_output(
            ["gh", "release", "view", args.tag, "-R", args.repo, "--json", "assets"],
            text=True,
        )
        answer = json.loads(raw_assets)
        # An empty release lists `[]`; a falsy `assets` that is not a list (`{}`, `0`, `false`, null) or no
        # `assets` at all is an answer whose shape changed, so it is not read as "no files".
        if not isinstance(answer, dict) or "assets" not in answer:
            raise ValueError(f"the answer is a {type(answer).__name__} without assets")
        listed = answer["assets"]
        if not isinstance(listed, list):
            raise ValueError(f"assets is a {type(listed).__name__}, not a list")
    except (subprocess.CalledProcessError, ValueError) as e:
        print(f"::warning::could not list the {args.tag} release's files, nothing pruned this run: {e}")
        return 0
    # An entry that is not an object names no file: skip it with a warning instead of crashing after every
    # price is published.
    assets = [asset for asset in listed if isinstance(asset, dict)]
    if len(assets) < len(listed):
        print(f"::warning::skipped {len(listed) - len(assets)} listed {args.tag} release entries that are not objects")
    now_epoch = int(datetime.now(timezone.utc).timestamp())
    obsolete = select_obsolete_assets(
        assets,
        active_files,
        now_epoch,
        args.min_age_seconds,
        previous_files=previous_files,
    )
    ages = {
        str(asset.get("name")): now_epoch - ts
        for asset in assets
        if (ts := parse_iso_epoch(str(asset.get("updatedAt") or asset.get("createdAt") or ""))) is not None
    }
    overdue: list[str] = []
    for name in obsolete:
        result = subprocess.run(["gh", "release", "delete-asset", args.tag, name, "-R", args.repo, "-y"])
        if result.returncode == 0:
            print(f"pruned obsolete asset: {name}")
        elif ages.get(name, 0) >= args.min_age_seconds + args.fail_after_seconds:
            overdue.append(name)
        else:
            print(f"::warning::could not delete {name} (exit {result.returncode}); the next run tries again")
    if overdue:
        print(f"::error::could not delete files due for a day: {', '.join(overdue)}")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
