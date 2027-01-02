# Development

How to build, run and test Pubky Maps, what CI checks, and how releases and the update feed work.
The binding rules (gates, screenshots, server lists, secrets) are in [AGENTS.md](../AGENTS.md).

## Requirements

- JDK 17 or newer to run Gradle.
- The Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`).
- Rust (stable, via rustup).

Gradle downloads a Java 21 toolchain for the unit tests if none is installed (Robolectric needs it
for Android 15 and later).

Building an APK also needs:

- the Android NDK (`ANDROID_NDK_HOME`, r27 or newer);
- `cargo install cargo-ndk`;
- `rustup target add aarch64-linux-android x86_64-linux-android`.

Set `CARGO_TARGET_DIR` to share one cargo build directory between checkouts.

## Build

```sh
./gradlew check                        # unit tests, screenshot tests, Android lint, ktlint
./gradlew verifyRoborazziDirectDebug   # compare the screens with the reference screenshots
./gradlew recordRoborazziDirectDebug   # write new reference screenshots after a UI change
./gradlew assembleDirectDebug          # androidApp/build/outputs/apk/direct/debug/androidApp-direct-debug.apk
./gradlew ktlintFormat                 # fix formatting
```

For the Rust core alone (`cargo test`, bindings, Android libraries), see
[core/README.md](../core/README.md#build-and-test).

### Flavours

| Flavour | What it is | Updater |
| --- | --- | --- |
| `direct` | The APK published on GitHub | In-app updater |
| `store` | The bundle for app stores, which update the app themselves | No updater, no `REQUEST_INSTALL_PACKAGES` |

Release builds are shrunk with R8 and signed outside Gradle.

### Baseline Profile

The release builds ship a Baseline Profile and a startup profile of the app's start, committed in
`androidApp/src/directRelease/generated/baselineProfiles/` (`baseline-prof.txt`, `startup-prof.txt`).
Android compiles the classes and methods they list ahead of time instead of running them interpreted:
an app store that uses the profile compiles them at install, and on a phone that got the APK from
GitHub, ProfileInstaller hands the profile to Android at the first start, which compiles it in its
next background optimisation. R8 puts the startup classes first in the dex files, which helps every
start. The store bundle reads the same files.

`:baselineprofile` (`BaselineProfileGenerator`) writes them: it starts the release app (not shrunk,
`nonMinifiedRelease`) cold until the map has drawn its first whole view, which makes the startup
profile, and then also opens You → Settings and goes back, and opens search (the bar growing into the
search page with its grid) and goes back, which the Baseline Profile adds, each several times over. It needs a running emulator or phone, so a build never generates them. To
renew them after a change to what the start runs, run the `baseline-profile` workflow by hand on a
branch, download its `baseline-profile` artifact and commit the two files there. With a device
connected, `./gradlew :androidApp:generateDirectReleaseBaselineProfile` does the same locally.

`./gradlew check` fails when the Baseline Profile or the startup profile of the direct or the store
release build has no rule for `MainActivity` (`checkReleaseProfiles`): the libraries' rules alone
would still make a profile. It also compiles the generator and both benchmarks; the
generator finds the map by "Show my location", You by its button, Settings by its gear and "What is stored online",
and search by its bar ("Search") and the grid's first tile ("Restaurants"), so renaming those needs
it changed too, and a change to what the start runs needs the profile renewed.
Only the `direct` task generates: `generateStoreReleaseBaselineProfile` and `generateBaselineProfile`
fail, as the generator has no store variant.

The same workflow measures what a cold start takes on the API 35 emulator (`StartupBenchmark`, its
`measure` job): ten cold starts of the shrunk release app (`benchmarkRelease`, signed with the debug
key) without a compiled profile, as the first starts after an install from GitHub, and ten with the
Baseline Profile compiled, each until the map has drawn its first whole view. Its job summary gives
the median time to the first frame and to the map drawn, the fastest and slowest start, what the
profile saves and how many of the ten starts were read from their traces
(`scripts/ci/startup_benchmark.py`); the results are the `startup-benchmark` artifact, each job's
`logcat.txt` in its reports artifact (`generate-reports` on failure, `measure-reports` always), and
any failure or Pubky Maps ANR prints the app's last log lines into the job log. Before starting either run, `scripts/ci/benchmark-run.sh` waits up to 120 s (via
`scripts/ci/tile_hosts_wait.py`) for `tiles.openfreemap.org` and `tiles.versatiles.org` to keep
resolving on the phone for 10 s. With `--boot-again-without-network` (passed in
`baseline-profile.yml`), a first boot without network saves `logcat.txt`, writes `network=missing`,
and ends 0 without running the command so the job runs once more on a new boot (which runs without
the flag and fails naming the missing network and the Wi-Fi state if DNS still fails;
`scripts/ci/benchmark-run-check.py`), keeping both boots' logs under `/tmp/baseline-profile/` in the
reports artifact. The job fails when Macrobenchmark left a start out (its trace
holds no fully drawn), after writing the summary. Each start is traced in `StartupTraceConfig.kt`:
Macrobenchmark's own config without its `track_event` source, which app processes serve.
The emulator draws with a software GPU and the tiles come over the network, so these are slower than
a phone and only comparable with each other; nothing fails on a slow start (the emulator smoke test
holds the start-time budget). The profile run fails when the APK ships no Baseline Profile. The trace
ends the fully drawn time with the window's next frame after the app's report, so the app asks for
one (`MapDrawnReport.kt`); the map itself draws on its own thread. With a device or an emulator
connected, `./gradlew :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest
-Pandroid.testInstrumentationRunnerArguments.class=to.pubky.maps.baselineprofile.StartupBenchmark`
runs it locally; the module tells Macrobenchmark to accept an emulator. The workflow runs only this
class: the frame timing benchmark in the same module needs the fixture servers of
[Frame timing in CI](#frame-timing-in-ci).

### Compiler warnings

A Kotlin compiler warning in non-test code (a deprecated call, a check that is always true) fails
the build, including the generated SQLDelight code and core bindings. Warnings in test code do not
(`build.gradle.kts`). On Linux this covers the Android code; the iOS compiles have the same rule but
run only on macOS.

Test code opts in to kotlinx-coroutines' experimental API in every file (`build.gradle.kts`): the
test clock (`runCurrent`, `advanceUntilIdle`, `StandardTestDispatcher`) is marked experimental, so a
test needs no `@OptIn(ExperimentalCoroutinesApi::class)` of its own.

The iOS targets compile only on macOS; on Linux Gradle skips them.

## Run

Install the debug APK on a phone or emulator (Android 8.0, API 26, or newer):

```sh
./gradlew installDirectDebug
```

Every CI run also uploads the debug APK as an artifact (`pubky-maps-debug-apk`).

## Tests

| Kind | Where | What it covers |
| --- | --- | --- |
| JVM unit tests | `shared/src/commonTest` | Logic |
| Host tests | `shared/src/androidHostTest` | Android-side code and real calls into the Rust core (they load a build of the core for this machine) |
| Screenshot tests (Roborazzi) | `androidApp/src/test` | Screens |
| Emulator tests | `scripts/ci/` | The real map, links, search, place pages, offline maps, sign-in, Synonym blocked, updates |
| Frame timing | `baselineprofile/` (`FrameTimingBenchmark`), `scripts/ci/frame-timing.sh` | How long the frames of the app's main paths take on the shrunk build |
| Rust tests | `core/` | The core, `map-links` and `maps-specs`; see the core READMEs |

Recorded server answers for search and place pages are in `shared/src/commonTest/fixtures/`,
refreshed by `scripts/search/record-fixtures.py` and `scripts/place/record-fixtures.py`.

Code that reads the time through a `kotlin.time.Clock` is tested with `TestClock` (`shared/src/commonTest`,
also in host tests), which stays where the test sets it (`clock.now += 6.minutes`, `clock.millis -= 60_000`),
or `schedulerClock()`, which runs with `runTest`'s virtual time.

A test that needs a bundled table loaded afresh (presets, languages, time zones, emission zones, fixed
cameras) calls its `clearForTest()` or `clearLoadedForTest()` and opts in at the top of the file with
`@file:OptIn(TestOnlyReset::class)`; app code calling one does not compile.

### Screenshots

`androidApp/screenshots/` holds the reference screenshots of every screen: phone (412x915 dp) and
tablet (1280x800 dp), light and dark. After `verifyRoborazziDirectDebug`, `recordRoborazziDirectDebug`
or `verifyAndRecordRoborazziDirectDebug`, `checkScreenshotReferences` fails when the folder holds a PNG
that no test captured in that run (`scripts/ci/screenshot_references.py`, checked by
`screenshot-references-check.py`): delete it. A command line with `--tests` skips the check. Roborazzi
keeps a copy of the folder (`androidApp/build/intermediates/roborazzi`) and puts it back when the test
task does not run (up to date or from the build cache). The copy is emptied before every test run, and
before it is put back every PNG the run's results summary does not list is deleted from it, so a
deleted reference does not come back, in verify and in record runs. CI's build job fails when the
Gradle log lacks the line of either step (`screenshot-references-ran.py`), as a renamed Roborazzi task
would turn them off without failing.

The JVM cannot draw the MapLibre map, so the map screen shows a flat placeholder under its controls
there. The emulator tests screenshot the real map:

- the smoke test screenshots the real map;
- the search test (`scripts/ci/emulator-search.sh`, recorded answers served on the runner)
  screenshots search with its pins;
- the update probe screenshots each step of an in-app update.

The rules for screenshots are in [AGENTS.md](../AGENTS.md#screenshot-rule).

## Emulator tests in CI

The `emulator-smoke` job of `.github/workflows/android.yml` runs the smoke suite as three parallel
parts (`smoke-offline`: smoke test and offline maps; `search-place`: search and place page;
`sign-in-pois`: sign-in probe, map links and Pubky places) via
`scripts/ci/emulator-suite.sh --part <part>`, uploading `emulator-smoke-<part>-api35`.
Running `bash scripts/ci/emulator-suite.sh <apk> <out dir>` locally with no `--part` runs all seven
scripts in order. `scripts/ci/emulator-smoke-check.py` (build job) fails if any suite script is
in no matrix part or in two parts. Separate jobs run the Synonym-blocked test, the region-pack test
and the update probe.

Before its first emulator step, each job that starts the emulator (also `release.yml`'s check of the
published APK) installs the packages the emulator action would download (the emulator, the system
image, the platform, build tools and platform tools), with up to 3 tries 15 s apart
(`scripts/ci/emulator_sdk.py`); the action then finds them installed. A try counts once sdkmanager
ended without an error and the emulator and the system image are on disk. Each failed try prints
sdkmanager's last lines, as a warning, or as an error after the last try.
`scripts/ci/emulator-sdk-check.py` checks the tries and that every such job runs it first, for the API
level, target and arch its emulator steps start, on the action's default channel.

A failed emulator test saves the log as `logcat.txt` in the job's artifact and prints into the job
log, in the group "The app's last log lines" (`scripts/ci/app_log.py`): the app's last log lines
(StrictMode's reports left out), Android's last lines about its starts, and any app's ANR with its
reason (also saved as `app-log.txt`). The bash tests print them when a check fails through `fail`
(`emulator-lib.sh`), once per test, also when a check fails inside another (the app's own ANR found
while waiting for a row): each failing check adds its error line. The sign-in probe and the
Synonym-blocked test print them on any failure, also an adb error or a broken script (`run` in
`scripts/ci/emulator.py`, checked by `scripts/ci/emulator-check.py`). The update probe prints them
when a step failed, from the whole log it then saves as `logcat-all.txt` (its `logcat.txt` keeps only
the probe's tags). `scripts/ci/frame-timing.sh` and `scripts/ci/benchmark-run.sh` (used by
`baseline-profile.yml`) print them on a failed run or a Pubky Maps ANR too (`scripts/ci/anr-lib.sh`).
Read them there after a re-run: re-running a job deletes the earlier attempt's
artifacts, while each attempt's job log stays.

When another app's "isn't responding" dialog swallowed a tap that opens a page, the bash emulator
tests (`tap_to` in `scripts/ci/emulator-lib.sh`, see the smoke test below), the sign-in probe and the
Synonym-blocked test (`Device.tap_to` in `scripts/ci/emulator.py`, checked by
`scripts/ci/emulator-check.py`) tap it again. A switch or a choice, such as the Synonym-blocked
test's Bookmark tap, is never tapped again, nor is a tap that asks a server under a test that counts
the requests (Directions, Search this area, Download), a point of the map, or a label that several
rows share or that is a control on the page it opens. Each such plain `adb shell input tap` in
`scripts/ci/*.sh` says why on its line (`# not tap_to: a switch`); `scripts/ci/emulator-lib-check.py`
fails a tap that does not. The update probe's taps are plain.

Such a dialog seldom shows: before they start the app, the bash emulator tests (`emulator-lib.sh` as
it is sourced), the sign-in probe and the Synonym-blocked test (`start_app` in
`scripts/ci/emulator.py`), the update probe, `scripts/ci/frame-timing.sh` and
`scripts/ci/benchmark-run.sh` (`baseline-profile.yml`, via `scripts/ci/anr-lib.sh`) set Android's
`hide_error_dialogs`, and Android then closes another app that stops responding instead of asking. The
emulator's launcher stalls on some boots, its dialog then comes back every few seconds and holds the
focus while it shows, and a Back meant for the app goes to the dialog. A Pubky Maps ANR, also one
in the background, then shows only in the log: `check_alive` (bash `check_no_crash`) and the
benchmark runners' end-of-run check (`finish_benchmark_log` in `anr-lib.sh`, with `StartSteps.kt`
never clearing logcat between iterations) fail on Android's `ANR in to.pubky.maps` line, and a
failure after it names it (`emulator-check.py`, `emulator-lib-check.py` and `benchmark-run-check.py`
check them against a fake adb).

### Smoke test (`scripts/ci/emulator-smoke.sh`)

- Before installing or starting the app, `scripts/ci/emulator-smoke.sh` (and `scripts/ci/emulator-suite.sh`
  for the `search-place` and `sign-in-pois` parts, which also draw live map tiles) waits up to 120 s
  (via `scripts/ci/tile_hosts_wait.py`) until `tiles.openfreemap.org` and `tiles.versatiles.org` keep
  resolving on the phone for 10 s. When they do not, with `--boot-again-without-network` (passed
  through `scripts/ci/emulator-suite.sh` in `android.yml`'s `emulator-smoke` job, and directly in
  `release.yml`'s `install-published` job) it saves
  `logcat.txt` (or `<boot>-dns-logcat.txt`), warns with the Wi-Fi state, writes `network=missing` to
  `$GITHUB_OUTPUT`, and ends without running the part's tests; `emulator-suite.sh` ends 0 so the
  workflow runs that part once more on a new boot (which runs without the flag and fails naming the
  missing network if DNS still fails; checked by `scripts/ci/emulator-smoke-check.py`). Both boots'
  files stay in the uploaded artifact (`/tmp/smoke/` or `/tmp/published/`).
- The map draws, Settings opens, back returns.
- After a map link moved the map to Zürich, the next start opens it there.
- A theme switch during a pan (the finger still down), a second theme switch right after a fast
  800 px fling's finger has lifted (requiring >0.012° south read immediately on write, beyond an
  800 px drag's ~0.0092° max), and Back right after a pan still store the new view. For both theme
  switches, the view must be first written within 1 s of MainActivity's destroy, so it was stored on
  leaving and not by the new map's 1 s rest. On non-debug (release) APKs where `run-as` cannot
  inspect `no_backup/map-view.json`, `check_release_activity_recreation` still switches the system
  theme to dark and back and presses Back after opening a `geo:` intent so `MainActivity` recreation
  and destruction are exercised on the minified build too.
- Start time: the app calls `reportFullyDrawn` once the map has drawn its first whole view (MapLibre
  idle with a style from the list). The test reads Android's "Displayed" and "Fully drawn" times of
  the first start and of a restart (`scripts/ci/start_time.py`), and fails when the map took longer
  than the budget set in `emulator-smoke.sh`. The app logs `PubkyMapsMap: map drawn` as it calls
  `reportFullyDrawn`, so when no "Fully drawn" line comes the failure says whether the app saw its
  map drawn (Android dropped the report) or not (MapLibre never went idle with a style in place).
  Only the line of the start's own process counts (its pid in ActivityManager's latest "Start proc"
  line): the map made again on the way back from Settings logs the line too, which Android ignores.
- Signed out, the first start built no Rust core: once its map drew, the app's threads
  (`adb shell ps -T`) hold neither the core's runtime (`pubky-maps-core`) nor its Mainline DHT node
  (`scripts/ci/core_threads.py`, checked by `scripts/ci/core-threads-check.py`).
- A tap that opens a page goes through `tap_to` (`scripts/ci/emulator-lib.sh`): when a read after
  the tap dismissed another app's "isn't responding" dialog and the page still did not open, the row
  or button is tapped again, as the tap may have fallen on the dialog. `emulator-smoke.sh`'s
  `open_settings` (`wait_settled` in `emulator-lib.sh`) and `scroll_to` also wait until two dumps
  1 s apart show the same bounds for the target before tapping (re-checking without swiping while a
  visible row keeps moving), so screen transitions and scrolled
  rows have come to rest (`scripts/ci/emulator-lib-check.py` and `scripts/ci/emulator-smoke-check.py`
  check this against a fake adb).
- Map layers opens over half the screen, and `uiautomator` leaves out every row below the edge. A test that
  switches a layer uses `layer_switch` (`scripts/ci/emulator-lib.sh`), one that only reads the panel
  `open_layers` and `layer_row`: they raise the panel by one tap on its handle and scroll to the row. The
  smoke test alone reads the panel at half, by Street view in its first row.

### Links (`scripts/ci/emulator-links.sh`)

A `geo:` link, a Google Maps link and a link shared as text each open Pubky Maps with the place's
card: its name, the line naming the link's app and, for a point, its coordinates under Details.
When Pinakes is unreachable from the emulator, the card comes from the link text, which is what is
checked.

### Search (`scripts/ci/emulator-search.sh`)

Against recorded Photon and Pinakes answers served on the runner: the merged result, the debounce,
the fallback to the next server, the User-Agent, typed coordinates (no request), recent searches,
the view's box (a list with no result in view has no "Elsewhere" title), "Search this area", and a kind of place: its badges on the map
and in the list, a badge and a row each opening their place, crowded badges giving way. Then
Outdoor essentials, turned on in Map layers over Zürich's old town at zoom 16: its blue badges drawn
from the base map's tiles (`png_spots.py`) and a badge's tap opening a place named by its kind. Then
Wheelchair access over Enge at zoom 16, against a recorded Overpass answer for its grid cell (1,358
places): the cell asked by its box with the app's User-Agent, green badges drawn without two
touching, and a green badge's tap opening a place "Wheelchair accessible". Vegan over
Sihlporte at zoom 16 against a recorded Overpass answer for the same cell: green badges drawn and a
badge's tap opening a place saying "Vegan only" or "Vegan options". Foraging over Zürich cell
(473, 85) against a recorded Open-Meteo answer: the forecast badge drawn and its tap opening the
Foraging forecast sheet with the Open-Meteo credit, and a forest badge drawn once the app has asked
for the cell with a recorded Overpass forest answer. A typed point goes to the middle of the room its
card leaves above it, or of the whole map when that room has not settled within 600 ms; the
Foraging point keeps two recorded forests and the forecast badge in view either way
(`scripts/ci/foraging-view-check.py`, build job), and Back waits for the move. Last, Hiking's `sac_scale` trail conditions over Uetliberg at zoom 14
against a recorded Overpass answer for cell `(543, 3030)`: yellow, red or blue trail lines drawn
and a trail tap opening its page with its SAC difficulty grade.

### Place page (`scripts/ci/emulator-place.sh`)

Against recorded Pinakes and Nexus answers and a fixture Valhalla: the place page, route planning
(the route panel's ends, the steps on the raised sheet, the Walk tab at the top followed by a tapped
step on the map at zoom 17 so the skipped route fit is covered, the swap, Back to the place),
street view from the place's first photo (its Report, its arrow to the next
photo, a step that asks for the photo after it ahead, Back to the page), a dropped pin, Start here,
Your location in the search for the start, and guidance with rerouting as the GPS moves. The place
sheet is found by its handle ("Drag handle"); its stop is told by what it shows, as uiautomator
does not read a state description: More only over the lowest stop, Layers and my location riding on it only
under the top. A slow drag from half to the lowest stop leaves the map above the sheet where it was
(`png_same.py` on the two screenshots, at least 90 % alike). Before the drag, `place-half` is
taken again every 2 s (at most 30 s) until the area holds drawn map content (at least 40 colours,
none over 90 %) and two shots in a row are at least 97 % alike (`scripts/ci/emulator-place-check.py`
checks this settle loop, the route-line retry and the Walk-at-top step order), so street names and
icons have finished drawing first. While guiding, after a long-press opens the `Add stop` card, the
test waits for `Add stop` to settle at the same bounds in two dumps 1 s apart (`wait_settled`) before
tapping the empty map to close it.

### Pubky places (`scripts/ci/emulator-pubky-pois.sh`)

A Pubky place the base map has as a point of interest is drawn highlighted on the light and dark
maps, its name wins against the base map's labels, and a tap opens its page. The map draws a
highlight only once it is idle, which can come well after the 8 s the test waits (the emulator's
software renderer is slow, a tile may still be on its way), so the first check of each screenshot
takes it again 5 s after each failed try, up to 6 times (`again`; `scripts/ci/emulator-lib-check.py`
fails a first check without it). In Lucerne it also checks the Satellite hybrid overlay on the dark
and light maps (base fills hidden, no layer edit refused) and switches back to Default in the Layers
panel so the base light fills restore.

### Offline maps (`scripts/ci/emulator-offline.sh`)

Two tiny styles are served on the runner.

- An area downloads from Settings → Offline maps until Ready, with at most 4 tile requests at a
  time, the app's User-Agent and no tile twice; after the row is Ready, the check waits up to 15 s
  for the async Overpass place-details request to reach the fixture log before running the
  download assertions once (checked by `scripts/ci/emulator-offline-check.py` in the build job).
- After the server moves its tiles to a new release, the app updates the area by itself, and no tile
  of the old release is linked to it afterwards (read from a copy of MapLibre's database).
- With the server gone, the area draws in light and dark. The light style is served already expired,
  the dark one `must-revalidate` too, so both are kept from the cache.
- Search (its servers gone too) finds the bakery each fixture tile holds, and in Offline mode
  the Bitcoin layer draws the bakery's kept badge (`payment:lightning`) and tapping it shows
  "Accepts Lightning".
- The area deletes.

### Region pack (`scripts/ci/emulator-region-pack.sh`)

The job `region-pack` draws a region pack without a network. It runs when the packs' reader
(`offline/regions/`, `LocalMapFiles.kt`, `OfflineMapResources.kt`, `AndroidOfflineMaps.kt`,
`AndroidOfflinePlaces.kt` with the phone's gunzip), `RegionPackProbe.kt`, `PubkyMapsApplication.kt`,
the test's scripts (with `strict_mode.py`), `gradle/libs.versions.toml`
(MapLibre's own PMTiles reader comes with maplibre-compose) or `android.yml` changed; on main, when
the push changed one of them.

1. `scripts/ci/region_pack.py` cuts a pack of Liechtenstein as the pipeline will cut every pack: the
   polygon from the region packs' pinned boundaries file (Geofabrik's polygons), its bounding box out of VersaTiles' planet files over range
   requests (`versatiles convert`, gzip PMTiles), then the tiles that touch the polygon
   (`pmtiles extract`). It adds the VersaTiles Colorful style in two variants, its sprite, and its
   two fonts without the Chinese, Japanese and Korean ranges. The tools and the fonts are pinned by
   SHA-256.
2. The folder goes into the debug app's files (`files/region-probe/`), the phone into flight mode,
   and MapLibre's cache is deleted before every start.
3. The map opens on Vaduz at zoom 8, 12, 14, 17 and 20, once per variant:
   - `provider`: the debug app answers `https://region-probe.invalid/` from the folder
     (`RegionPackProbe.kt`), the tiles through `PmtilesArchive`. The app logs each tile it reads,
     and the test fails when none of the view's zoom (14 at most) was read or one above 14 was asked
     for.
   - `native`: MapLibre reads the pack itself as a `pmtiles://file://` source; the app must log no
     tile.
4. Each view must draw (many colours, no single one over nearly all of the map) with no "could not
   load" notice, and both variants must agree on 90 % of the map's pixels (`scripts/ci/png_same.py`).
   StrictMode's reports are read after each view, as each start clears the log. The clear goes
   through `clear_logcat` (see the offline regions test below) and the test fails when a tile line
   of the view before is left: zoom 17 and 20 both read zoom 14 tiles, and the native views must
   log none.

The screenshots are `<variant>-z<zoom>.png` in the artifact `region-pack-api35`, with
`region-probe.json` (the pack's sizes and tile counts). `scripts/ci/region-pack-check.py` (build job)
checks the style variants, the polygon handling and the picture comparison without a network.

The test needs `download.versatiles.org`, `tiles.versatiles.org` and GitHub release downloads; never
`download.geofabrik.de`, which GitHub's runners cannot always reach. When one of them is down the test
fails at its start, while it makes the pack, before the app is installed: run the job again later.


### Offline regions (`scripts/ci/emulator-regions.sh`)

Runs in the `region-pack` job after the region pack, on the same emulator:

1. `scripts/ci/regions_fixture.py` downloads Liechtenstein's OpenMapTiles pack and its search file,
   the world map and the boundaries from the region packs' releases (each pinned by SHA-256, with
   up to 3 retries into a temporary file on connection failures, 429 and 5xx; checked by
   `scripts/ci/regions-fixture-check.py` in the build job), lists
   them with Switzerland (whose file is not there) in a list signed with an Ed25519 key made for the
   run (OpenSSL), and serves the folder on the runner through `adb reverse`. The debug build trusts
   the run's key from `files/region-probe/regions-key.pub` (`RegionsTestKey.kt`; release builds
   trust only their own keys). It also downloads Switzerland's search file (136 MB, pinned), which
   is not served.
2. The map opens online at Vaduz, zoom 14 (its time to the first whole view is logged).
3. Settings → Offline maps → Europe → Liechtenstein downloads the region (its map and its search
   file) and the world map until the row names its month; the time and the bytes are logged, and
   the search file must be in the regions' folder.
4. Offline mode goes on, the phone into flight mode, and the map opens at Vaduz at zoom 8, 14 and
   18: each view must draw, with "Search offline" in the bar and no "could not load" notice;
   StrictMode is read after each view.
5. Still in flight mode, "kunstmuseum" typed into the bar must list "Kunstmuseum Liechtenstein"
   as a museum at "Städtle 32, 9490 Vaduz", with the note that the places are from the offline
   maps; its page, raised by its handle, must show the phone number the search file keeps. "stadtle 32" must list the house "Städtle 32" with "9490 Vaduz". StrictMode is read
   after the page. Then at Vaduz zoom 16, Wheelchair access switched on in Map layers draws green
   badges from Liechtenstein's search file with no outage notice, and tapping one opens a place
   "Wheelchair accessible".
6. On Zürich at zoom 10, with no region there on the phone, the map must offer "Download
   Switzerland".
7. Switzerland's search file is copied into the app as a region on the phone (its search file
   alone, written into the app's `regions.json`), and 15 searches are typed over Zürich, each into
   an emptied bar: names, kinds, towns and houses. The debug build logs how long each search of the
   regions took and how many places it found (`PubkyMapsRegionSearch`, never the text); each typed
   search must be logged and find a place. The same 15 are then typed once more: the first time a
   search also runs code the debug build has not run yet. The median and the 90th percentile of
   the first and of the second time go into `timings.txt`. The median of the first time must stay
   under a base limit of 600 ms scaled up to 1.5x by the runner's speed in the same job
   (`scripts/ci/region_search_timing.py`, checked by `scripts/ci/region-search-timing-check.py` in
   the build job): the minimum of the repeated searches' median over 275 ms and the zoom-14 offline
   map draw over 8300 ms, clamped to 1.0–1.5x (or 1.0x when the draw time is missing). When round 1
   still exceeds its scaled limit, `emulator-regions.sh` measures the same set once more in a fresh
   app process and fails only when both medians exceed their limits. So a search that slows down on
   a normal runner or misses its index on any runner fails, while a slow or noisy runner does not.
8. The map is opened on Berlin, far outside both regions, and "str" is typed: there a common
   word's places are all read, because no box around the map holds any. Its time goes into
   `timings.txt` and is held to nothing.

The test counts the app's lines in logcat (each start's "Fully drawn", each search of the regions),
so every clear of the log before a start or a round of searches is checked: `clear_logcat` in
`scripts/ci/emulator-lib.sh` clears up to 3 times, 1 s apart, until none of those lines is left, and
the test fails otherwise, instead of taking an earlier start's or round's lines as the next one's
(checked by `scripts/ci/emulator-lib-check.py`).

The search files are those of the pipeline's test build `2026-12-15-europe-test`; when the search
file's format changes, build them again there and pin the new files in `regions_fixture.py`.

The screenshots (`regions-z<zoom>.png`, `downloaded.png`, `region-search.png`, `region-place.png`,
`chip.png`) and `timings.txt` are in the
artifact `region-pack-api35`. The build job checks the bundled style against its pins
(`scripts/regions/regions_style.py --check`).

### Sign-in probe (`scripts/ci/sign-in-probe.py`)

Pubky Ring cannot run in CI, so a fixture relay on the runner stands in for the sign-in relay. The
probe opens You → Settings → Account, starts a sign-in, reads the QR code, checks the link and that the app
listens on the relay. It then opens Ring's return links, kills the app in the middle, and checks the
same sign-in continues and Ring's cancel ends it.

Then it taps "Sign in with Pubky Passport" with a fixture Passport page on the runner as the only
Pubky Passport address (`scripts/ci/fixture_passport.py`). The page posts back the fragment the
browser opened it with, so the probe checks the exact URL: `/authorize#d=<a pubkyauth://signin_grant
link on the fixture relay, URL-encoded once>`, with no return links or parameters Passport does not
know, while the app goes on listening on the relay. With Chrome, it must open as a Custom Tab
(Chrome is restarted with its first-run screens turned off, and its flag file is removed after the
test). Back from the tab shows "Approve in Pubky Passport", **Open Pubky Passport** opens the same
link again, and Cancel ends the sign-in. The browser's screen may show the link, so it is never
captured and the probe deletes its UI reads. `scripts/ci/fixture-passport-check.py` checks the page
and the link check in the build job.

### Synonym blocked (`scripts/ci/synonym-blocked.py`)

The emulator gets a DNS server that blocks every host run by Synonym (`*.pubky.app`, `*.pubky.org`,
`*.synonym.to`) and our development hosts. With a seeded signed-in account the app must:

- start, draw the map, show the cached Profile and Tags, and name the missing homeserver in its
  notice ("Can't reach your homeserver", or "Some services can't be reached", whose tap lists each
  missing part: the list must name the homeserver);
- keep a place Bookmarked in airplane mode waiting;
- with the app closed, be started by Android for the outbox job, again after its process is killed
  during a run, and again after that run ends on its own (`jobFinished(reschedule=true)`) within
  its backoff window without polling `dumpsys jobscheduler` past `earliest`.

The run counts as ended by the kill whichever way JobScheduler noticed the dead process. On the API
35 emulator, Android sometimes restarts the job service at once and otherwise leaves it to the run's
guard job; both pass. `scripts/ci/synonym-blocked-check.py` checks how the test reads the job states.

A second run also blocks the first map style, and the map must draw from the next one. Then it
clears app data, blocks both map style hosts (`tiles.openfreemap.org` and `tiles.versatiles.org`)
until "The map could not load" with **Retry** shows, unblocks the style hosts, and waits without
tapping Retry until the notice leaves and the map draws again.

A case whose phone has no network after 120 s proves nothing about the app: its step ends with a
warning and the output `network=missing`, and the case runs once more on a new boot, which must
pass. Any other failure fails the job. `synonym-blocked-check.py` also checks that `android.yml`
runs both cases this way and covers the automatic retry checks.

### Update probe (`scripts/ci/update-probe.py`)

Two signed release builds, a tampered feed and a tampered APK refused, and the real update installed
from inside the app. It starts once the emulator has booted, Android's package service answers and
`system_server` kept its pid for 30 s (at most 600 s; giving up names what was missing).

It taps a Settings row only once the row is well inside the list and two reads 1 s apart show it in
the same place: its top edge below the top bar's Back button (Settings lays its list out behind the
bar, so the list's own bounds start at the screen's top), its centre above the bottom fifth. A swipe
flings the list on; a read taken while it moved sent a tap to where the row had been. After Check
for updates it waits for the app to ask the feed, taps the row once more when no request came within
45 s (not when a late one came while the row was found again), and fails the step with "Check for
updates tapped twice, no feed request" after a second miss. When tapping Install, it checks that the
offer dialog left (up to 3 taps only while Install stays on screen, never on empty reads). After tapping Open settings, it polls `dumpsys window`
up to 30 s for Android's "Install unknown apps" settings page and re-taps Open settings every 4 s
(up to 3 taps) while the button stays on screen.

`scripts/ci/update-probe-check.py` checks how the probe reads the screen under an "isn't
responding" dialog and when a read shows no map, how it scrolls to a row and taps Check for updates,
Install, and Open settings, when it counts the emulator as settled, and that a failed probe prints
the app's last log lines.

### StrictMode

Debug builds turn StrictMode on before the app starts
(`androidApp/src/debug/.../StrictModeProvider.kt`), on top of the platform's own policies. So
network on the main thread and a `file://` URI handed to another app still crash the debug app as
they crash the release app.

On Android 9 or newer they log each disk access on the main thread and each leaked resource (seen
when the garbage collector runs). Each report is blamed on the first frame outside Android, Java,
Kotlin, AndroidX and the app's I/O layers (SQLDelight, okio, JNA). StrictMode sees only Java I/O,
not the Rust core's native files and sockets.

Every emulator test above reads the log at its end (`scripts/ci/strict_mode.py`), lists the reports
and fails on one that blames our code.

- A leaked activity is blamed on its class. The offline test switches the theme three times in one
  process; each switch recreates `MainActivity`, and an old one still in memory at the second or
  third fails it.
- Reports about a library, and our lookups of the app's private folders (`filesDir`,
  `noBackupFilesDir`: a microsecond check that the folder exists), are listed only.
- MapLibre making its runtime (its native library's load) on the main thread counts as ours. The app
  makes it in the background as its map screen is created (`startMapRuntime`).

## Frame timing in CI

The `frame-timing` job of `.github/workflows/android.yml` measures how long the app's frames take
on its main paths, and fails when a path got slower than its gate. On a branch it runs when the map
(`shared/src/*/kotlin/to/pubky/maps/map/`), the theme (`Theme`, `Tokens`, `MapColors`, `Motion`,
`MapSheet` in `shared/src/*/kotlin/to/pubky/maps/ui/`), `baselineprofile/`, the benchmark's scripts
and fixture servers, `androidApp/src/benchmarkRelease/`, Gradle files and versions, `android.yml`, or
`.github/actions/` changed (excluding `*Test/` source sets); on `main` it runs on unskipped pushes,
nightly runs (when not skipped), and manual runs. It starts after `changes` without waiting for
`build`, restoring `main`'s Gradle cache (which holds `downloadDependencies`), and runs as two parallel
parts:
`baselined` (all six baselined paths together on one runner so runner-speed scaling has the other
baselined paths) and `reported` (the paths without a baseline). Running
`bash scripts/ci/frame-timing.sh <out dir>` locally runs every path.

### What runs

`FrameTimingBenchmark` (`:baselineprofile`, Macrobenchmark's `FrameTimingMetric`) runs each path 5
times on the API 35 emulator, with animations on:

| Path | What it does |
| --- | --- |
| `mapPan` | 6 swipes over the idle map, then four pinches out and in. The map draws itself on its own thread, so a pan alone gives the app next to no frames; a zoom shows the scale bar |
| `satellitePanLucerne` | The same swipes and pinches with Satellite on over Lucerne using the default Satellite server list (`swisstopo SWISSIMAGE` + `Sentinel-2`, 2 raster layers) backed by fixture tiles |
| `placeSheet` | Opens a place from its link, drags its sheet to each stop, closes it |
| `searchOpen` | Opens search (the bar grows into the page, its tiles come in), types "kunsthaus", shows the results on the map, drags their sheet, picks a result (its row grows into the place's sheet), goes back to the results and to the map |
| `routePlan` | Directions to a place (the route panel slides in, the route takes the sheet), each mode's tab, the sheet dragged up to the steps, Start, 10 s of guidance along a moving GPS, End |
| `settingsLists` | Settings, a scroll down and up, Offline maps, back twice |
| `notices` | No Pinakes answers, so the map's notice chip says "Can't reach Pubky places"; twice a tap on it opens the list of missing parts, Try again, Back; then a swipe puts the chip away |
| `layersPanel` | Opens the Map layers panel from its round button, switches Street view on and off, closes it by Back; three times |
| `streetView` | Opens a place's first street-level photo in street view (a 360° photo), turns it by four drags, pinches in and out, steps to the next photo, turns twice there, Back to the place and the map |
| `streetViewDrag` | Street view's drags alone: the place's first photo opened in street view before the measurement, then eight turns and a pinch in and out |

- **The build** is `benchmarkRelease`, which the `androidx.baselineprofile` plugin makes from the
  release build: shrunk by R8, not debuggable, profileable, with the committed Baseline Profile
  compiled in as an app store does at install. It is never published.
- **The servers** are the emulator tests' fixture servers on the runner, reached through
  `adb reverse`, so the benchmark asks no public server: the offline test's tiny map styles, the
  search test's Photon and Pinakes, the place test's Pinakes, Nexus and Valhalla. The region list
  points at a local port nothing listens on, so Offline maps in `settingsLists` shows that the list
  could not be fetched: a list must be signed with the release key, so no fixture can stand in for
  it. For `notices`, the
  Pinakes list points at that port too. The
  runner moves the emulator's GPS along the fixture route the whole time
  (`scripts/ci/frame_timing_gps.py`). For `satellitePanLucerne`, the
  settings keep the default `Satellite` server list (so `satelliteSpecOf` and the view-box filter
  see all 14 built-in entries and 92 regional coverage boxes) while `benchmarkRelease` rewrites
  built-in Satellite tile requests (`rewriteBuiltInSatelliteUrl`) to `offline_fixture_server.py`'s
  `/sat/` endpoint, making zero requests to real servers.
- **The settings.** `run-as` cannot write into a build that is not debuggable. Before each start the
  benchmark sends one broadcast to `BenchmarkSetupReceiver`, which exists only in the
  `benchmarkRelease` source set (`androidApp/src/benchmarkRelease/`). It writes the settings file
  (the server lists and metric distance units) and the map's last view (Zürich) from the
  broadcast's extras; the benchmark then stops the process, so the start reads them.

`scripts/ci/frame-timing.sh` starts the servers and the GPS, runs
`./gradlew --offline :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest` for the selected
`FrameTimingBenchmark` paths (all of `FrameTimingBenchmark` when `--part` is omitted), and hands
the result file to `scripts/ci/frame_timing.py` with `--expect` so missing paths (including paths
without a baseline) fail with exit 2. The helpers it shares with the generator and `StartupBenchmark` are in
`baselineprofile/.../StartSteps.kt` (including a 90 s `waitForMapDrawn` budget for cold software
renders); `offline_fixture_server.py` keeps `HTTP/1.1` connections open over `adb reverse` with a
64-connection listen backlog and closes the connection on unframed `POST` requests (`scripts/ci/offline-fixture-server-check.py`).

Both `frame-timing` (on the `benchmarkRelease` APK) and `update-apks` (on `old.apk`) fail if any
method in the shrunk APK uses more than 256 registers (`scripts/ci/dex-registers.py`, checked by
`scripts/ci/dex-registers-check.py`).

### The numbers

`frame_timing.py` reads every frame's `frameDurationCpuMs` (the UI and render threads' time for the
frame) of each iteration, leaves the first iteration out as warm-up, and writes P50, P90, P99, the
longest frame and the frame count per path into the job summary, beside the path's baseline. With
`--map-stats` (passed by `frame-timing.sh` with `logcat.txt`), it also prints a second table with
each path's live raster layer count (`style.layers.count { it.type == "raster" }`) and MapLibre's own
`MapEvent.FrameRendered` statistics across the measured iterations (`frames`, `renderingTime` P50/P90/P99/Max,
`encodingTime` P50/P90/P99, `drawCallCount` P50/Max). The
result file (`benchmarkData.json`), the fixture servers' request logs and the test report are in each
part's artifact (`frame-timing-baselined-api35`, `frame-timing-reported-api35`).

- **Baseline.** `scripts/ci/frame-timing-baseline.json` holds, per path, the median P50, P90 and P99
  of five runs of one commit of main (today main 9cf7d141 for all paths except `mapPan`; the script takes three at least), the
  spread of P90 and of P99 (the highest minus the lowest of the runs), and the median frame count (`frames`; a
  baseline recorded without it counts only the run's frames for the 300-frame floor). Before the
  spread is taken, each run's P90 and P99 are divided by its runner's speed (the other paths' P50
  against their median P50 over the runs), as the 30 % rule scales the baseline by the runner's
  speed too: a fast or slow runner among them is not the path's noise. A path whose P99 is at most
  32 ms keeps its plain spread, as the 32 ms rule is the same on every runner. Five, not three: three runs
  can agree by luck (`mapAlone`'s P99 within 1.4 ms over three runs, 20.9 ms over five), and a P99
  gated on such a spread fails main's own code. `mapPan`'s entry holds the medians of seven runs
  after pan-fading of the map buttons was removed (from `a34d39c9`, `04502e7c`, `8c2e0e81`,
  `cfbd3b1e`, `315ab504`, `76f49871` and `98dea019`, when the path dropped from ~520 to ~126
  frames), each divided by its runner's speed against the other paths' present baseline. To record it again after a slice that changed a path, run
  the job on one commit five times ("Re-run" on the `frame-timing` job of main's run, or of
  a branch's run whose app code is main's), download each run's `benchmarkData.json` (artifact
  `frame-timing-baselined-api35`; a path that gets its first baseline moves into `baselined_paths` of
  `scripts/ci/frame-timing.sh` first, so it is recorded on one runner with the others) and run
  `python3 -I scripts/ci/frame_timing.py --baseline <run 1> ... <run 5>`; for one path, copy
  its entry into the baseline file.
- **Gate.** A path's P99 is at most 32 ms (two frames of a 60 Hz screen) plus its baseline's P99
  spread, the spread counting for 4 ms at most. A path whose baseline P99 is already over 32 ms must
  instead not get worse at P90 by more than 30 % of the baseline, nor at P99 if its baseline P99 is
  steady (a spread of at most 15 % of it; today no path's is, 17 to 49 %, so P99 is reported on
  every path) and the path drew at least 300 frames in this run or in the baseline's runs;
  else its P99 is reported. The baseline's count keeps P99 gated
  when a slowdown also costs the path frames (its animations last a set time, so slower frames are
  fewer). On CI's emulator every path is over 32 ms today; with 5 iterations a path has 260 to
  1,500 frames, and with fewer than 300 its P99 is set by its three longest frames, where one
  stalled frame decides it.
- **The runner's speed.** Runs of one commit on different runners differ by about a quarter, every
  path at once, P50 too (0.8 to 1.4 times a baseline's P50). So for the 30 %, each path's baseline
  is scaled by the runner's speed: the median, over the other paths with a baseline (at least 3), of
  their P50 against their baseline's P50, held between 1.0 and 1.25. A change that slows one path
  does not move the other paths' median. The cost: a change that slows most paths by up to 1.25
  times passes on its own; every path slower by more than 1.25 x 1.3 (about 1.6 times) fails. A
  faster runner is held to the baseline as it is: a change that speeds up most paths looks like a
  fast runner, and scaling down would hold the paths it did not touch to a line inside their
  run-to-run noise.
- **The summary.** Its Runner column shows the factor each path was held to (`-` for the 32 ms
  rule, which is the same on every runner), its Gate column the values gated and why P99 is not
  ("P99 unsteady": its baseline's spread is over 15 %; "P99 thin": under 300 frames in the run and in the baseline). A path without a
  baseline is reported, not gated. The longest frame is never gated: the emulator stalls single
  frames.
- **Limits.** An emulator's numbers are not a phone's: they compare one change with the last on the
  same emulator. MapLibre draws the map on its own thread, so the time to draw a camera move, a
  route line or the pins is not in `frameDurationCpuMs` (the emulator tests' screenshots cover those,
  and the `MapEvent.FrameRendered` table reports MapLibre's own render/encode times and draw calls).
- **Satellite view-box filter measurement (API 35 emulator, 4 measured iterations).** Measured once
  in [run 51792502547](https://github.com/gillohner/pubky-maps/actions/runs/51792502547) (head
  `1a75b6d6`) with the default 7-entry Satellite list backed by fixture tiles over Lucerne and
  Kansas, comparing all 71 layers declared (`satelliteLayersToDraw(..., viewBoxes = null)`) against
  the view-box filter (2 layers each: `swisstopo` + `Sentinel-2` in Lucerne, `USGS` + `Sentinel-2`
  in Kansas); only `satellitePanLucerne` remains in `FrameTimingBenchmark`:

  | Area | Mode (raster layers) | `frameDurationCpuMs` P50 / P90 / P99 (ms) | MapLibre frames | Render P50 / P90 / P99 (ms) | Encode P50 / P90 / P99 (ms) | Draw calls P50 / Max |
  | --- | --- | --- | ---: | --- | --- | --- |
  | Lucerne | All 71 layers (`71`) | 77.2 / 158.4 / 211.4 | 584 | 57.8 / 99.7 / 138.8 | 48.0 / 177.0 / 539.5 | 37.0 / 51.0 |
  | Lucerne | View-box filter (`2`) | 79.6 / 161.1 / 223.7 | 610 | 59.6 / 107.7 / 159.2 | 46.2 / 184.3 / 480.8 | 37.0 / 51.0 |
  | Kansas (measured once) | All 71 layers (`71`) | 85.9 / 180.0 / 251.3 | 671 | 66.2 / 112.3 / 153.9 | 38.0 / 112.6 / 300.1 | 18.0 / 24.0 |
  | Kansas (measured once) | View-box filter (`2`) | 86.5 / 184.3 / 265.9 | 699 | 67.1 / 109.7 / 148.3 | 37.5 / 106.5 / 291.2 | 18.0 / 24.0 |

  No per-frame pan/zoom speedup is measurable on the emulator from the view-box filter: draw calls are
  identical (`37 / 51` in Lucerne, `18 / 24` in Kansas) because MapLibre already culls sources whose
  `boundingBox` does not overlap the viewport, and all P50/P90/P99 differences (~2–3 ms at P50) lie
  within run-to-run emulator noise. The filter's value is keeping 69 out-of-view raster sources and
  layers out of Compose and MapLibre's style tree.

The paths find the app's controls by their texts and labels ("Search", "Directions", "Start",
"Show my location", …), as the emulator tests do: a change that renames or moves one changes its
path in `FrameTimingBenchmark` in the same pull request. `scripts/ci/frame-timing-check.py` checks
`frame_timing.py` and the GPS replay on made-up results, and fails in the `build` job if any
`@Test` path of `FrameTimingBenchmark` is in no part or in two parts, or if a baselined path is
not in `baselined`.

## CI behaviour

| Workflow | Runs | Checks |
| --- | --- | --- |
| `android.yml` | Every branch push, pull requests from forks, `main` pushes (unless already tested on a branch), nightly at 01:30 UTC on `main` (unless it already passed a full run), and manual runs | Build, `check`, screenshots, emulator tests, frame timing |
| `core.yml` | Changes to `core/`, `Cargo.*`, the core scripts, the workflow or `.github/actions/rust-android/` | `cargo fmt`, `clippy`, `cargo test` |
| `advisories.yml` | Changes to the crate graph or `deny.toml`, and every Monday on main | `cargo deny` advisories, and one Pubky SDK in the app |
| `gradle-advisories.yml` | Dependency changes, and every Monday on main | OSV advisories of shipped Maven libraries |
| `release.yml` | Every push to `main`, `v*` tags, manual runs | Edge, stable and dev releases |
| `baseline-profile.yml` | Manual runs, and pushes that change `baselineprofile/`, the workflow, `libs.versions.toml`, `anr-lib.sh`, `app_log.py`, `benchmark-run.sh`, `startup_benchmark.py` or `tile_hosts_wait.py` | Generates the Baseline Profile and measures cold starts on the API 35 emulator |

On a branch, every job of `android.yml` tests the branch merged with main as the run's `changes` job
found it (`scripts/ci/merge-main.py`; the "merge main" notice names that commit). A branch that
conflicts with main fails. A run says nothing about a main that moved on after it: a branch merges
only on a run that tested main's current head. Use "Re-run all jobs" otherwise; "Re-run failed
jobs" keeps the old main.

The `changes` job also checks (`scripts/ci/already-tested.py`) whether a push to `main` can skip all
downstream jobs because one of the latest 100 green runs already tested the exact same tree as its
own head (`changes`, `build`, `apk`, and every `emulator-smoke` part green, no failed job), or whether a
nightly run (`schedule`, `30 1 * * *`) can skip because `main`'s tree already passed a full
`schedule` or `workflow_dispatch` run (every job and matrix part green). When a run is
not skipped, a nightly or manual run runs all jobs, and on a branch `changes` picks which jobs a
change needs: the Synonym-blocked test runs when the app, the core or CI changed, `frame-timing`
when the map, theme, benchmark, its recorded answers, Gradle setup, `android.yml` or `.github/actions/` changed (excluding
Kotlin in `*Test/`), `region-pack` when the region-pack reader, test or MapLibre version changed, and the
update probe when the updater or the release changed.

Every job that needs cargo-ndk, and the Synonym-blocked job, which only reads the `apk` job's
cargo cache, gets Rust through `.github/actions/rust-android`, which holds the one cargo-ndk
version. That version is part of the cargo cache's name, so a new cargo-ndk starts a new cache.
The Synonym-blocked job sets the action's `android: false`: it builds only a host example, so it
gets neither the Android targets, cargo-ndk nor the NDK, and reads the same cache. With
`android: false` the action never saves the cache, whatever its `save` input says.
`scripts/ci/cache-keys-check.py` fails a workflow that installs cargo-ndk itself (also through an
install action, a `cargo +toolchain install`, `cargo-binstall` or a script it runs) or reads that
cache with rust-cache directly. It fails the action when its cache name loses the version, it
stops keeping `~/.cargo/bin`, or it saves other than with `save` and `android` both on. It also
fails the action when it writes the version only on a condition, installs cargo-ndk on another
condition than `android`, or installs another cargo-ndk version.

Every workflow and composite action pins each external action to the same 40-character commit SHA
(and Docker action to the same `sha256` digest) across the repository, enforced by
`scripts/ci/action-pins-check.py` in the build job. Markdown links, `#anchors`, and duplicate
decisions or section headings in `docs/decisions/*.md` are checked by
`.agents/skills/verify/check-links.py` in the build job (self-checked by
`scripts/ci/check-links-check.py`).

The `build` job's `check, screenshots` step times out its Gradle command at 30 minutes
inside a 33-minute step limit (45-minute job limit). On timeout it prints `jstack -l` for any
running `GradleWorkerMain` before stopping Gradle so `if: failure()` still uploads reports.

### Libraries and Maven Central

Maven Central answers GitHub's runners with "429 Too Many Requests" at times. So CI downloads the
libraries in steps it can try again, and the emulator tests never download any:

- `./gradlew downloadDependencies` (`gradle/download-dependencies.gradle.kts`, applied to every
  project) downloads the libraries of the configurations CI resolves, picked by kind: the compile
  and runtime classpaths, lint and ktlint, Android's test platform, and the benchmark's tested app
  (`*TestedApks`), which only an emulator test resolves. Of the tested app it fetches the graph
  alone (POMs and Gradle module files): that configuration picks the desktop variants of the
  Kotlin Multiplatform libraries, whose metadata the test run reads but whose jars no build uses.
  iOS and Kotlin metadata configurations are left out: no CI job builds them. AGP's own tools
  (aapt2, desugaring) still come from Google's Maven inside the build.
- Every workflow's `GRADLE_OPTS` has Gradle ask a refused or failed request up to 6 times, with a
  pause that doubles from 2 s (`org.gradle.internal.repository.max.tentatives` and
  `initial.backoff`, the names Gradle reads). After a request fails all of them, Gradle asks that
  repository nothing more in the build, and every library the Gradle cache lacks fails with "Could
  not resolve". The task's failure names that first request and the server's answer, then the
  libraries that failed on it.
- `scripts/ci/download-dependencies-check.py` (build job) runs the task on a fixture build against a
  repository on `127.0.0.1` that answers 429 for a POM, then for a jar, then for nothing. It checks
  that report, that Gradle asked the refused request as many times as `max.tentatives` says, that a
  `*TestedApks` configuration downloads no jar, and that no workflow sets a repository property
  Gradle does not read.
- The build job of `android.yml` runs it in its own step before `check`, tried again after 1, 2 and
  3 minutes. That job alone saves the Gradle cache, so the cache holds these libraries too. Its
  shared-cache ktlint check (`scripts/ci/ktlint-cache-check.py`) runs `--offline` after `check` with
  a 10-minute step limit and a 180 s limit per Gradle call (printing output so far and retrying once
  on timeout), verified by `scripts/ci/ktlint-cache-self-check.py`.
- The `apk` job runs `downloadDependencies` and `:androidApp:assembleDirectDebug` through
  `scripts/ci/gradle-offline-first.sh` with `actions/cache/restore`'s `cache-hit`: on an exact
  `gradle-android-build-*` hit it runs `--offline` first, and only a failure naming a missing
  library in offline mode (`No cached version`, `offline mode`) falls back to retried online
  `downloadDependencies` (1, 2 and 3 minutes) or a single online build, while compile, Rust or R8
  errors exit at once with Gradle's own exit code. On failure `apk` uploads `apk-reports`
  (`**/build/reports/`). It only reads the Gradle cache, and alone saves the cargo cache, since it
  builds the core for this machine and for Android. The `changes` job has a 10-minute timeout so
  full-history checkouts do not time out on slow runners.
- `frame-timing`, `update-apks`, `baseline-profile.yml`, and `release.yml`'s `build` job likewise run
  Gradle through `scripts/ci/gradle-offline-first.sh` (verified by
  `scripts/ci/gradle-offline-first-check.py` in the build job), retrying only `downloadDependencies`
  online while running build tasks once; `frame-timing` and `baseline-profile.yml` then run their
  emulator tests with `--offline`, and `gradle-advisories.yml` keeps running
  `:androidApp:listShippedLibraries` online. A library the test run would fetch then fails every
  run, not only a busy one.

`scripts/ci/cache-keys-check.py` (build job) fails a workflow that breaks one of these rules.

## Releases

[GitHub releases](https://github.com/gillohner/pubky-maps/releases) are made by
`.github/workflows/release.yml`:

| Release | How it is made |
| --- | --- |
| `edge` | A pre-release that every push to `main` replaces with a build of `main`'s head, unless edge already has that build (versionName `<x.y.z>-edge.<run>`). So pushes that come close together do not leave it on an older commit, and it never gets an older commit than the one it has. When `release.yml` itself changed between a run's commit and `main`'s head, that run builds its own commit, and edge can stay behind `main` until the next push to `main`. |
| `v<x.y.z>` | A release, made by pushing that tag. The tag must match `pubkymaps.version` in `gradle.properties`. |
| `dev` | A pre-release from a manual run of the workflow on any branch, to try release changes. It is signed with separate dev keys, so it cannot update an edge or stable install. |

Each release has the signed APK, the signed `.aab`, `SHA256SUMS` and the signed update feed of its
channel (`update-edge.json`, `update.json`, `update-dev.json`).

- versionCodes only grow: see `scripts/release/version.py`.
- Edge and stable APKs are signed with the release key whose certificate SHA-256 is in
  `release/release-cert.sha256` (dev builds: `release/release-cert-dev.sha256`). Compare it with
  `apksigner verify --print-certs`.
- After publishing, the release workflow downloads the APK from the release, checks that
  certificate and `SHA256SUMS`, installs it on an emulator and runs the smoke test (running once
  more on a new boot if the first boot's phone has no network, keeping both boots' files in
  `install-published-api35`).

How the app uses the feed: [Updates](features/updates.md). Rules for keys and tags:
[AGENTS.md](../AGENTS.md#releases).

## Decisions

[Toolchain and build](decisions/toolchain-and-build.md), [CI and tests](decisions/ci-and-tests.md),
[Releases and updates](decisions/releases-and-updates.md)
