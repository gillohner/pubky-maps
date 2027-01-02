---
name: verify
description: "Use before calling a change done. How to prove a change to Pubky Maps works: which check to run for what you changed, how long it takes, what a pass looks like and what it does not prove."
---

# Verify a change

The gates a change must pass are in [AGENTS.md](../../../AGENTS.md#gates). This page says in which
order to run them. Start with the cheapest check that can fail, and end by looking at the real thing.

Run every command from the repository root. The tools you need are in
[Development](../../../docs/development.md#requirements); the tests need no NDK and no emulator. Times are
for a 20-core machine with warm caches; a first run also downloads and compiles.

## Pick the check

| You changed | Run first | Then |
| --- | --- | --- |
| Logic in `shared/` | [One unit test](#kotlin-logic) | The full gate, CI |
| A screen, a text, a colour | [One screenshot test](#screens) | Record, look at the PNGs, the full gate |
| What the map draws | [One unit test](#kotlin-logic) | [The emulator screenshots](#see-the-real-app); nothing else shows the map |
| `core/` or `core/map-links/` | [`cargo test`](#rust-core) | The Kotlin tests that call it |
| A crate or a library version | [The advisory checks](#rust-core) | The full gate, CI |
| `scripts/`, `.github/` | [The script's own check](#scripts-and-ci) | CI |
| The updater or a release | [The script's own check](#scripts-and-ci) | The `update-probe` job |
| Docs only | [The link check](#docs) | Read it once as a newcomer |

## A new test must fail first

A test that never failed proves nothing. Undo the fix, keep the test, and run it: it must fail for the
reason you fixed. Then put the fix back and run it again. For a screenshot, change the text or colour by
hand once and see the check go red.

## Kotlin logic

```sh
./gradlew :shared:testAndroidHostTest --tests '*ServerUrlTest'   # 10 s to 1 min
```

- This runs `shared/src/commonTest` and `shared/src/androidHostTest`. A pattern that matches no test fails.
- A pass is `BUILD SUCCESSFUL`. Gradle skips a test whose inputs did not change; `--rerun` runs it anyway.
- Real calls into the Rust core are included: Gradle builds the core for this machine first.
- It does not prove anything about a phone: no real map, permission, Keystore or network.

## Screens

```sh
./gradlew :androidApp:verifyRoborazziDirectDebug --tests '*PlaceMangroveScreenshotTest'   # about 1 min
./gradlew recordRoborazziDirectDebug   # after an intended change; takes --tests too
```

- A failure writes `<name>_compare.png` (reference, difference, new) to
  `androidApp/build/outputs/roborazzi/`. Open it.
- After recording, open every changed PNG in `androidApp/screenshots/` at full size, phone and tablet, light
  and dark, and one at 200 % font. Recording makes the check pass whatever is on the picture, so your look
  is the test.
- With `--tests`, the check for references that no test takes is skipped. The full run has it.
- The map is a flat placeholder here. This proves nothing about what the map draws.

## Rust core

```sh
cargo fmt --all --check                                          # 1 s
cargo test -p map-links --locked                                 # 10 s, for core/map-links
cargo clippy --workspace --all-targets --locked -- -D warnings   # 1 min
cargo test --workspace --locked                                  # 2 min
cargo deny --locked check --deny advisory-not-detected advisories bans   # a few seconds
```

- `cargo test` prints the tests it left out as `ignored`. They need a Postgres database for a local homeserver,
  and they are the ones that sign in and write to it. The `core` workflow runs them (`cargo test --workspace --locked -- --include-ignored`), or see
  [core/README.md](../../../core/README.md#build-and-test).
- It does not prove that the Kotlin side still compiles. After a change to an exported function, run a
  Kotlin test too.
- For Maven libraries, the `gradle-advisories` workflow runs
  `./gradlew :androidApp:listShippedLibraries` and
  `python3 -I scripts/ci/gradle-advisories.py androidApp/build/shippedLibraries/libraries.txt`.

## Scripts and CI

Most scripts in `scripts/ci/` and `scripts/release/` have a self-check beside them, named `<script>-check.py`:

```sh
python3 -I scripts/ci/emulator-lib-check.py    # 11 s; most take 1 s
python3 -I scripts/ci/cache-keys-check.py      # the rules every workflow must keep
```

- The step "release and CI tools" of the `build` job in `.github/workflows/android.yml` lists them all.
- They run against a fake phone or a made-up result. Only the CI job itself proves the emulator part.

## Docs

```sh
python3 -I .agents/skills/verify/check-links.py   # 1 s: relative links, #anchors, decision duplicates
```

- The `build` job runs `check-links.py` and `scripts/ci/check-links-check.py` (for links, `#anchors`,
  and duplicate decisions or section headings in `docs/decisions/*.md`), not prose accuracy. Compare
  each number, name and quoted text with the code.
- Check that you wrote it in the right file: [Where to write what](../../../AGENTS.md#where-to-write-what).

## The full gate

```sh
./gradlew ktlintFormat check verifyRoborazziDirectDebug
```

- It has all unit and screenshot tests, Android lint and ktlint. The `build` job runs the same tasks
  (without the format); the `apk` job builds the debug APK in parallel.
- Only want the formatting? `./gradlew ktlintCheck` takes 2 min the first time, then seconds.

## See the real app

With a phone or an emulator connected:

```sh
./gradlew installDirectDebug                                           # needs the NDK and cargo-ndk
bash scripts/ci/emulator-smoke.sh <debug APK> <folder for the output>   # what CI runs first
```

Without one, push the branch and let CI do it. Every run of `android.yml` keeps the debug APK and the
screenshots of the real map:

```sh
gh run download <run id> -n emulator-smoke-smoke-offline-api35 -D smoke-offline
gh run download <run id> -n emulator-smoke-search-place-api35 -D search-place
gh run download <run id> -n emulator-smoke-sign-in-pois-api35 -D sign-in-pois
gh run download <run id> -n pubky-maps-debug-apk -D apk
```

Open the PNGs of the area you changed (`smoke/`, `links/`, `search/`, `place/`, `pubky-pois/`,
`offline/`, `sign-in/`) at full size, and compare them with those of main's last run. For a map change,
look at light, dark and satellite.

| Job | Time | Proves | Does not prove |
| --- | --- | --- | --- |
| `build` | ~20 min | Unit tests, lint, screenshots, and CI tool self-checks | The debug APK builds or anything about the real map |
| `apk` | ~7 min | The debug APK builds and packages with the Rust core | Unit tests, lint, screenshots, or anything about the real map |
| `emulator-smoke` | ~16 min per part (3 parts) | The app starts, draws a map, and its main paths work on Android 15 | That the map looks right, speed on a phone, other Android versions |
| `synonym-blocked` | 10 min | The app works with every Synonym host blocked | Other servers failing, except the map styles |
| `frame-timing` | ~26 min per part (2 parts; branches: map, theme, benchmark, Gradle, workflow changes; nightly on `main`) | No main path got clearly slower | The speed of the map's own drawing |
| `region-pack` | Only when the region code or what it hangs on changed | Regions download, draw and are searched in flight mode | Every country's pack |
| `update-probe` | 5 min | A signed update installs, a tampered one is refused | The release itself: `release.yml` checks what it published |

What each test does step by step: [Development](../../../docs/development.md#emulator-tests-in-ci).

## Traps

- **Green does not mean it looks right.** The tests look for texts and count colours. A map with every label in the
  wrong colour can pass.
- **A missing text can be a layout shift.** The screen reader the tests use leaves out rows below the screen's edge.
  Compare the screenshot with main's before you call it a flake.
- **An emulator check cannot read a `stateDescription`.** Check a text, a content description or pixels.
- **A run is about the main it was merged with.** After main moved, use "Re-run all jobs"; "Re-run failed jobs"
  keeps the old main.
- **A map source that works in one place can fail in the next.** Ask it at its lowest and highest zoom, at a
  border and on another continent, and look at the tiles: a server can answer 200 with a blank picture.

## Say what you did

In the pull request, list what you ran and its result, what you looked at, and what you did not check.
