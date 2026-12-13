#!/usr/bin/env python3
"""Moves the emulator's GPS along the start of the fixture route (Zürich HB towards the Kunsthaus,
shared/src/commonTest/fixtures/search/hauptbahnhof-kunsthaus.valhalla.json), one fix a second, there
and back again until it is stopped: the frame timing benchmark's routePlan path asks for directions
from the fix and then follows the route (scripts/ci/frame-timing.sh). A fix reaches only listeners
already registered, so it is sent over and over, as the place test does.

Usage: frame_timing_gps.py <valhalla route json>
"""
import json
import subprocess
import sys
import time

# The first 600 m of the route, at about 55 km/h: the guidance moves on and the fix stays on the route.
POINTS = 40


def decode(shape: str, precision: float = 1e6) -> list[tuple[float, float]]:
    """Valhalla's encoded polyline (6 decimals) as (lat, lon) points."""
    points, index, lat, lon = [], 0, 0, 0
    while index < len(shape):
        for is_lon in (False, True):
            shift = result = 0
            while True:
                byte = ord(shape[index]) - 63
                index += 1
                result |= (byte & 0x1F) << shift
                shift += 5
                if byte < 0x20:
                    break
            delta = ~(result >> 1) if result & 1 else result >> 1
            if is_lon:
                lon += delta
            else:
                lat += delta
        points.append((lat / precision, lon / precision))
    return points


def main(argv: list[str]) -> int:
    with open(argv[1], encoding="utf-8") as f:
        shape = json.load(f)["trip"]["legs"][0]["shape"]
    points = decode(shape)[:POINTS]
    there_and_back = points + points[::-1]
    while True:
        for lat, lon in there_and_back:
            subprocess.run(["adb", "emu", "geo", "fix", f"{lon:.6f}", f"{lat:.6f}"], capture_output=True, check=False)
            time.sleep(1)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
