#!/usr/bin/env bash
# Runs the emulator smoke suite (or one CI matrix part of it) on a running emulator: smoke test,
# sign-in probe, links, search, place, Pubky places and offline maps. With
# --boot-again-without-network and $GITHUB_OUTPUT set, if tile_hosts_wait.py or emulator-smoke.sh
# wrote network=missing (the boot got no DNS), stops 0 before running the part's remaining scripts
# so the workflow can run that part once more on a new boot.
# Usage: emulator-suite.sh <apk> <smoke out dir> [--part <all|smoke-offline|search-place|sign-in-pois>] [--boot-again-without-network]
set -euo pipefail

usage() {
    echo "Usage: $0 <apk> <smoke out dir> [--part <all|smoke-offline|search-place|sign-in-pois>] [--boot-again-without-network]" >&2
    exit 2
}

if [ "$#" -lt 2 ]; then
    usage
fi

apk=$1
smoke_out=$2
shift 2

part=all
boot_again=
while [ "$#" -gt 0 ]; do
    case "$1" in
        --part)
            [ "$#" -ge 2 ] || usage
            part=$2
            shift 2
            ;;
        --part=*)
            part=${1#--part=}
            shift
            ;;
        --boot-again-without-network)
            boot_again=--boot-again-without-network
            shift
            ;;
        *)
            usage
            ;;
    esac
done

case "$part" in
    all|smoke-offline|search-place|sign-in-pois) ;;
    *) usage ;;
esac

here=$(cd "$(dirname "$0")" && pwd)
suite_out=$(dirname "$smoke_out")

run_smoke_script() {
    if [ -n "$boot_again" ]; then
        local before_missing=0 after_missing=0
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
}

wait_for_network_or_exit() {
    local wait_args=(--env-prefix SMOKE_DNS --boot-again-note "the suite part runs once more on a new boot")
    if [ -n "$boot_again" ]; then
        wait_args+=("$boot_again")
    fi
    local wait_status=0
    python3 -I "$here/tile_hosts_wait.py" "${wait_args[@]}" || wait_status=$?
    if [ "$wait_status" != 0 ]; then
        mkdir -p "$suite_out"
        if timeout 5 adb get-state > /dev/null 2>&1; then
            timeout 30 adb logcat -d > "$suite_out/$(basename "$smoke_out")-dns-logcat.txt" 2> /dev/null || true
        fi
        if [ "$wait_status" = 3 ]; then
            exit 0
        fi
        exit "$wait_status"
    fi
}

case "$part" in
    all)
        run_smoke_script
        python3 -I "$here/sign-in-probe.py" "$apk" "$suite_out/sign-in"
        bash "$here/emulator-links.sh" "$suite_out/links"
        bash "$here/emulator-search.sh" "$apk" "$suite_out/search"
        bash "$here/emulator-place.sh" "$apk" "$suite_out/place"
        bash "$here/emulator-pubky-pois.sh" "$apk" "$suite_out/pubky-pois"
        bash "$here/emulator-offline.sh" "$apk" "$suite_out/offline"
        ;;
    smoke-offline)
        run_smoke_script
        bash "$here/emulator-offline.sh" "$apk" "$suite_out/offline"
        ;;
    search-place)
        wait_for_network_or_exit
        bash "$here/emulator-search.sh" "$apk" "$suite_out/search"
        bash "$here/emulator-place.sh" "$apk" "$suite_out/place"
        ;;
    sign-in-pois)
        wait_for_network_or_exit
        python3 -I "$here/sign-in-probe.py" "$apk" "$suite_out/sign-in"
        bash "$here/emulator-links.sh" "$suite_out/links"
        bash "$here/emulator-pubky-pois.sh" "$apk" "$suite_out/pubky-pois"
        ;;
esac
