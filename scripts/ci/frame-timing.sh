#!/usr/bin/env bash
# Frame timing on a running emulator: runs FrameTimingBenchmark (:baselineprofile) on the shrunk
# benchmarkRelease build and prints each path's P50, P90, P99 and longest frame into the job summary
# (scripts/ci/frame_timing.py), failing when a path is over its gate
# (scripts/ci/frame-timing-baseline.json).
# The app's servers are the emulator tests' fixture servers on the runner, reached through adb
# reverse, so the benchmark asks no public server: the offline test's tiny map styles, the search
# test's Photon and Pinakes and the place test's Pinakes, Nexus and Valhalla; the region list, and the
# notices path's Pinakes, point at a port nothing listens on (18495). The emulator's GPS moves along the fixture route the whole time
# (scripts/ci/frame_timing_gps.py), for the routePlan path. The benchmark itself prepares each start
# (the settings, the map view, location access).
# Build both APKs and download the libraries before the emulator starts; the test run is offline:
#   ./gradlew downloadDependencies :androidApp:assembleDirectBenchmarkRelease :baselineprofile:assembleDirectBenchmarkRelease
# Usage: frame-timing.sh <out dir>
set -euo pipefail

out=$1
pkg=to.pubky.maps
map_port=18493
search_port=18490
place_port=18492
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
fixtures="$root/shared/src/commonTest/fixtures"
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
adb logcat -G 16M || true
adb logcat -c || true

status=0
# Only FrameTimingBenchmark: StartupBenchmark, in the same module, runs in baseline-profile.yml.
# Offline: the job's build step downloaded every library the run resolves (downloadDependencies;
# of the tested app only its graph, as the run takes only the APK from it).
(cd "$root" && ./gradlew --offline :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=to.pubky.maps.baselineprofile.FrameTimingBenchmark) || status=$?
adb logcat -d > "$out/logcat.txt" 2> /dev/null || true
# The result file of the run, and on a failure the app's last log lines in the job log.
result=$(find "$root/baselineprofile/build/outputs" -name '*benchmarkData.json' 2> /dev/null | head -n 1 || true)
if [ -n "$result" ]; then cp "$result" "$out/benchmarkData.json"; fi
if [ "$status" != 0 ]; then
    echo "::error::the frame timing benchmark failed (a path did not run to its end); see the test report in the artifact"
    echo "::group::The app's last log lines"
    python3 -I "$here/app_log.py" "$out/logcat.txt" "$pkg" || true
    echo "::endgroup::"
    exit "$status"
fi
if [ -z "$result" ]; then
    echo "::error::the benchmark wrote no result file (benchmarkData.json)"
    exit 1
fi
status=0
python3 -I "$here/frame_timing.py" "$out/benchmarkData.json" "$here/frame-timing-baseline.json" > "$out/frame-timing.md" || status=$?
cat "$out/frame-timing.md"
grep -v '^::' "$out/frame-timing.md" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" || true
exit "$status"
