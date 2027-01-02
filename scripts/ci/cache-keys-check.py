#!/usr/bin/env python3
"""Checks that each Gradle and cargo cache of CI is saved by one job only, and that the job running
the tests caches what the tests download. CI: android.yml, build job.

A cache is saved once per key, by the first job that finishes with a miss; a job that hits the key
later gets only what that first job downloaded. When the build job (check: ktlint, lint, tests)
shared its Gradle key with update-apks (release APKs only), update-apks often saved first, and every
later build fetched ktlint, lint and the test libraries from Maven Central again, where GitHub's
runners get "429 Too Many Requests". So:
- a step that saves a Gradle cache (actions/cache) uses a key that starts with gradle-<workflow>-<job>-;
  other jobs read it with actions/cache/restore;
- a cargo cache name (rust-android cache-key, rust-cache shared-key) is saved by one job; others read
  it with save: false / save-if: false;
- cargo-ndk is installed only by .github/actions/rust-android, which puts its version into the cargo
  cache's name: the cache keeps ~/.cargo/bin and a key that is found is never saved again, so under a
  name without the version a new cargo-ndk was built again in every run. A job reads a cache of that
  action through the action too, since rust-cache with the bare name would never find it;
- the action itself names its cache <cache-key>-cargo-ndk-<version>, keeps ~/.cargo/bin, saves it
  only as its save input says and only with android on, writes the version for every job and
  installs cargo-ndk at that same version whenever android is on;
- a job that runs the Robolectric tests (gradlew check or test...) caches the Android jars Robolectric
  downloads into ~/.m2;
- that cache's key hashes the Robolectric version (gradle/libs.versions.toml) and the Android version
  the tests run (robolectric.properties), so a new jar gets a new key instead of being downloaded on
  every run under an old one; it has no restore key, which would carry every older jar into each new
  key;
- no test asks Robolectric for another Android version than robolectric.properties (@Config sdk,
  minSdk, maxSdk), and no other robolectric.properties exists, since the key would not see either;
- the job that saves a Gradle cache runs `./gradlew downloadDependencies`
  (gradle/download-dependencies.gradle.kts) in a step that is tried again after a pause (a `for`
  loop with `sleep`), before any step that runs check or the tests: a 429 inside check failed the
  job, and the emulator tests resolve libraries check never does;
- a job that runs an emulator test through Gradle (connected...AndroidTest, generate...Profile),
  also from a scripts/ci/*.sh it runs, downloads them the same way and runs that test with
  --offline, so a library the test would fetch fails every run, not only a busy one;
- a job that restores a Gradle cache (`actions/cache/restore`) and runs Gradle (except
  `gradle-advisories.yml`) runs every Gradle call through `scripts/ci/gradle-offline-first.sh`
  (except `./gradlew --version`, `./gradlew --stop`, or `--offline` as a line's only Gradle call),
  gives the restore step an `id`, and passes `steps.<id>.outputs.cache-hit` via `GRADLE_CACHE_HIT`
  in the step's `env:`.

Usage: cache-keys-check.py [workflow.yml ...]   (default: every file in .github/workflows)
"""
import re
import sys
from pathlib import Path

ROBOLECTRIC_JARS = "~/.m2/repository/org/robolectric"
ROBOLECTRIC_PROPERTIES = "androidApp/src/test/resources/robolectric.properties"
ROBOLECTRIC_KEY_FILES = ("gradle/libs.versions.toml", ROBOLECTRIC_PROPERTIES)
TEST_SOURCES = ("androidApp/src/test*/**/*.kt", "androidApp/src/test*/**/*.java")
OFFLINE_FIRST = "scripts/ci/gradle-offline-first.sh"
COMMENT = r"(?:[ \t]+#.*)?"


def unquote(text):
    text = text.strip()
    if len(text) >= 2 and text[0] == text[-1] and text[0] in "'\"":
        return text[1:-1]
    return text


def jobs(text):
    """(job id, job text) of a workflow: the keys one level under `jobs:`."""
    m = re.search(rf"(?m)^jobs:{COMMENT}[ \t]*\n", text)
    if not m:
        return []
    body = text[m.end():]
    end = re.search(r"(?m)^[^\s#]", body)
    if end:
        body = body[:end.start()]
    first = re.search(r"(?m)^([ \t]+)[A-Za-z0-9_-]+:", body)
    if not first:
        return []
    indent = re.escape(first.group(1))
    parts = re.split(rf"(?m)^{indent}([A-Za-z0-9_-]+):{COMMENT}[ \t]*$", body)
    return list(zip(parts[1::2], parts[2::2]))


def steps(job_text):
    """The text of each step of a job, at whatever indentation its `steps:` list uses."""
    m = re.search(rf"(?m)^([ \t]*)steps:{COMMENT}[ \t]*\n", job_text)
    if not m:
        return []
    body = job_text[m.end():]
    first = re.search(r"(?m)^([ \t]*)- ", body)
    if not first:
        return []
    return re.split(rf"(?m)^{re.escape(first.group(1))}- ", body)[1:]


def field(step, name):
    """The value of `name:` in a step: one line, or the lines of a block scalar (|, |-, >, ...)."""
    m = re.search(rf"(?m)^([ \t]*){re.escape(name)}:[ \t]*(.*?){COMMENT}[ \t]*$", step)
    if not m:
        return []
    head = m.group(2)
    if head and head[0] not in "|>":
        return [unquote(head)]
    lines = []
    for line in step[m.end():].split("\n")[1:]:
        if line.strip() and len(line) - len(line.lstrip()) <= len(m.group(1)):
            break
        if line.strip():
            lines.append(unquote(line))
    return lines


def value(step, name):
    lines = field(step, name)
    return lines[0] if lines else None


def uncommented(text):
    """The text without its comment lines (a line whose first character other than a space is #)."""
    return re.sub(r"(?m)^[ \t]*#.*\n?", "", text)


def env_lines(step):
    """Lines inside a step's `env:` mapping."""
    m = re.search(rf"(?m)^([ \t]*)env:{COMMENT}[ \t]*\n", step)
    if not m:
        return []
    base = len(m.group(1))
    child = None
    lines = []
    for line in step[m.end():].split("\n"):
        if not line.strip():
            continue
        indent = len(line) - len(line.lstrip())
        if indent <= base:
            break
        if m.start() == 0:
            if child is None:
                if re.match(r"^[ \t]*(?:name|if|id|uses|with|run|shell|working-directory):", line):
                    break
                child = indent
            elif indent < child:
                break
        lines.append(line)
    return lines


def gradle_tasks(job_text, scripts=None):
    """The arguments of every ./gradlew or gradle-offline-first.sh command in a job's run steps,
    continuation lines joined, and in each script of `scripts` ({path: text}) that the job names."""
    job_text = uncommented(job_text)
    texts = [job_text] + [uncommented(text) for path, text in sorted((scripts or {}).items()) if path in job_text]
    joined = re.sub(r"\\[ \t]*\n", " ", "\n".join(texts))
    return [re.sub(r"#.*", "", m) for m in re.findall(rf"(?:\./gradlew|{re.escape(OFFLINE_FIRST)})\b([^\n]*)", joined)]


EMULATOR_TEST = r"(?<![\w-])(:?[\w-]+:)*(connected\w*AndroidTest|generate\w*BaselineProfile)(?![\w-])"
TESTS = r"(?<![\w:-])(:?[\w-]+:)*(check|test\w*)(?![\w-])"


def downloads(job_steps):
    """(index of the step that runs ./gradlew downloadDependencies in a loop with a pause or via
    gradle-offline-first.sh, or None, index of the first other step that runs check or tests, or None)."""
    retried = tests = None
    for i, step in enumerate(job_steps):
        step = uncommented(step)
        commands = gradle_tasks(step)
        joined = re.sub(r"\\[ \t]*\n", " ", step)
        if retried is None and (
            (any(re.search(r"(?<![\w:-])downloadDependencies(?![\w-])", c) for c in commands)
             and re.search(r"\bfor\b.*\bdo\b", step, re.S) and re.search(r"\bsleep\b", step))
            or re.search(rf"{re.escape(OFFLINE_FIRST)}[^\n]*\bdownloadDependencies\b", joined)
        ):
            retried = i
        if tests is None and any(re.search(TESTS, c) for c in commands):
            tests = i
    return retried, tests


# cargo, a +toolchain or flags (also with a value: --config x, --color always), install or binstall.
CARGO_INSTALL = (r"(?:\bcargo(?:[ \t]+(?:\+\S+|-\S+(?:[ \t]+[^\s-]\S*)?))*[ \t]+b?install|\bcargo-binstall)\b"
                 r"[^\n]*(?<![\w-])cargo-ndk(?![\w-])")
NDK_CACHE_NAME = r"-cargo-ndk-.+$"


def installs_cargo_ndk(job_text, scripts=None):
    """Whether a job installs cargo-ndk (cargo install or binstall, also with a +toolchain or flags
    before the command, an install action's tool list on one line or several), also from a
    scripts/ci/*.sh it runs, or an action's crate: cargo-ndk."""
    job_text = uncommented(job_text)
    texts = [job_text] + [uncommented(text) for path, text in sorted((scripts or {}).items()) if path in job_text]
    joined = re.sub(r"\\[ \t]*\n", " ", "\n".join(texts))
    tools = [tool for step in steps(job_text) for name in ("tool", "crate") for line in field(step, name)
             for tool in re.split(r"[\s,]+", line)]
    return bool(re.search(CARGO_INSTALL, joined)
                or any(re.sub(r"@.*", "", tool) == "cargo-ndk" for tool in tools))


ACTION = ".github/actions/rust-android/action.yml"
ACTION_KEY = "${{ inputs.cache-key }}-cargo-ndk-${{ steps.cargo-ndk.outputs.version }}"
ACTION_VERSION = "${{ steps.cargo-ndk.outputs.version }}"
ACTION_SAVE = "${{ inputs.save == 'true' && inputs.android == 'true' }}"
ACTION_ANDROID = "inputs.android == 'true'"


def condition(text):
    """An `if:` condition as GitHub reads it: without ${{ }}, double quotes as single, one space."""
    text = re.sub(r"^\$\{\{(.*)\}\}$", r"\1", (text or "").strip())
    return re.sub(r"\s+", " ", text.replace('"', "'")).strip()


def action_problems(text):
    """Problems with .github/actions/rust-android (its text, or None when it is missing): the cargo
    cache it reads and saves must be named <cache-key>-cargo-ndk-<version>, keep ~/.cargo/bin and be
    saved only as its save input says and only with the Android tools, and cargo-ndk must be
    installed at that same version whenever the job builds for Android."""
    if text is None:
        return [f"{ACTION}: missing"]
    problems = []
    action_steps = steps(text)
    caches = [step for step in action_steps if "Swatinem/rust-cache@" in (value(step, "uses") or "")]
    if len(caches) != 1:
        problems.append(f"{ACTION}: {len(caches)} rust-cache steps, not one")
    for step in caches:
        if value(step, "shared-key") != ACTION_KEY:
            problems.append(f"{ACTION}: the cargo cache is named {value(step, 'shared-key')!r}, not {ACTION_KEY!r}")
        if (value(step, "cache-bin") or "").lower() != "true":
            problems.append(f"{ACTION}: the cargo cache does not say it keeps ~/.cargo/bin (cache-bin: true)")
        if value(step, "if"):
            problems.append(f"{ACTION}: the cargo cache is read only if {value(step, 'if')}")
        if re.sub(r"\s+", " ", value(step, "save-if") or "") != ACTION_SAVE:
            problems.append(f"{ACTION}: the cargo cache is not saved only as the save input says and with "
                            f"cargo-ndk (save-if: {ACTION_SAVE})")
    versions = [step for step in action_steps if value(step, "id") == "cargo-ndk"]
    for step in versions:
        # Without its output every job, Android or not, would read a cache named <cache-key>-cargo-ndk-.
        if value(step, "if"):
            problems.append(f"{ACTION}: the cargo-ndk version is written only if {value(step, 'if')}")
    if not any(re.search(r"\bversion=\d+\.\d+\.\d+\b", " ".join(field(step, "run"))) for step in versions):
        problems.append(f"{ACTION}: no step with id cargo-ndk writes version=<x.y.z> to its outputs")
    # Each command of a step's run lines (comments left out), split at ; && || | and line ends.
    commands = [(step, command) for step in action_steps
                for command in re.split(r"\|\||&&|[;|\n]", re.sub(r"\\[ \t]*\n", " ", uncommented("\n".join(field(step, "run")) + "\n")))
                if re.search(CARGO_INSTALL, command)]
    if not commands:
        problems.append(f"{ACTION}: does not install cargo-ndk")
    for step in dict.fromkeys(step for step, _ in commands):
        if (condition(value(step, "if")) or ACTION_ANDROID) != ACTION_ANDROID:
            problems.append(f"{ACTION}: cargo-ndk is installed only if {value(step, 'if')}, not whenever {ACTION_ANDROID}")
    for step, command in commands:
        # --version "$VERSION" with VERSION: ${{ steps.cargo-ndk.outputs.version }}, or that output itself.
        version = re.search(r"--version[ \t=]+[\"']?(\$\{\{[^}]*\}\}|\$\{?(\w+)\}?|[^\s\"']+)", command)
        given = version and re.sub(r"\s+", " ", version.group(1))
        named = version and version.group(2) and value(step, version.group(2)) == ACTION_VERSION
        if given != ACTION_VERSION and not named:
            problems.append(f"{ACTION}: installs cargo-ndk at another version than its cargo cache's name: {command.strip()}")
    return problems


def check(workflows, scripts=None):
    """Problems found in {workflow name: text}, with the scripts/ci/*.sh the jobs run ({path: text})."""
    problems = []
    cargo = {}
    android_caches = set()
    direct_caches = []
    for workflow, text in workflows.items():
        for job, job_text in jobs(text):
            where = f"{workflow}.yml job {job}"
            runs_tests = any(re.search(TESTS, args) for args in gradle_tasks(job_text))
            retried, tests = downloads(steps(job_text))
            emulator = [args for args in gradle_tasks(job_text, scripts) if re.search(EMULATOR_TEST, args)]
            if emulator and retried is None:
                problems.append(f"{where}: runs an emulator test but no step downloads its libraries "
                                "(./gradlew downloadDependencies, tried again after a pause)")
            for args in emulator:
                if not re.search(r"(?<!\S)--offline(?!\S)", args):
                    problems.append(f"{where}: runs an emulator test without --offline: ./gradlew{args}")
            saves_gradle = False
            restores_gradle = []
            restores_gradle_missing_id = False
            cached = []
            if installs_cargo_ndk(job_text, scripts):
                problems.append(f"{where}: installs cargo-ndk itself; use ./.github/actions/rust-android, "
                                "whose cargo cache name carries the cargo-ndk version")
            for step in steps(job_text):
                uses = value(step, "uses") or ""
                saves = (value(step, "save") or value(step, "save-if") or "true").lower() != "false"
                # The action saves nothing for a job that has no Android tools (android: false); an
                # android input from an expression counts as on, so the job still counts as a saver.
                if "./.github/actions/rust-android" in uses and (value(step, "android") or "").lower() == "false":
                    saves = False
                if re.search(r"actions/cache(/save|/restore)?@", uses):
                    paths = field(step, "path")
                    if any(ROBOLECTRIC_JARS.startswith(p.rstrip("/")) for p in paths):
                        key = " ".join(field(step, "key"))
                        for name in ROBOLECTRIC_KEY_FILES:
                            if not re.search(rf"hashFiles\([^)]*['\"]{re.escape(name)}['\"]", key):
                                problems.append(f"{where}: the Robolectric cache key does not hash {name}: {key}")
                        if field(step, "restore-keys"):
                            problems.append(f"{where}: the Robolectric cache has restore keys")
                if re.search(r"actions/cache(/save)?@", uses):
                    paths = field(step, "path")
                    cached += paths
                    if any(".gradle" in p for p in paths):
                        saves_gradle = True
                        prefix = f"gradle-{workflow}-{job}-"
                        key = value(step, "key") or ""
                        if not key.startswith(prefix):
                            problems.append(f"{where}: saves the Gradle cache {key!r}, whose key does not start with {prefix!r}")
                        restore = field(step, "restore-keys")
                        if restore and restore[0] != prefix:
                            problems.append(f"{where}: the first restore key {restore[0]!r} is not {prefix!r}")
                elif "actions/cache/restore@" in uses:
                    paths = field(step, "path")
                    cached += paths
                    if any(".gradle" in p for p in paths):
                        rid = value(step, "id")
                        if rid:
                            restores_gradle.append(rid)
                        else:
                            restores_gradle_missing_id = True
                name = None
                if "./.github/actions/rust-android" in uses:
                    name = value(step, "cache-key")
                    if name:
                        android_caches.add(name)
                elif "Swatinem/rust-cache@" in uses:
                    # Without shared-key, rust-cache names the cache after the job: no other job's.
                    name = value(step, "shared-key")
                    if name:
                        direct_caches.append((name, where))
                if name and saves:
                    cargo.setdefault(name, []).append(where)
            if runs_tests and not any(ROBOLECTRIC_JARS.startswith(p.rstrip("/")) for p in cached):
                problems.append(f"{where}: runs the tests but does not cache {ROBOLECTRIC_JARS}")
            if saves_gradle and retried is None:
                problems.append(f"{where}: saves the Gradle cache but no step downloads the libraries "
                                "(./gradlew downloadDependencies, tried again after a pause)")
            elif saves_gradle and tests is not None and tests < retried:
                problems.append(f"{where}: runs check or the tests before it downloads the libraries")
            if (restores_gradle or restores_gradle_missing_id) and workflow != "gradle-advisories":
                job_steps = steps(job_text)
                if restores_gradle_missing_id and any(gradle_tasks(s) for s in job_steps):
                    problems.append(f"{where}: restores the Gradle cache without an id to check cache-hit")
                for step in job_steps:
                    run_text = uncommented("\n".join(field(step, "run")))
                    for line in re.sub(r"\\[ \t]*\n", " ", run_text).splitlines():
                        stripped = re.sub(r"(?:^|[ \t])#.*", "", line).strip()
                        gradlew_calls = re.findall(r"\./gradlew\b", stripped)
                        if not gradlew_calls:
                            continue
                        gradle_calls = re.findall(rf"(?:\./gradlew|{re.escape(OFFLINE_FIRST)})\b", stripped)
                        parts = [p.strip() for p in re.split(r"\|\||&&|[;|]", stripped) if re.search(r"\./gradlew\b", p)]
                        if not (
                            len(gradle_calls) == 1
                            and len(parts) == 1
                            and (
                                stripped in ("./gradlew --version", "./gradlew --stop", "./gradlew --version && break")
                                or re.search(r"(?<!\S)--offline(?!\S)", parts[0])
                            )
                        ):
                            problems.append(
                                f"{where}: runs Gradle directly without {OFFLINE_FIRST} "
                                f"(--version, --stop, or --offline as the line's only Gradle call): {stripped}"
                            )
                    if OFFLINE_FIRST in run_text and restores_gradle:
                        env_text = uncommented("\n".join(env_lines(step)))
                        has_hit = any(
                            re.search(
                                rf"(?m)^[ \t]*GRADLE_CACHE_HIT:[ \t]*[\"']?\$\{{\{{[ \t]*steps\.{re.escape(rid)}\.outputs\.cache-hit[ \t]*\}}\}}[\"' ]*{COMMENT}[ \t]*$",
                                env_text,
                            )
                            for rid in restores_gradle
                        )
                        if not has_hit:
                            problems.append(
                                f"{where}: runs {OFFLINE_FIRST} without passing GRADLE_CACHE_HIT "
                                "from steps.<id>.outputs.cache-hit in env:"
                            )
    for name, users in list(cargo.items()):
        # The action saves under <cache-key>-cargo-ndk-<version>: a direct save of that name is the same cache.
        base = re.sub(NDK_CACHE_NAME, "", name)
        if base != name and base in android_caches:
            cargo.setdefault(base, []).extend(users)
            del cargo[name]
    for name, users in sorted(cargo.items()):
        if len(users) > 1:
            problems.append(f"the cargo cache {name!r} is saved by {', '.join(users)}")
    for name, where in direct_caches:
        if name in android_caches or re.sub(NDK_CACHE_NAME, "", name) in android_caches:
            problems.append(f"{where}: reads the cargo cache {name!r} with rust-cache, without the cargo-ndk "
                            "version ./.github/actions/rust-android adds to its name")
    return problems


def config_blocks(text):
    """The argument text of each @Config(...) annotation in a Kotlin or Java file, string literals
    blanked so that a parenthesis inside one does not end the annotation."""
    text = re.sub(r'"(?:[^"\\\n]|\\.)*"', '""', text)
    blocks = []
    for m in re.finditer(r"@(?:org\.robolectric\.annotation\.)?Config\s*\(", text):
        depth, i = 1, m.end()
        while i < len(text) and depth:
            depth += {"(": 1, ")": -1}.get(text[i], 0)
            i += 1
        blocks.append(text[m.end():i - 1])
    return blocks


def sdk_problems(properties, sources, others=()):
    """Problems with the Android version of the Robolectric tests: robolectric.properties text,
    {path: Kotlin or Java text} of the tests and the paths of any other robolectric.properties."""
    problems = [f"{other}: sets Robolectric options outside {ROBOLECTRIC_PROPERTIES}, which the cache key does not hash"
                for other in others]
    m = re.search(r"(?m)^[ \t]*sdk[ \t]*[=: \t][ \t]*(\d+(?:[ \t]*,[ \t]*\d+)*)[ \t]*\r?$", properties or "")
    if not m:
        return problems + [f"{ROBOLECTRIC_PROPERTIES}: no sdk=<number> line"]
    sdk = m.group(1).replace(" ", "").replace("\t", "")
    allowed = set(sdk.split(","))
    for path, text in sorted(sources.items()):
        for block in config_blocks(text):
            for name, values in re.findall(r"\b(sdk|minSdk|maxSdk)\s*=\s*(\[[^\]]*\]|intArrayOf\([^)]*\)|[\w.]+)", block):
                found = re.findall(r"[\w.]+", re.sub(r"^intArrayOf", "", values))
                if not found or not set(found) <= allowed:
                    problems.append(f"{path}: @Config {name} = {values} is not sdk={sdk} of {ROBOLECTRIC_PROPERTIES}")
    return problems


SHARED = """on: push
jobs:
  build:
    steps:
      - uses: ./.github/actions/rust-android
        with:
          cache-key: android-app
      - uses: actions/cache@v6
        with:
          path: |
            ~/.gradle/caches/modules-2
          key: gradle-${{ hashFiles('x') }}
          restore-keys: gradle-
      - uses: actions/cache@v6
        with:
          path: ~/.m2/repository/org/robolectric
          key: robolectric-${{ hashFiles('gradle/libs.versions.toml') }}
          restore-keys: robolectric-
      - run: ./gradlew --continue check
      - run: |
          for i in 1 2 3; do
            ./gradlew downloadDependencies && break
            sleep 60
          done
  release: # the release APKs
    steps:
    - name: cargo
      uses: ./.github/actions/rust-android
      with:
        cache-key: "android-app"
    - name: gradle
      uses: actions/cache@v6
      with:
        path: |-
          ~/.gradle/caches/modules-2
        key: >-
          gradle-${{ hashFiles('x') }}
    - uses: actions/cache/restore@v6
      with:
        path: ~/.m2/repository/org/robolectric
        key: r-${{ hashFiles('gradle/libs.versions.toml', 'androidApp/src/test/resources/robolectric.properties') }}
        restore-keys: r-
  restore_no_id:
    steps:
      - uses: actions/cache/restore@v6
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: bash scripts/ci/gradle-offline-first.sh assembleRelease
  restore_direct_gradlew:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: ./gradlew assembleRelease && ./gradlew --offline --stop
  restore_version_chained:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: ./gradlew --version && ./gradlew assembleRelease
  restore_offline_chained:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: ./gradlew --offline assembleRelease || ./gradlew assembleRelease
  restore_inline_cache_hit:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: |
          GRADLE_CACHE_HIT=${{ steps.gradle-cache.outputs.cache-hit }}
          bash scripts/ci/gradle-offline-first.sh assembleRelease
  restore_inline_prefix:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: GRADLE_CACHE_HIT=${{ steps.gradle-cache.outputs.cache-hit }} bash scripts/ci/gradle-offline-first.sh assembleRelease
  restore_no_cache_hit:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: bash scripts/ci/gradle-offline-first.sh assembleRelease
  restore_wrong_var:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - env:
          HIT: ${{ steps.gradle-cache.outputs.cache-hit }}
        run: bash scripts/ci/gradle-offline-first.sh assembleRelease
  restore_offline_first_tests:
    steps:
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - env:
          GRADLE_CACHE_HIT: ${{ steps.gradle-cache.outputs.cache-hit }}
        run: bash scripts/ci/gradle-offline-first.sh :androidApp:testDirectDebugUnitTest
  tests:
    steps:
      - run: |
          ./gradlew \\
            :androidApp:testDirectDebugUnitTest
  bench:
    strategy:
      matrix:
        include:
          - run: ./gradlew :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest
    steps:
      # for i in 1 2; do ./gradlew downloadDependencies && break; sleep 60; done
      - run: ./gradlew downloadDependencies assembleRelease
      - uses: emulator-runner@v2
        with:
          script: ${{ matrix.run }}
  frames:
    steps:
      - run: |
          for i in 1 2; do ./gradlew downloadDependencies && break; sleep 60; done
      - run: scripts/ci/f.sh out
  core:
    steps:
      - uses: Swatinem/rust-cache@v2
        with:
          shared-key: android-app
          save-if: false
      - name: cargo-ndk
        run: |
          cargo install --locked \\
            cargo-ndk --version 4.1.2
  core2:
    steps:
      - uses: Swatinem/rust-cache@v2
        with:
          shared-key: android-app-cargo-ndk-4.1.2
  ndk1:
    steps:
      - uses: taiki-e/install-action@v2
        with:
          tool: cargo-nextest, cargo-ndk
  ndk2:
    steps:
      - run: cargo binstall -y cargo-ndk
  ndk3:
    steps:
      - run: scripts/ci/ndk.sh
  ndk4:
    steps:
      - uses: taiki-e/install-action@v2
        with:
          tool: |
            cargo-nextest
            cargo-ndk@4.1.2
  ndk5:
    steps:
      - run: cargo +stable install --locked cargo-ndk
  ndk6:
    steps:
      - run: cargo-binstall --no-confirm cargo-ndk@4.1.2
  ndk7:
    steps:
      - run: cargo --config net.retry=5 install cargo-ndk
  ndk8:
    steps:
      - uses: baptiste0928/cargo-install@v3
        with:
          crate: cargo-ndk
  core3:
    steps:
      - uses: Swatinem/rust-cache@v2
        with:
          shared-key: android-app-cargo-ndk-4.1.2-rc.1
          save-if: false
"""

OWN = """on: push
jobs: # one saver per cache
  build:
    steps:
      - uses: actions/cache@v6
        with:
          path: |
            ~/.gradle/caches/modules-2
          key: "gradle-a-build-${{ hashFiles('x') }}"
          restore-keys: |
            gradle-a-build-
            gradle-
      - uses: actions/cache@v6
        with:
          path: ~/.m2/repository
          key: >-
            m2-${{ hashFiles('gradle/libs.versions.toml',
            'androidApp/src/test/resources/robolectric.properties') }}
      - name: libraries
        run: |
          for i in 1 2 3; do
            ./gradlew downloadDependencies && break
            [ "$i" = 3 ] && exit 1
            sleep $((i * 60))
          done
      - run: ./gradlew --continue check verifyRoborazziDirectDebug  # all of it
      - uses: Swatinem/rust-cache@v2
        with:
          shared-key: core-host
      # Without shared-key, the cache is named after the job.
      - uses: Swatinem/rust-cache@v2
      - uses: taiki-e/install-action@v2
        with:
          tool: >-
            cargo-nextest
            cargo-ndk-ish
      - run: cargo -q install cargo-nextest
  release:
    steps:
      - uses: ./.github/actions/rust-android
        with:
          cache-key: android-app
          save: false
      # cargo install cargo-ndk runs in the action
      - uses: Swatinem/rust-cache@v2
        with:
          shared-key: core-host
          save-if: 'false'
      - uses: actions/cache/restore@v6
        id: gradle-cache
        with:
          path: |
            ~/.gradle/caches/modules-2
          key: gradle-a-build-${{ hashFiles('x') }}
      - run: ./gradlew --version
      - env:
          GRADLE_CACHE_HIT: ${{ steps.gradle-cache.outputs.cache-hit }}
        run: |
          bash scripts/ci/gradle-offline-first.sh assembleRelease -Pnot-a-check=1
          ./gradlew --offline --stop
  apk:
    steps:
      - uses: ./.github/actions/rust-android
        with:
          cache-key: android-app
  # Leaves save on, but the action saves nothing without the Android tools: apk stays the one saver.
  host:
    steps:
      - uses: ./.github/actions/rust-android
        with:
          cache-key: android-app
          android: "false"
  bench:
    strategy:
      matrix:
        include:
          - run: >-
              ./gradlew --offline :androidApp:generateDirectReleaseBaselineProfile
    steps:
      - run: |
          for i in 1 2; do
            ./gradlew downloadDependencies $TASKS && break
            sleep 60
          done
      - uses: emulator-runner@v2
        with:
          script: ${{ matrix.run }}
  frames:
    steps:
      - run: |
          for i in 1 2; do ./gradlew downloadDependencies && break; sleep 60; done
      # ./gradlew :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest runs in the script
      - run: scripts/ci/f.sh out
"""

SCRIPTS = {"scripts/ci/f.sh": "(cd x && ./gradlew :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest \\\n"
                              "    -Pa=b) || status=$?\n",
           "scripts/ci/ndk.sh": "set -e\ncargo install cargo-ndk\n"}
OFFLINE = {"scripts/ci/f.sh": "(cd x && ./gradlew --offline :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest \\\n"
                              "    -Pa=b) || status=$?\n"}


ACTION_FIXTURE = """name: Rust for the Android build
runs:
  using: composite
  steps:
    - id: cargo-ndk
      shell: bash
      run: echo "version=4.1.2" >> "$GITHUB_OUTPUT"
    - uses: dtolnay/rust-toolchain@stable
    - uses: Swatinem/rust-cache@v2
      with:
        shared-key: ${{ inputs.cache-key }}-cargo-ndk-${{ steps.cargo-ndk.outputs.version }}
        cache-bin: true
        save-if: ${{ inputs.save == 'true' && inputs.android == 'true' }}
    - name: cargo-ndk
      if: inputs.android == 'true'
      shell: bash
      env:
        VERSION: ${{ steps.cargo-ndk.outputs.version }}
      run: |
        # Installs cargo-ndk only when the cached one is another version.
        [ "$(cargo-ndk --version 2>/dev/null || true)" = "cargo-ndk $VERSION" ] || cargo install cargo-ndk --locked --force --version "$VERSION"
"""

# (a change to ACTION_FIXTURE, the start of the problem it must give, or None when it is fine)
ACTION_CHANGES = [
    (("-cargo-ndk-${{ steps.cargo-ndk.outputs.version }}", ""), "the cargo cache is named"),
    (("cache-bin: true", "cache-bin: false"), "the cargo cache does not say it keeps"),
    (("        cache-bin: true\n", ""), "the cargo cache does not say it keeps"),
    (("    - uses: Swatinem/rust-cache@v2\n", "    - uses: Swatinem/rust-cache@v2\n      if: inputs.android == 'true'\n"),
     "the cargo cache is read only if"),
    (("save-if: ${{ inputs.save == 'true' && inputs.android == 'true' }}", "save-if: true"),
     "the cargo cache is not saved only as"),
    (("save-if: ${{ inputs.save == 'true' && inputs.android == 'true' }}", "save-if: ${{ inputs.save }}"),
     "the cargo cache is not saved only as"),
    (("save-if: ${{ inputs.save == 'true' && inputs.android == 'true' }}",
      "save-if: ${{ inputs.save == 'true'  &&  inputs.android == 'true' }}"), None),
    (("    - id: cargo-ndk\n", "    - id: cargo-ndk\n      if: inputs.android == 'true'\n"),
     "the cargo-ndk version is written only if"),
    (("      if: inputs.android == 'true'\n      shell: bash\n      env:",
      "      if: inputs.android == 'true' && inputs.save == 'true'\n      shell: bash\n      env:"),
     "cargo-ndk is installed only if"),
    (("      if: inputs.android == 'true'\n      shell: bash\n      env:", "      shell: bash\n      env:"), None),
    (("      if: inputs.android == 'true'\n      shell: bash\n      env:",
      "      if: ${{ inputs.android == \"true\" }}\n      shell: bash\n      env:"), None),
    (("--version \"$VERSION\"", "--version 4.1.3"), "installs cargo-ndk at another version"),
    (("VERSION: ${{ steps.cargo-ndk.outputs.version }}", "VERSION: 4.1.3"), "installs cargo-ndk at another version"),
    (("--version \"$VERSION\"", ""), "installs cargo-ndk at another version"),
    (("--version \"$VERSION\"", "--version \"$VERSION\" || cargo install cargo-ndk --locked"),
     "installs cargo-ndk at another version"),
    (("--force --version \"$VERSION\"", "--force; cargo-ndk --version \"$VERSION\""), "installs cargo-ndk at another version"),
    (("# Installs cargo-ndk only", "# A cargo install cargo-ndk only"), None),
    (("- id: cargo-ndk", "- id: ndk"), "no step with id cargo-ndk"),
    (("cargo install cargo-ndk", "cargo install cargo-make"), "does not install cargo-ndk"),
    (("--version \"$VERSION\"", "--version ${{ steps.cargo-ndk.outputs.version }}"), None),
    (("--version \"$VERSION\"", "--version=\"${VERSION}\""), None),
]


def self_check():
    """The check finds each problem in SHARED, written in several YAML forms, and none in OWN."""
    found = check({"a": SHARED}, SCRIPTS)
    failures = []
    for expected in ("a.yml job build: saves the Gradle cache", "a.yml job release: saves the Gradle cache",
                     "a.yml job build: the first restore key", "a.yml job tests: runs the tests but does not cache",
                     f"a.yml job build: the Robolectric cache key does not hash {ROBOLECTRIC_PROPERTIES}",
                     "a.yml job build: the Robolectric cache has restore keys",
                     "a.yml job release: the Robolectric cache has restore keys",
                     "the cargo cache 'android-app' is saved by a.yml job build, a.yml job release",
                     "a.yml job build: runs check or the tests before it downloads the libraries",
                     "a.yml job release: saves the Gradle cache but no step downloads the libraries",
                     "a.yml job bench: runs an emulator test but no step downloads its libraries",
                     "a.yml job bench: runs an emulator test without --offline: ./gradlew :baselineprofile:",
                     "a.yml job frames: runs an emulator test without --offline: ./gradlew :baselineprofile:",
                     "a.yml job core: installs cargo-ndk itself",
                     "a.yml job core: reads the cargo cache 'android-app' with rust-cache",
                     "a.yml job core2: reads the cargo cache 'android-app-cargo-ndk-4.1.2' with rust-cache",
                     "the cargo cache 'android-app' is saved by a.yml job build, a.yml job release, a.yml job core2",
                     "a.yml job ndk1: installs cargo-ndk itself", "a.yml job ndk2: installs cargo-ndk itself",
                     "a.yml job ndk3: installs cargo-ndk itself", "a.yml job ndk4: installs cargo-ndk itself",
                     "a.yml job ndk5: installs cargo-ndk itself", "a.yml job ndk6: installs cargo-ndk itself",
                     "a.yml job ndk7: installs cargo-ndk itself", "a.yml job ndk8: installs cargo-ndk itself",
                     "a.yml job core3: reads the cargo cache 'android-app-cargo-ndk-4.1.2-rc.1' with rust-cache",
                     "a.yml job restore_no_id: restores the Gradle cache without an id to check cache-hit",
                     "a.yml job restore_direct_gradlew: runs Gradle directly without scripts/ci/gradle-offline-first.sh",
                     "a.yml job restore_version_chained: runs Gradle directly without scripts/ci/gradle-offline-first.sh",
                     "a.yml job restore_offline_chained: runs Gradle directly without scripts/ci/gradle-offline-first.sh",
                     "a.yml job restore_inline_cache_hit: runs scripts/ci/gradle-offline-first.sh without passing GRADLE_CACHE_HIT",
                     "a.yml job restore_inline_prefix: runs scripts/ci/gradle-offline-first.sh without passing GRADLE_CACHE_HIT",
                     "a.yml job restore_no_cache_hit: runs scripts/ci/gradle-offline-first.sh without passing GRADLE_CACHE_HIT",
                     "a.yml job restore_wrong_var: runs scripts/ci/gradle-offline-first.sh without passing GRADLE_CACHE_HIT",
                     "a.yml job restore_offline_first_tests: runs the tests but does not cache"):
        if not any(expected in p for p in found):
            failures.append(f"self-check: not found: {expected} (found {found})")
    if len(found) != 34:
        failures.append(f"self-check: expected 34 problems, found {found}")
    wrong = check({"a": OWN}, OFFLINE)
    if wrong:
        failures.append(f"self-check: a correct workflow was refused: {wrong}")
    advisories_ok = check({"gradle-advisories": """on: schedule
jobs:
  advisories:
    steps:
      - uses: actions/cache/restore@v6
        with:
          path: ~/.gradle/caches/modules-2
          key: gradle-android-build-${{ hashFiles('x') }}
      - run: ./gradlew :androidApp:listShippedLibraries
"""})
    if advisories_ok:
        failures.append(f"self-check: gradle-advisories exception was refused: {advisories_ok}")
    if action_problems(ACTION_FIXTURE):
        failures.append(f"self-check: a correct action was refused: {action_problems(ACTION_FIXTURE)}")
    if action_problems(None) != [f"{ACTION}: missing"]:
        failures.append("self-check: a missing action was accepted")
    for (old, new), expected in ACTION_CHANGES:
        if old not in ACTION_FIXTURE:
            failures.append(f"self-check: {old!r} is not in ACTION_FIXTURE")
            continue
        found = [p.removeprefix(f"{ACTION}: ") for p in action_problems(ACTION_FIXTURE.replace(old, new))]
        if expected is None and found:
            failures.append(f"self-check: {old!r} -> {new!r} was refused: {found}")
        elif expected is not None and not any(p.startswith(expected) for p in found):
            failures.append(f"self-check: {old!r} -> {new!r} gave {found}, not {expected!r}")
    sources = {
        "A.kt": "@RunWith(X::class)\n@Config(qualifiers = \"w412dp-h915dp\", sdk = [36])\nclass A",
        "B.kt": "@Config(\n    sdk = [35],\n    qualifiers = q(\"x\"),\n)\nclass B",
        "C.kt": "@Config(minSdk = 34)\nclass C\n@Config(sdk = intArrayOf(36, 37))\nfun c() {}",
        "D.kt": "@Config(sdk = [Build.VERSION_CODES.BAKLAVA])\nclass D",
        "E.kt": "val sdk = [35]\n@Config(qualifiers = PHONE)\nclass E",
        "F.kt": "@org.robolectric.annotation.Config(qualifiers = \"a)b\", sdk = [35])\nclass F",
        "G.java": "@Config(sdk = 34)\nclass G {}",
    }
    found = sdk_problems("# tests\r\nsdk=36\r\n", sources, ["x/robolectric.properties"])
    expected = ["x/robolectric.properties: sets Robolectric options outside", "B.kt: @Config sdk = [35]",
                "C.kt: @Config minSdk = 34", "C.kt: @Config sdk = intArrayOf(36, 37)",
                "D.kt: @Config sdk = [Build.VERSION_CODES.BAKLAVA]", "F.kt: @Config sdk = [35]", "G.java: @Config sdk = 34"]
    found = [p if " is not " in p else p.split(" " + ROBOLECTRIC_PROPERTIES)[0] for p in found]
    if [p.split(" is not ")[0] for p in found] != expected:
        failures.append(f"self-check: Robolectric SDK problems {found}, expected {expected}")
    if sdk_problems("sdk=", {}) != [f"{ROBOLECTRIC_PROPERTIES}: no sdk=<number> line"]:
        failures.append("self-check: a robolectric.properties without an sdk was accepted")
    if sdk_problems("sdk = 35, 36", {"H.kt": "@Config(sdk = [35, 36])\nclass H"}):
        failures.append("self-check: tests on the SDKs of robolectric.properties were refused")
    return failures


def main(args):
    files = [Path(a) for a in args] or sorted(Path(".github/workflows").glob("*.yml"))
    properties = Path(ROBOLECTRIC_PROPERTIES)
    sources = {str(f): f.read_text() for pattern in TEST_SOURCES for f in sorted(Path(".").glob(pattern))}
    others = [str(f) for f in sorted(Path("androidApp/src").glob("**/robolectric.properties")) if f != properties]
    scripts = {str(f): f.read_text() for f in sorted(Path("scripts/ci").glob("*.sh"))}
    action = Path(ACTION)
    failures = (self_check() + check({f.stem: f.read_text() for f in files}, scripts)
                + action_problems(action.read_text() if action.exists() else None)
                + sdk_problems(properties.read_text() if properties.exists() else None, sources, others))
    for f in failures:
        print("FAIL " + f)
    if failures:
        return 1
    print(f"cache keys: ok ({len(files)} workflows)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
