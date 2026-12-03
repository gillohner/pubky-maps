#!/usr/bin/env python3
"""Checks scripts/ci/emulator_sdk.py: it installs the emulator action's packages, tries again after a
failed sdkmanager run (up to its tries, with the failed run's last lines in the job log), fails the
step when every try failed, and leaves the install to the action on a runner without sdkmanager. Also
checks that every job of .github/workflows that starts the emulator (android-emulator-runner) runs it
before its first emulator step, for the API level, target and arch that step starts.
CI: android.yml, build job.

Usage: emulator-sdk-check.py
"""
import contextlib
import importlib.util
import io
import os
import re
import stat
import sys
import tempfile
from pathlib import Path

here = Path(__file__).resolve().parent
root = here.parent.parent


def load(name, file):
    spec = importlib.util.spec_from_file_location(name, here / file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


emulator_sdk = load("emulator_sdk", "emulator_sdk.py")
workflow = load("cache_keys_check", "cache-keys-check.py")
failures = []
RUNNER = "reactivecircus/android-emulator-runner@"
STEP = "scripts/ci/emulator_sdk.py"


def expect(cond, what):
    if not cond:
        failures.append(what)


# The packages android-emulator-runner v2.38.0 installs for api-level 35, google_apis, x86_64.
expect(
    emulator_sdk.packages("35", "google_apis", "x86_64")
    == ["build-tools;37.0.0", "platform-tools", "platforms;android-35", "emulator", "system-images;android-35;google_apis;x86_64"],
    f"packages: {emulator_sdk.packages('35', 'google_apis', 'x86_64')}",
)


BROKEN = "\nWarning: An error occurred while preparing SDK package Android Emulator: Error on ZipFile unknown archive."
NOT_FOUND = "\nPackage system-images/android-35/google_apis/x86_64 not found."


class FakeSdkmanager:
    """sdkmanager whose install runs end, in turn, as "ok" (installed), "broken" (exit 1, a broken
    download) or "notfound" (exit 0, nothing installed)."""

    def __init__(self, ends):
        self.ends = list(ends)
        self.calls = []
        self.sleeps = []
        self.installed = False

    def run(self, args, stdin_text):
        self.calls.append((args, stdin_text))
        if "--licenses" in args:
            return 0, ""
        end = self.ends.pop(0)
        progress = "\n".join(f"[=== ] {i}% Downloading" for i in range(100))
        if end == "ok":
            self.installed = True
            return 0, progress
        return (1, progress + BROKEN) if end == "broken" else (0, progress + NOT_FOUND)

    def missing(self):
        return [] if self.installed else ["emulator"]


def run_install(ends):
    fake = FakeSdkmanager(ends)
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        ok = emulator_sdk.install(
            Path("/sdk/sdkmanager"),
            ["emulator", "system-images;android-35;google_apis;x86_64"],
            fake.missing,
            fake.run,
            fake.sleeps.append,
        )
    installs = [args for args, _ in fake.calls if "--install" in args]
    return ok, installs, fake, out.getvalue()


# One run that works: installed once, no second run, no warning.
ok, installs, fake, out = run_install(["ok"])
expect(ok, "a working sdkmanager run did not count as installed")
expect(len(installs) == 1, f"a working run was repeated: {installs}")
expect(installs and installs[0] == ["/sdk/sdkmanager", "--install", "emulator", "system-images;android-35;google_apis;x86_64", "--channel=0"], f"install args: {installs}")
expect(fake.calls and fake.calls[0][0] == ["/sdk/sdkmanager", "--licenses"] and fake.calls[0][1].startswith("y\n"), "licences not accepted first, as the action does")
expect("::warning::" not in out and "::error::" not in out, f"a working run wrote a warning or error: {out}")
expect(not fake.sleeps, "a working run paused")

# Two broken downloads, then one that works (run 47128990789's emulator zip): installed, two warnings
# naming the try, the broken run's last line in the log, a pause before each new try.
ok, installs, fake, out = run_install(["broken", "broken", "ok"])
expect(ok, "a run that worked on the third try did not count as installed")
expect(len(installs) == 3, f"tries after two failures: {len(installs)}")
expect(out.count("::warning::") == 2 and "try 1 of 3" in out and "try 2 of 3" in out, f"warnings: {out[-600:]}")
expect("::error::" not in out, "a run that worked in the end wrote an error")
expect("Error on ZipFile unknown archive" in out, "the failed run's last line is not in the log")
expect("] 1% Downloading" not in out and "] 99% Downloading" in out, "the failed run's whole progress output went into the log")
expect(fake.sleeps == [emulator_sdk.PAUSE_SECONDS] * 2, f"pauses: {fake.sleeps}")

# sdkmanager's exit 0 for a package it did not install is a failed try too.
ok, installs, fake, out = run_install(["notfound", "ok"])
expect(ok and len(installs) == 2, f"a try that installed nothing with exit 0 was not tried again: {len(installs)}")
expect(out.count("::warning::") == 1 and "not installed: emulator" in out and "not found" in out, f"warning when nothing installed: {out[-600:]}")

# Every try fails: not installed, one error, no pause after the last try.
ok, installs, fake, out = run_install(["broken", "broken", "broken"])
expect(not ok, "a run whose every try failed counted as installed")
expect(len(installs) == emulator_sdk.TRIES == 3, f"tries when all fail: {len(installs)}")
expect(out.count("::error::") == 1 and out.count("::warning::") == 2, f"messages when all fail: {out[-600:]}")
expect(fake.sleeps == [emulator_sdk.PAUSE_SECONDS] * 2, f"pauses when all fail: {fake.sleeps}")


def run_main(android_home, ends=None, args=("emulator_sdk.py", "35", "google_apis", "x86_64")):
    """main() against a fake sdkmanager script in android_home whose install runs end as ends says
    (ok: writes the emulator's and the system image's package.xml; broken: exit 1; notfound: exit 0,
    nothing written; emulatoronly: only the emulator's)."""
    if ends is not None:
        tools = Path(android_home) / "cmdline-tools" / "latest" / "bin"
        tools.mkdir(parents=True)
        (Path(android_home) / "ends").write_text(" ".join(ends))
        script = tools / "sdkmanager"
        script.write_text(
            "#!/bin/sh\n"
            'dir="$(dirname "$0")/../../.."\n'
            'echo "$*" >> "$dir/calls"\n'
            'case "$*" in *--licenses*) cat > /dev/null; exit 0;; esac\n'
            'set -- $(cat "$dir/ends"); end=$1; shift; echo "$*" > "$dir/ends"\n'
            'echo "Downloading"\n'
            'case "$end" in\n'
            '  broken) exit 1;;\n'
            '  notfound) exit 0;;\n'
            'esac\n'
            'mkdir -p "$dir/emulator" && touch "$dir/emulator/package.xml"\n'
            '[ "$end" = emulatoronly ] && exit 0\n'
            'mkdir -p "$dir/system-images/android-35/google_apis/x86_64" && touch "$dir/system-images/android-35/google_apis/x86_64/package.xml"\n'
        )
        script.chmod(script.stat().st_mode | stat.S_IXUSR)
    saved = {k: os.environ.get(k) for k in ("ANDROID_HOME", "ANDROID_SDK_ROOT")}
    os.environ.pop("ANDROID_SDK_ROOT", None)
    if android_home is None:
        os.environ.pop("ANDROID_HOME", None)
    else:
        os.environ["ANDROID_HOME"] = str(android_home)
    out, err = io.StringIO(), io.StringIO()
    pause = emulator_sdk.PAUSE_SECONDS
    emulator_sdk.PAUSE_SECONDS = 0
    try:
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = emulator_sdk.main(list(args))
    finally:
        emulator_sdk.PAUSE_SECONDS = pause
        for k, v in saved.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
    calls = (Path(android_home) / "calls").read_text().splitlines() if android_home and (Path(android_home) / "calls").exists() else []
    return code, out.getvalue() + err.getvalue(), calls


with tempfile.TemporaryDirectory() as tmp:
    # The real sdkmanager command line, through a script: a broken download, then installed.
    code, out, calls = run_main(Path(tmp) / "sdk", ["broken", "ok"])
    expect(code == 0, f"main after one broken download: exit {code}: {out}")
    installs = [c for c in calls if c.startswith("--install")]
    expect(
        installs == ["--install build-tools;37.0.0 platform-tools platforms;android-35 emulator system-images;android-35;google_apis;x86_64 --channel=0"] * 2,
        f"main's sdkmanager runs: {calls}",
    )
    code, out, calls = run_main(Path(tmp) / "sdk2", ["broken", "broken", "broken"])
    expect(code == 1, f"main with every try failing: exit {code}")
    # Exit 0 with nothing or only the emulator on disk is no install; an older SDK's
    # source.properties counts as its package.xml does.
    code, out, calls = run_main(Path(tmp) / "sdk3", ["notfound", "emulatoronly", "emulatoronly"])
    expect(code == 1 and "not installed: system-images;android-35;google_apis;x86_64" in out, f"main with the image never on disk: exit {code}: {out}")
    expect("not installed: emulator," in out, f"main with nothing on disk did not name the emulator: {out}")
    sdk4 = Path(tmp) / "sdk4"
    code, out, calls = run_main(sdk4, ["emulatoronly"] * 3)
    expect(code == 1, f"main with only the emulator: exit {code}")
    image = sdk4 / "system-images" / "android-35" / "google_apis" / "x86_64"
    image.mkdir(parents=True)
    (image / "source.properties").touch()
    expect(emulator_sdk.missing_on_disk(sdk4, emulator_sdk.needed("35", "google_apis", "x86_64")) == [], "source.properties not read as installed")
    # No sdkmanager (or no ANDROID_HOME): the action installs as it did before, nothing fails here.
    code, out, _ = run_main(Path(tmp) / "empty")
    expect(code == 0 and "::warning::no sdkmanager" in out, f"main without sdkmanager: exit {code}: {out}")
    code, out, _ = run_main(None)
    expect(code == 0 and "::warning::no sdkmanager" in out, f"main without ANDROID_HOME: exit {code}: {out}")
    code, out, _ = run_main(Path(tmp) / "empty", args=("emulator_sdk.py", "35"))
    expect(code == 2, f"main with missing arguments: exit {code}")


def text_of(step, name):
    return "\n".join(workflow.field(step, name))


def wiring_problems(name, text):
    """Each job of a workflow that starts the emulator runs emulator_sdk.py before, unconditionally,
    for the API level, target and arch of every emulator step of the job."""
    problems = []
    for job, job_text in workflow.jobs(text):
        job_steps = workflow.steps(job_text)
        runners = [i for i, s in enumerate(job_steps) if RUNNER in text_of(s, "uses")]
        if not runners:
            continue
        installs = [i for i, s in enumerate(job_steps) if STEP in text_of(s, "run")]
        where = f"{name} {job}"
        if not installs:
            problems.append(f"{where}: starts the emulator without {STEP} before")
            continue
        first = installs[0]
        if first > runners[0]:
            problems.append(f"{where}: {STEP} runs after the first emulator step")
        install = job_steps[first]
        for key in ("if", "continue-on-error", "env"):
            if workflow.field(install, key):
                problems.append(f"{where}: {STEP} has {key}:, so it may not install what the emulator steps start")
        command = text_of(install, "run").strip()
        if not command.startswith(f"python3 -I {STEP} ") or "\n" in command:
            problems.append(f"{where}: {STEP} is not a step of its own (python3 -I {STEP} <api> <target> <arch>)")
        args = command.split(STEP, 1)[1].split("\n")[0].split()
        for i in runners:
            # The script installs the action's default channel and the image of api-level.
            for key in ("channel", "system-image-api-level", "emulator-build"):
                if workflow.field(job_steps[i], key):
                    problems.append(f"{where}: an emulator step sets {key}:, which {STEP} does not install")
            want = [
                workflow.value(job_steps[i], "api-level"),
                workflow.value(job_steps[i], "target"),
                workflow.value(job_steps[i], "arch"),
            ]
            # ${{ env.X }} in the action's inputs is "$X" in the shell step.
            want = [re.sub(r"^\$\{\{\s*env\.(\w+)\s*\}\}$", r'"$\1"', w) for w in want]
            if args != want:
                problems.append(f"{where}: {STEP} installs for {args}, an emulator step starts {want}")
    return problems


workflows = sorted((root / ".github" / "workflows").glob("*.yml"))
starting = [w for w in workflows if RUNNER in w.read_text()]
expect(len(starting) >= 2, f"workflows that start the emulator: {[w.name for w in starting]}")
for w in starting:
    for problem in wiring_problems(w.name, w.read_text()):
        failures.append(problem)

# The wiring check catches a missing, late, conditional or mismatched step.
JOB = """jobs:
  smoke:
    runs-on: ubuntu-24.04
    env:
      API_LEVEL: 35
      TARGET: google_apis
    steps:
      - uses: actions/checkout@x
{install}      - name: smoke test
        uses: reactivecircus/android-emulator-runner@abc # v2.38.0
        with:
          api-level: ${{{{ env.API_LEVEL }}}}
          target: ${{{{ env.TARGET }}}}
          arch: x86_64
          script: echo hi
{late}"""
GOOD = '      - name: emulator and system image\n        run: python3 -I scripts/ci/emulator_sdk.py "$API_LEVEL" "$TARGET" x86_64\n'
expect(wiring_problems("t.yml", JOB.format(install=GOOD, late="")) == [], f"good wiring: {wiring_problems('t.yml', JOB.format(install=GOOD, late=''))}")
canary = JOB.format(install=GOOD, late="").replace("          arch: x86_64\n", "          arch: x86_64\n          channel: canary\n")
expect(wiring_problems("t.yml", canary) != [], "wiring check passed an emulator step on another channel")
for label, install, late in [
    ("missing", "", ""),
    ("late", "", GOOD),
    ("conditional", GOOD.replace("        run:", "        if: steps.avd-cache.outputs.cache-hit != 'true'\n        run:"), ""),
    ("other arch", GOOD.replace("x86_64", "arm64-v8a"), ""),
    ("other target", GOOD.replace('"$TARGET"', "default"), ""),
    ("failure-ignoring", GOOD.replace("        run:", "        continue-on-error: true\n        run:"), ""),
    ("env-overriding", GOOD.replace("        run:", "        env:\n          TARGET: default\n        run:"), ""),
    ("echo-only", GOOD.replace("python3 -I scripts", "echo python3 -I scripts"), ""),
]:
    expect(wiring_problems("t.yml", JOB.format(install=install, late=late)) != [], f"wiring check passed a {label} install step")

if failures:
    for f in failures:
        print(f"::error::emulator-sdk-check: {f}")
    sys.exit(1)
print("emulator-sdk-check: ok")
