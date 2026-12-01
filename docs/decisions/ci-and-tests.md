# Decisions: CI and tests

Format and how to add one: [README](README.md).

## CI setup

- 2026-11-25 **CI runs on every branch push, plus pull requests from forks.** A branch needs a green run on its head before a pull request exists, and a same-repository pull request would otherwise run twice. `core.yml` does the same, filtered to the core's paths.
- 2026-11-25 **The core's testnet integration tests are `#[ignore]` with a reason, and CI runs them with `--include-ignored` against a Postgres service.** A plain local `cargo test` then needs no database.
- 2026-11-25 **CI's Postgres uses `POSTGRES_HOST_AUTH_METHOD=trust`.** No password string is in the repository.
- 2026-11-26 **Only `android.yml`'s build job saves the Gradle and cargo caches; the other jobs only restore them.** A key is saved once, by the first job to finish; a job that saved first left the build job without its lint and test libraries, which it then fetched into Maven Central's rate limit. The repository's caches are at GitHub's 10 GB. `scripts/ci/cache-keys-check.py` holds this.
- 2026-11-26 **Robolectric's android-all jars have their own cache keyed on the version catalog, with no restore key; the test SDK is set once in `robolectric.properties`.** A changed path list would stop the old Gradle caches from restoring, and a restore key carries every old jar into each new key.
- 2026-11-26 **No Maven Central mirror.** Gradle fails on a repository error instead of trying the next repository, so a mirror would be a new single point of failure.
- 2026-11-28 **`android.yml` tests a branch merged with main's commit as the run starts; a conflict fails; `core.yml` stays head-only.** Main went red several times after merging pull requests that were each green on their own head, and a re-run of the head alone could never show it.
- 2026-11-26 **An `apt-get update` failure in the emulator jobs is a warning.** A third-party package source of the runner image is not what the jobs need, and the install still fails when a package is missing.

## Emulator tests

- 2026-11-25 **Emulator tests run on API 35 `google_apis` x86_64 with a cached AVD snapshot and the `pixel_6` profile; "map drawn" means at least 40 colours and no colour above 90 % in the screen centre.** A blank or failed map is one flat colour, and the profile matches a real phone.
- 2026-11-25 **Emulator tests dismiss other apps' "isn't responding" dialogs and fail only on a Pubky Maps ANR.** A system app stalling after a snapshot boot is runner noise, not an app bug.
- 2026-12-01 **Every UI read of the emulator checks (bash `dump_ui` and Python `dump()`) dismisses another app's ANR dialog and reads again, up to 3 times, also after an empty read.** A direct read once saw only a launcher dialog and failed the smoke test. All bash checks share `emulator-lib.sh`.
- 2026-12-01 **Every uiautomator read in `scripts/ci/*.sh` is a whole `name=$(dump_ui ...) || exit 1` line, held by a scan in `emulator-lib-check.py`.** Plain bash that any reader follows, while killing the main shell from a subshell depends on each script's traps.
- 2026-11-25 **The Synonym-blocked test seeds a signed-in account through a debug-only importer, with a credential from `core/examples/offline_session_fixture.rs`.** Ring cannot run in CI, and only a real-format credential makes the restore fail with `Network`, as for a real user whose homeserver is blocked. The release build has a no-op importer.
- 2026-11-26 **The Synonym-blocked test accepts both ways Android runs the outbox job again after its process was killed, and matches JobScheduler's four stop reasons for a dead process exactly.** Both ways happen on the API 35 emulator for the same kill, and a substring such as "crashed" could match a stop that was not a death.
- 2026-11-27 **The Synonym-blocked test goes on only once the open hosts kept resolving for 10 s (failing after 120 s), and logs the wait and the Wi-Fi state on every run.** After a snapshot boot the emulator's Wi-Fi can connect and drop 3 s later; a repeat must leave a trace. The wait costs about 14-15 s per case.
- 2026-11-26 **The map counts as drawn at MapLibre's first Idle with a style from the list, reported through `reportFullyDrawn` and read from Android's "Fully drawn" line.** A frame drawn before its tiles shows an empty map, and Android's line is the start time Play vitals and Macrobenchmark use.
- 2026-11-26 **The smoke test checks the save on leaving with a theme switch while the finger is still down.** Back destroys the activity late enough for the 1 s rest to end first, so a pan and Back alone could pass without the fix.
- 2026-11-26 **The smoke test's first pan accepts a fling's distance.** A pan that lands in the emulator's frame stall flings further, and the check is that the pan was stored, not how far it went.
- 2026-12-01 **The smoke test's "a setting survives a restart" check uses Settings → Theme.** It is the first-screen setting that changes what you see, and the restart then also starts the map in its dark style. (Replaces: the Follow local rules switch, now hidden.)
- 2026-11-27 **The offline test's theme-switch window fails on every failed style and every failed tile an offline pack links, not on tiles outside the area.** Tiles outside have nothing to draw from without a server. A database without area tiles fails the step, so the check cannot go empty.
- 2026-11-27 **The highlight's teal is checked on the green channel as the CI emulator draws it or as a phone draws it.** The CI emulator drops the green of every map text, while maplibre-compose writes the colour correctly.
- 2026-11-30 **The highlight check waits up to 30 s for its name to be placed and the base labels in its way to give way; the app's placement is unchanged.** The failures were frames of a placement still in transition on the software renderer, and a check that only waited for the name would pass on overlaps.
- 2026-11-28 **The place test's automatic reroutes must follow the app's own rules: more than 50 m off the route, a second one 50 m or more from the first, and Find a new route within 20 m of the GPS spot.** A correct app may reroute from any fix past a third of the way, which a fixed radius failed. (Replaces: a 90 m radius around the spot.)
- 2026-12-01 **The place test pulls the page back with swipes placed from the UI dump, and checks the Street-level photos title once more after its last pull.** A swipe at a fixed height landed on the header and dragged the sheet, and an unchecked last pull could hide a failure.

## StrictMode

- 2026-11-26 **StrictMode runs only in debug builds, started from a debug-manifest ContentProvider, on top of the platform's own policies, with death on network and on file-URI exposure.** Those two deaths are the platform's defaults that the release app crashes on, and replacing them hid a library's main-thread network. The emulator tests fail on a report blamed on our code; library reports are listed only. (Replaces: penalty log only, never death.)
- 2026-11-26 **SQLDelight joins okio and JNA as a skipped I/O layer; Ktor does not.** SQLDelight is the app's own database code, so a main-thread query is blamed on the code that ran it; Ktor does its I/O on its own threads.
- 2026-11-26 **Reports from our lookups of `filesDir` and `noBackupFilesDir` are listed but do not fail.** They cost microseconds and every Android app makes them on the main thread.
- 2026-11-26 **An `InstanceCountViolation` is blamed on the class its message names.** Its stack is one made-up StrictMode frame, so a leaked `MainActivity` never failed CI before.
- 2026-11-26 **The old MapLibre cache file is deleted in the app's IO scope after start, not in `Application.onCreate`.** StrictMode fails every emulator test on that main-thread disk access, and MapLibre never opens the old file.

## Unit, host and screenshot tests

- 2026-11-25 **No Kotlin round trips against a Pubky testnet.** Kotlin is a thin mapping of core calls that `core.yml` already round-trips, and a Kotlin testnet test would need Ring's signer in the JVM. Host tests run the real core's builders through the bindings instead.
- 2026-11-25 **Licence screenshots and parse tests use a fixed sample list, not the generated one; the parse tests run on Robolectric.** References then do not change with every dependency bump, and AboutLibraries parses with `org.json` on Android.
- 2026-11-25 **Screens with a running progress indicator are captured through a Compose test rule with the clock stopped (`SignInScreenshotTest`, `OpeningLinkScreenshotTest`).** Roborazzi's composable capture waits for an idle looper that a spinner never gives: minutes per shot, and out-of-memory errors on slower machines.
- 2026-11-28 **Captures without a Compose test rule draw in a test-only `ScreenshotTheme` with a steady text cursor.** The cursor's blink runs on the real clock there and made a capture flaky under load.
- 2026-11-30 **Compose's main-thread dispatcher has its two "posted" flags cleared before every `androidApp` Robolectric test (`ComposeDispatcherRevival`).** A test that ended mid-dispatch left it stuck, which stopped effects and recompositions in every later capture of the run.
- 2026-11-26 **Flaky core exchange tests are fixed in the tests, not in `signin.rs`.** The race was the test releasing the exchange while its aborted wait still ran; in the app, `current_session_secret()` covers that moment.
- 2026-11-27 **A time bound in a host test is checked on the fastest of 10 warm rounds; offline search bounds also check a ratio against the unindexed path.** A single cold run on a shared runner waits on the JIT and GC, and the ratio still catches a missing index at any machine speed. (Replaces: single offline searches stay single.)
- 2026-11-27 **`OfflineMapResources`' MapLibre provider is tested by reflection on maplibre-compose's internal request constructor, not with `@Suppress("INVISIBLE_REFERENCE")`.** Kotlin calls that suppression unsupported, while reflection is defined JVM behaviour and fails loudly on a library change.
- 2026-11-27 **The location retry is tested through a plain `retryLocationFor` function, not a return value of `start()`.** It makes the read-before-launch testable without reshaping the directions controller.
- 2026-11-30 **Race tests of the older-check guards hold a newer refresh through a test dispatcher, not a production hook.** The store step is already the point where a newer result waits, so no app code changes.
- 2026-12-01 **A test that a disk write holds no lock runs on real threads, not `runTest`.** A blocking disk write cannot be held on the virtual clock.
- 2026-12-01 **The OSM notes engine test waits 30 s for an expected answer; the silent-server test waits 10 s for its request, on a latch for the server to see it, and counts the note only once its whole text came in.** Under CPU load the local server's answer took over 2 s, a request wait also covers connecting and sending, and one byte proved only that a request started. The 500 ms connect timeout the test is about stays short. (Replaces: a 2 s wait in the silent-server test.)
