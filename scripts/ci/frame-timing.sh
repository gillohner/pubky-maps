#!/usr/bin/env bash
# Frame timing on a running emulator: runs FrameTimingBenchmark (:baselineprofile) on the shrunk
# benchmarkRelease build and prints each path's P50, P90, P99 and longest frame into the job summary
# (scripts/ci/frame_timing.py), failing when a path is over its gate
# (scripts/ci/frame-timing-baseline.json) or when an expected path gave no result.
# With --part baselined or --part reported, runs only that part of FrameTimingBenchmark (the six
# baselined paths must stay together on one runner so runner_factor reads the other baselined paths'
# median P50). Without --part (or with --part all), runs every path locally.
# The app's servers are the emulator tests' fixture servers on the runner, reached through adb
# reverse, so the benchmark asks no public server: the offline test's tiny map styles, the search
# test's Photon and Pinakes and the place test's Pinakes, Nexus and Valhalla; the region list, and the
# notices path's Pinakes, point at a port nothing listens on (18495). The emulator's GPS moves along the fixture route the whole time
# (scripts/ci/frame_timing_gps.py), for the routePlan path. The benchmark itself prepares each start
# (the settings, the map view, location access).
# Build both APKs and download the libraries before the emulator starts; the test run is offline:
#   ./gradlew downloadDependencies :androidApp:assembleDirectBenchmarkRelease :baselineprofile:assembleDirectBenchmarkRelease
# Usage: frame-timing.sh <out dir> [--part <all|baselined|reported>]
set -euo pipefail

usage() {
    echo "Usage: $0 <out dir> [--part <all|baselined|reported>]" >&2
    exit 2
}

if [ "$#" -lt 1 ]; then
    usage
fi

out=$1
shift

part=all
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
        *)
            usage
            ;;
    esac
done

baselined_paths=(mapPan notices placeSheet routePlan searchOpen settingsLists)
reported_paths=(layersPanel satellitePanLucerne streetView streetViewDrag)

case "$part" in
    all)
        selected_paths=("${baselined_paths[@]}" "${reported_paths[@]}")
        test_class=to.pubky.maps.baselineprofile.FrameTimingBenchmark
        ;;
    baselined)
        selected_paths=("${baselined_paths[@]}")
        ;;
    reported)
        selected_paths=("${reported_paths[@]}")
        ;;
    *)
        usage
        ;;
esac

if [ "$part" != all ]; then
    test_class=
    for path in "${selected_paths[@]}"; do
        test_class="${test_class:+$test_class,}to.pubky.maps.baselineprofile.FrameTimingBenchmark#$path"
    done
fi

expect_csv=
for path in "${selected_paths[@]}"; do
    expect_csv="${expect_csv:+$expect_csv,}$path"
done

pkg=to.pubky.maps
map_port=18493
search_port=18490
place_port=18492
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
fixtures="$root/shared/src/commonTest/fixtures"
# shellcheck source=anr-lib.sh
source "$here/anr-lib.sh"
mkdir -p "$out"

pids=()
python3 -I "$here/offline_fixture_server.py" "$map_port" "$out/map-requests.jsonl" &
pids+=($!)
python3 -I "$here/search_fixture_server.py" "$search_port" "$fixtures/search" "$out/search-requests.jsonl" &
pids+=($!)
python3 -I "$here/place_fixture_server.py" "$place_port" "$fixtures/place" "$out/place-requests.jsonl" &
pids+=($!)
trap 'kill "${pids[@]}" 2> /dev/null || true' EXIT
for url in "$map_port/light.json" "$search_port/api?q=x" "$place_port/v1/search?q=x"; do
    for try in $(seq 1 20); do
        curl -fsS "http://127.0.0.1:$url" > /dev/null 2>&1 && break
        if [ "$try" = 20 ]; then
            echo "::error::the fixture server for 127.0.0.1:$url did not start"
            exit 1
        fi
        sleep 0.5
    done
done
for port in "$map_port" "$search_port" "$place_port"; do
    adb reverse "tcp:$port" "tcp:$port"
done
python3 -I "$here/frame_timing_gps.py" "$fixtures/search/hauptbahnhof-kunsthaus.valhalla.json" &
pids+=($!)
prepare_benchmark_log

status=0
# Only FrameTimingBenchmark: StartupBenchmark, in the same module, runs in baseline-profile.yml.
# Offline: the job's build step downloaded every library the run resolves (downloadDependencies;
# of the tested app only its graph, as the run takes only the APK from it).
(cd "$root" && ./gradlew --offline :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=$test_class") || status=$?
# The result file of the run, and on a failure or ANR the app's last log lines in the job log.
result=$(find "$root/baselineprofile/build/outputs" -name '*benchmarkData.json' 2> /dev/null | head -n 1 || true)
if [ -n "$result" ]; then cp "$result" "$out/benchmarkData.json"; fi
finish_benchmark_log "$out/logcat.txt" "$pkg" "$status" \
    "the frame timing benchmark failed (a path did not run to its end); see the test report in the artifact"
if [ -z "$result" ]; then
    echo "::error::the benchmark wrote no result file (benchmarkData.json)"
    exit 1
fi
status=0
python3 -I "$here/frame_timing.py" "$out/benchmarkData.json" "$here/frame-timing-baseline.json" --expect "$expect_csv" --map-stats "$out/logcat.txt" > "$out/frame-timing.md" || status=$?
cat "$out/frame-timing.md"
grep -v '^::' "$out/frame-timing.md" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" || true
exit "$status"
