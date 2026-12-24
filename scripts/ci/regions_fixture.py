#!/usr/bin/env python3
"""Makes the regions emulator test's server folder (scripts/ci/emulator-regions.sh).

The folder holds a list of regions (`regions.json`) signed with an Ed25519 key made for the run
(OpenSSL; its public half in `regions-key.pub`, which the debug build trusts from its files), and
the files it names: Liechtenstein's map (a Planetiler OpenMapTiles build of the pipeline) and its
search file, the world map at zoom 0 to 6 and the regions' boundaries, each downloaded from the
pipeline's releases and checked against the SHA-256 pinned here. Switzerland is listed too, with a
file that is not in the folder, for the download chip on a view without a region. The files'
addresses are http://127.0.0.1:<port>/, the runner's server through `adb reverse`.

Beside the folder it puts Switzerland's search file (`switzerland.search.db`, pinned as the others)
and `switzerland-pack.json`, the region as the app keeps one on the phone: the test copies both
into the app to time searches in a country's worth of places, without downloading its map.

Usage: regions_fixture.py <folder> <port>
"""

import base64
import hashlib
import http.client
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

RELEASES = "https://github.com/gillohner/pubky-maps-regions/releases/download"
# The pipeline's test build whose search files the test reads.
SEARCH_BUILD = "2026-12-15-europe-test"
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
    "liechtenstein.search.db": (
        f"{RELEASES}/{SEARCH_BUILD}/liechtenstein.search.db",
        802816,
        "9f6695c7465f88d2656fc377901d52bc14c8a054bd2efe12e2e48fb4a0ad8751",
    ),
}
# Not served: copied into the app by the test, for the search times.
SWITZERLAND_SEARCH = (
    f"{RELEASES}/{SEARCH_BUILD}/switzerland.search.db",
    136400896,
    "8f349685ed660ac739aa895621547e396af10127d2c53125918f02868faad77c",
)


TIMEOUT = 30
RETRIES = 3
PAUSE_SECONDS = 5


def digest(path: Path) -> str:
    sha = hashlib.sha256()
    with path.open("rb") as file:
        for block in iter(lambda: file.read(1 << 20), b""):
            sha.update(block)
    return sha.hexdigest()


def fetch(
    url: str,
    size: int,
    sha256: str,
    target: Path,
    *,
    timeout: float = TIMEOUT,
    pause: float = PAUSE_SECONDS,
    retries: int = RETRIES,
) -> None:
    """Downloads `url` to `target` via a temporary file, retrying connection failures, 429 and 5xx."""
    if target.exists() and target.stat().st_size == size and digest(target) == sha256:
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{target.name}.", dir=target.parent)
    os.close(fd)
    tmp = Path(tmp_name)
    try:
        for attempt in range(retries + 1):
            try:
                request = urllib.request.Request(url, headers={"User-Agent": "PubkyMaps-ci"})
                with urllib.request.urlopen(request, timeout=timeout) as answer, tmp.open("wb") as out:
                    shutil.copyfileobj(answer, out)
                    if not getattr(answer, "chunked", False) and answer.length:
                        raise http.client.IncompleteRead(b"", answer.length)
                break
            except urllib.error.HTTPError as error:
                code = error.code
                error.close()
                if (code != 429 and code < 500) or attempt == retries:
                    sys.exit(f"regions_fixture: could not download {url}: {error}")
                why = str(error)
            except (OSError, http.client.HTTPException) as error:
                if attempt == retries:
                    sys.exit(f"regions_fixture: could not download {url}: {error}")
                why = str(error)
            wait = pause * (attempt + 1)
            print(
                f"regions_fixture: {url} failed ({why}; try {attempt + 1} of {retries + 1}); retrying in {wait} s",
                file=sys.stderr,
            )
            time.sleep(wait)
        if tmp.stat().st_size != size or digest(tmp) != sha256:
            sys.exit(f"regions_fixture: {url} is not the pinned file")
        tmp.replace(target)
    finally:
        tmp.unlink(missing_ok=True)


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
        "sources": {
            "tiles": {"schema": "openmaptiles@3.16.0", "tool": "planetiler@0.11.2"},
            "search": {"schema": "pubky-maps-search@1", "tool": "pyosmium@4.4.0"},
            "boundaries": {"release": "2026-12-13"},
        },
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
                "files": {"tiles": file("liechtenstein.openmaptiles.pmtiles"), "search": file("liechtenstein.search.db")},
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

    url, size, sha = SWITZERLAND_SEARCH
    fetch(url, size, sha, folder.parent / "switzerland.search.db")
    # As the app writes a region into its regions.json (RegionPack): only the search file, no map.
    pack = {
        "id": "switzerland",
        "name": "Switzerland",
        "ancestors": ["Europe"],
        "west": 5.9544,
        "south": 45.8164,
        "east": 10.4958,
        "north": 47.8113,
        "files": [{"kind": "search", "name": "switzerland.search.db", "url": url, "size": size, "sha256": sha}],
        "built": 1797196859000,  # 2026-12-13T21:20:59Z, the time of the file's data
        "mapData": 1797196859000,
    }
    (folder.parent / "switzerland-pack.json").write_text(json.dumps(pack))
    print(f"regions_fixture: {len(FILES)} files and a list signed with a key made for this run in {folder}, "
          f"and Switzerland's search file ({size / 1e6:.0f} MB) beside it")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main()
