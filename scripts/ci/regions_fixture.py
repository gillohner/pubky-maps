#!/usr/bin/env python3
"""Makes the regions emulator test's server folder (scripts/ci/emulator-regions.sh).

The folder holds a list of regions (`regions.json`) signed with an Ed25519 key made for the run
(OpenSSL; its public half in `regions-key.pub`, which the debug build trusts from its files), and
the files it names: Liechtenstein's map (a Planetiler OpenMapTiles build of the pipeline), the
world map at zoom 0 to 6 and the regions' boundaries, each downloaded from the pipeline's releases
and checked against the SHA-256 pinned here. Switzerland is listed too, with a file that is not in
the folder, for the download chip on a view without a region. The files' addresses are
http://127.0.0.1:<port>/, the runner's server through `adb reverse`.

Usage: regions_fixture.py <folder> <port>
"""

import base64
import hashlib
import json
import subprocess
import sys
import urllib.request
from pathlib import Path

RELEASES = "https://github.com/gillohner/pubky-maps-regions/releases/download"
FILES = {
    "liechtenstein.openmaptiles.pmtiles": (
        f"{RELEASES}/2026-12-13-europe-openmaptiles-test/liechtenstein.openmaptiles.pmtiles",
        2386977,
        "949708e476b501cc3dc85235d5d818263a785ccb2293a52d999b9a6c69df0442",
    ),
    "world.osm-vector.pmtiles": (
        f"{RELEASES}/2026-12-13-europe/world.osm-vector.pmtiles",
        34132697,
        "528d1eaf5e4fc74d3f9595496a801e892f076d4ce7e8f624b44f1b9dd0f6d71e",
    ),
    "boundaries-europe.geojson.gz": (
        f"{RELEASES}/2026-12-13-europe/boundaries-europe.geojson.gz",
        562737,
        "2dbbe5b8c36a00bf966995278e0087a99c8bb54ed59a72b65e644957055a9565",
    ),
}


def fetch(url: str, size: int, sha256: str, target: Path) -> None:
    if not (target.exists() and hashlib.sha256(target.read_bytes()).hexdigest() == sha256):
        request = urllib.request.Request(url, headers={"User-Agent": "PubkyMaps-ci"})
        with urllib.request.urlopen(request, timeout=300) as answer:
            target.write_bytes(answer.read())
    data = target.read_bytes()
    if len(data) != size or hashlib.sha256(data).hexdigest() != sha256:
        sys.exit(f"regions_fixture: {url} is not the pinned file")


def openssl(*args: str) -> bytes:
    return subprocess.run(["openssl", *args], check=True, capture_output=True).stdout


def main() -> None:
    folder, port = Path(sys.argv[1]), int(sys.argv[2])
    folder.mkdir(parents=True, exist_ok=True)
    for name, (url, size, sha) in FILES.items():
        fetch(url, size, sha, folder / name)
    base = f"http://127.0.0.1:{port}/"

    def file(name: str) -> dict:
        _, size, sha = FILES[name]
        return {"url": base + name, "size": size, "sha256": sha}

    manifest = {
        "format": 1,
        "type": "pubky-maps-regions",
        "built": "2026-12-13T21:40:00Z",
        "sources": {"tiles": {"schema": "openmaptiles@3.16.0", "tool": "planetiler@0.11.2"}, "boundaries": {"release": "2026-12-13"}},
        "boundaries": file("boundaries-europe.geojson.gz"),
        "world": {
            "maxzoom": 6,
            "sources": {"tiles": {"schema": "shortbread@1.1", "data": "2026-10-19T00:00:04Z"}},
            "files": {"tiles": file("world.osm-vector.pmtiles")},
        },
        "regions": [
            {"id": "europe", "name": "Europe", "parent": None, "bbox": [-32.683233, 29.635548, 46.75348, 81.47299]},
            {
                "id": "liechtenstein",
                "name": "Liechtenstein",
                "parent": "europe",
                "bbox": [9.471078, 47.04774, 9.636217, 47.27128],
                "data": "2026-12-12T21:21:21Z",
                "files": {"tiles": file("liechtenstein.openmaptiles.pmtiles")},
            },
            {
                "id": "switzerland",
                "name": "Switzerland",
                "parent": "europe",
                "bbox": [5.9544, 45.8164, 10.4958, 47.8113],
                "files": {"tiles": {"url": base + "switzerland.openmaptiles.pmtiles", "size": 348605906, "sha256": "0" * 64}},
            },
        ],
    }
    text = json.dumps(manifest, separators=(",", ":"))
    key = folder.parent / "regions-key.pem"
    openssl("genpkey", "-algorithm", "ed25519", "-out", str(key))
    message = folder.parent / "manifest.txt"
    message.write_text(text)
    signature = openssl("pkeyutl", "-sign", "-rawin", "-inkey", str(key), "-in", str(message))
    public = openssl("pkey", "-in", str(key), "-pubout", "-outform", "DER")[-32:]
    (folder / "regions.json").write_text(json.dumps({"manifest": text, "signature": base64.b64encode(signature).decode()}))
    (folder.parent / "regions-key.pub").write_text(base64.b64encode(public).decode())
    key.unlink()
    print(f"regions_fixture: {len(FILES)} files and a list signed with a key made for this run in {folder}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main()
