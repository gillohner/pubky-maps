#!/usr/bin/env bash
# Waits until the default map tile hosts resolve on the running emulator and keep resolving, runs a
# Gradle benchmark or Baseline Profile generator command with other apps' error dialogs hidden, and
# reports a failure or an ANR of the app with its last log lines.
# Usage: benchmark-run.sh <out dir> <failure message> <command...>
set -euo pipefail

if [ "$#" -lt 3 ]; then
    echo "Usage: $0 <out dir> <failure message> <command...>" >&2
    exit 2
fi

out=$1
failure_msg=$2
shift 2
pkg=to.pubky.maps
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=anr-lib.sh
source "$here/anr-lib.sh"

mkdir -p "$out"

if ! python3 -I "$here/tile_hosts_wait.py" --env-prefix BENCHMARK_DNS; then
    if timeout 5 adb get-state > /dev/null 2>&1; then
        timeout 30 adb logcat -d > "$out/logcat.txt" 2> /dev/null || true
    fi
    exit 1
fi
prepare_benchmark_log
status=0
"$@" || status=$?
finish_benchmark_log "$out/logcat.txt" "$pkg" "$status" "$failure_msg"
