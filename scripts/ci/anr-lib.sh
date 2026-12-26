#!/usr/bin/env bash
# Shared ANR handling and log reporting for emulator checks and benchmarks: hides other apps'
# "isn't responding" dialogs so they cannot cover the app or eat taps/Back presses, reads this
# app's own ANR from Android's "ANR in <package>" log line, and prints the app's last log lines
# into the job log on a failure.

ANR_LIB_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# The system's "ANR in <package>" line in log file $1 (any of the app's processes), or nothing.
own_anr() {
    local logcat=$1 package=${2:-${pkg:?}}
    grep -m1 -E "ANR in ${package//./\\.}([^[:alnum:]_.]|$)" "$logcat" 2> /dev/null || true
}

# Android shows no "isn't responding" or "keeps stopping" dialog with this on: it closes an app that
# stopped responding instead, after logging "ANR in <process>". The emulator's launcher stalls now
# and then, its dialog then comes back every few seconds and holds the focus while it shows, so a
# Back or a tap meant for the app goes to the dialog. As scripts/ci/emulator.py's HIDE_ERROR_DIALOGS.
hide_error_dialogs() {
    adb shell settings put global hide_error_dialogs 1 > /dev/null 2>&1 || true
    echo "hide_error_dialogs: $(adb shell settings get global hide_error_dialogs 2>&1 || true)" >&2
}

# Prints the app's last log lines from log file $1 into a job log group.
print_app_log() {
    local logcat=$1 package=${2:-${pkg:?}}
    echo "::group::The app's last log lines"
    python3 -I "$ANR_LIB_DIR/app_log.py" "$logcat" "$package" || true
    echo "::endgroup::"
}

# Prepares the emulator before a benchmark or generator run starts the app.
prepare_benchmark_log() {
    hide_error_dialogs
    adb logcat -G 16M || true
    adb logcat -c || true
}

# Saves logcat to $1 after a benchmark run and fails if the run failed ($3 != 0) or if Android
# logged an ANR of $2, printing the ANR line and the app's last log lines.
finish_benchmark_log() {
    local logcat=$1 package=$2 status=$3 failure_msg=$4 anr
    : > "$logcat"
    if timeout 5 adb get-state > /dev/null 2>&1; then
        timeout 30 adb logcat -d > "$logcat" 2> /dev/null || true
    fi
    anr=$(own_anr "$logcat" "$package")
    if [ "$status" != 0 ] || [ -n "$anr" ]; then
        if [ "$status" != 0 ]; then
            echo "::error::$failure_msg"
        fi
        if [ -n "$anr" ]; then
            echo "::error::Pubky Maps had stopped responding (ANR) and Android closed it: $anr"
        fi
        print_app_log "$logcat" "$package"
        [ "$status" != 0 ] && return "$status"
        return 1
    fi
    return 0
}
