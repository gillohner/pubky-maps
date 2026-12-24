#!/usr/bin/env bash
# Runs the emulator smoke suite in order on a running emulator: smoke test, sign-in probe, links,
# search, place, Pubky places and offline maps. With --boot-again-without-network and $GITHUB_OUTPUT
# set, if emulator-smoke.sh wrote network=missing (the boot got no DNS), stops 0 before the rest of
# the suite so the workflow can run the suite once more on a new boot.
# Usage: emulator-suite.sh <apk> <smoke out dir> [--boot-again-without-network]
set -euo pipefail

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ] || { [ "$#" -eq 3 ] && [ "$3" != "--boot-again-without-network" ]; }; then
    echo "Usage: $0 <apk> <smoke out dir> [--boot-again-without-network]" >&2
    exit 2
fi

apk=$1
smoke_out=$2
boot_again=${3:-}
here=$(cd "$(dirname "$0")" && pwd)
suite_out=$(dirname "$smoke_out")

if [ -n "$boot_again" ]; then
    before_missing=0
    if [ -n "${GITHUB_OUTPUT:-}" ] && [ -f "$GITHUB_OUTPUT" ]; then
        before_missing=$(grep -cx 'network=missing' "$GITHUB_OUTPUT" || true)
    fi
    bash "$here/emulator-smoke.sh" "$apk" "$smoke_out" "$boot_again"
    if [ -n "${GITHUB_OUTPUT:-}" ] && [ -f "$GITHUB_OUTPUT" ]; then
        after_missing=$(grep -cx 'network=missing' "$GITHUB_OUTPUT" || true)
        if ((after_missing > before_missing)); then
            exit 0
        fi
    fi
else
    bash "$here/emulator-smoke.sh" "$apk" "$smoke_out"
fi

python3 -I "$here/sign-in-probe.py" "$apk" "$suite_out/sign-in"
bash "$here/emulator-links.sh" "$suite_out/links"
bash "$here/emulator-search.sh" "$apk" "$suite_out/search"
bash "$here/emulator-place.sh" "$apk" "$suite_out/place"
bash "$here/emulator-pubky-pois.sh" "$apk" "$suite_out/pubky-pois"
bash "$here/emulator-offline.sh" "$apk" "$suite_out/offline"
