#!/usr/bin/env python3
"""Checks BuiltInSpecies Wikidata URLs in TypedPosts.kt against live Wikidata P225 (taxon name).

Usage:
  python3 -I scripts/place/check-species-wikidata.py
"""
from __future__ import annotations

import json
import pathlib
import re
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
TYPED_POSTS = ROOT / "shared/src/commonMain/kotlin/to/pubky/maps/write/TypedPosts.kt"
ROW_RE = re.compile(
    r'SpeciesOption\(\s*"([^"]+)"\s*,\s*"([^"]+)"\s*,\s*"(https://www\.wikidata\.org/wiki/(Q[1-9]\d*))"\s*\)'
)
USER_AGENT = "PubkyMaps-SpeciesCheck/1.0 (+https://github.com/gillohner/pubky-maps)"


def fetch_entity(qid: str) -> dict:
    url = f"https://www.wikidata.org/wiki/Special:EntityData/{qid}.json"
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = json.load(resp)
    return data["entities"][qid]


def taxon_names(entity: dict) -> list[str]:
    names: list[str] = []
    for claim in entity.get("claims", {}).get("P225", []):
        value = claim.get("mainsnak", {}).get("datavalue", {}).get("value")
        if isinstance(value, str):
            names.append(value)
    return names


def main() -> int:
    text = TYPED_POSTS.read_text(encoding="utf-8")
    rows = ROW_RE.findall(text)
    if not rows:
        print(f"ERROR: no BuiltInSpecies rows found in {TYPED_POSTS}", file=sys.stderr)
        return 1

    failed = False
    for sci, common, url, qid in rows:
        entity = fetch_entity(qid)
        label = entity.get("labels", {}).get("en", {}).get("value", "")
        p225 = taxon_names(entity)
        ok = sci in p225
        status = "OK" if ok else "MISMATCH"
        print(f"{status}: {qid} ({label}) | common={common} | expected P225={sci} | actual P225={p225} | {url}")
        if not ok:
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
