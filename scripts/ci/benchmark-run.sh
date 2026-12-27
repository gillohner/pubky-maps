#!/usr/bin/env bash
# Waits until the default map tile hosts resolve on the running emulator and keep resolving, runs a
# Gradle benchmark or Baseline Profile generator command with other apps' error dialogs hidden, and
# reports a failure or an ANR of the app with its last log lines. With
# --boot-again-without-network and $GITHUB_OUTPUT set, a boot whose phone has no DNS saves
# logcat.txt, writes network=missing, and exits 0 without running the command so the workflow runs
# once more on a new boot.
# Usage: benchmark-run.sh [--boot-again-without-network] <out dir> <failure message> <command...>
set -euo pipefail

usage() {
    echo "Usage: $0 [--boot-again-without-network] <out dir> <failure message> <command...>" >&2
    exit 2
}

boot_again=
while [ "$#" -gt 0 ]; do
    case "$1" in
        --boot-again-without-network)
            boot_again=--boot-again-without-network
            shift
            ;;
        -*)
            usage
            ;;
        *)
            break
            ;;
    esac
done

if [ "$#" -lt 3 ]; then
    usage
fi

out=$1
failure_msg=$2
shift 2
pkg=to.pubky.maps
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=anr-lib.sh
source "$here/anr-lib.sh"

mkdir -p "$out"

wait_args=(--env-prefix BENCHMARK_DNS --boot-again-note "the run runs once more on a new boot")
if [ -n "$boot_again" ]; then
    wait_args+=("$boot_again")
fi
wait_status=0
python3 -I "$here/tile_hosts_wait.py" "${wait_args[@]}" || wait_status=$?
if [ "$wait_status" != 0 ]; then
    if timeout 5 adb get-state > /dev/null 2>&1; then
        timeout 30 adb logcat -d > "$out/logcat.txt" 2> /dev/null || true
    fi
    if [ "$wait_status" = 3 ]; then
        exit 0
    fi
    exit 1
fi
prepare_benchmark_log
status=0
"$@" || status=$?
finish_benchmark_log "$out/logcat.txt" "$pkg" "$status" "$failure_msg"
