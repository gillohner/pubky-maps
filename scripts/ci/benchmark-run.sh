#!/usr/bin/env bash
# Runs a Gradle benchmark or Baseline Profile generator command on a running emulator with other
# apps' error dialogs hidden, and reports a failure or an ANR of the app with its last log lines.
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
prepare_benchmark_log
status=0
"$@" || status=$?
finish_benchmark_log "$out/logcat.txt" "$pkg" "$status" "$failure_msg"
