#!/usr/bin/env python3
"""Checks how scripts/ci/update-probe.py reads the screen when a system "isn't responding" dialog
covers it, with its adb calls replaced by fakes that serve uiautomator dumps in turn (the dialog as
the API 35 emulator dumps it). Another app's dialog is dismissed with "Wait" and the screen read
again, so a check that something is not shown (no update offered over the map) sees the app, not
the dialog; a failed read right after a dismissal is read again; at most 3 reads, 1 s apart; this
app's own dialog fails the read, also inside a wait for a node, and is not taken for a wait that ran
out. The checks that no update is offered on the map say when no read showed the map, tapping
Install retries when the offer stays open, opening Install unknown apps polls window focus up to
30 s and re-taps Open settings only while the button stays on screen, and opening the installed
update falls back to `am start` when Android's Open button is missing while letting our own ANR fail.
A failed probe saves the whole log and prints the app's last lines from it into the job log
(app_log.py), checked on main()'s AST.
CI: android.yml, build job.

Usage: update-probe-check.py
"""
import ast
import contextlib
import importlib.util
import io
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path

PROBE = Path(__file__).resolve().with_name("update-probe.py")
failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def node(text, pkg, bounds, desc=""):
    return (f'<node index="0" text="{text}" resource-id="" class="android.view.View" package="{pkg}" '
            f'content-desc="{desc}" checkable="false" checked="false" clickable="true" enabled="true" '
            f'focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" '
            f'selected="false" bounds="{bounds}">')


def hierarchy(*nodes):
    return ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">"
            + "</node>".join(nodes) + "</node></hierarchy>")


def anr(app, apostrophe="'", wait=True):
    """The dialog of app over the map: only the dialog's nodes."""
    return hierarchy(node("", "android", "[28,979][1052,1485]"),
                     node(f"{app} isn{apostrophe}t responding", "android", "[133,1068][947,1131]"),
                     node("Close app", "android", "[70,1170][1010,1296]"),
                     *([node("Wait", "android", "[70,1296][1010,1422]")] if wait else []))


# The map with its Settings button and the update-ready notice the probe must not see after a restart.
MAP = hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]"),
                node("", "to.pubky.maps", "[948,175][1052,279]", desc="Settings, update ready"),
                node("Update ready", "to.pubky.maps", "[42,2100][1038,2200]"))
# The same map with nothing offered.
QUIET_MAP = hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]"),
                      node("", "to.pubky.maps", "[948,175][1052,279]", desc="Settings, update ready"))
WAIT_CENTRE = ("540", "1359")


class Fake:
    """adb and the shell as the probe calls them: each uiautomator dump moves to the next screen (the
    last one stays), cat prints it ("" stands for a failed dump: cat's error, which exec-out passes
    on as output), taps and sleeps are recorded."""

    def __init__(self, screens):
        self.screens, self.at, self.dumps, self.taps, self.sleeps, self.shots = screens, -1, 0, [], [], []
        self.swipes, self.on_tap = [], lambda: None

    def sh(self, *args, timeout=30):
        if args[:2] == ("uiautomator", "dump"):
            self.dumps += 1
            self.at = min(self.at + 1, len(self.screens) - 1)
        return ""

    def adb(self, *args, check=True, timeout=180):
        if args[:2] == ("exec-out", "cat"):
            return self.screens[self.at] or "cat: /sdcard/ui.xml: No such file or directory"
        if args[:3] == ("shell", "input", "tap"):
            self.taps.append(args[3:])
            self.on_tap()
        if args[:3] == ("shell", "input", "swipe"):
            self.swipes.append("down" if int(args[4]) < int(args[6]) else "up")
        return ""


def load():
    # No bytecode cache: a cached copy of an edited probe of the same size and second would be run.
    sys.dont_write_bytecode = True
    with tempfile.TemporaryDirectory() as tmp:
        argv, sys.argv = sys.argv, ["update-probe.py", "old.apk", "new.apk", "feed.pem", "feed.pub", tmp]
        try:
            spec = importlib.util.spec_from_file_location("update_probe", PROBE)
            probe = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(probe)
        finally:
            sys.argv = argv
    return probe


probe = load()
real_sleep = time.sleep


def run(screens, read=lambda: probe.ui_nodes(), on_tap=None):
    """Calls read against screens; returns (its result or the error it raised, the fake)."""
    fake = Fake(screens)
    if on_tap:
        fake.on_tap = lambda: on_tap(fake)
    probe.sh, probe.adb, probe.log = fake.sh, fake.adb, lambda msg: None
    probe.shot = fake.shots.append
    time.sleep = fake.sleeps.append
    try:
        return read(), fake
    except RuntimeError as e:
        return e, fake
    finally:
        time.sleep = real_sleep


def offered(nodes):
    return any(probe.has("Update ready")(n) for n in nodes)


# Another app's dialog over the map, then the map: the read sees the map and its notice.
nodes, fake = run([anr("Pixel Launcher"), MAP])
expect(isinstance(nodes, list) and offered(nodes), f"a launcher ANR over the map: the read missed the map's notice ({len(nodes) if isinstance(nodes, list) else nodes!r} nodes)")
expect(fake.taps == [WAIT_CENTRE], f"a launcher ANR: taps {fake.taps}, not one on Wait")
expect((fake.dumps, fake.sleeps) == (2, [1]), f"a launcher ANR: {fake.dumps} dumps, sleeps {fake.sleeps}, not 2 reads 1 s apart")

# The dialog's apostrophe as an XML entity is the same dialog.
nodes, fake = run([anr("System UI", "&apos;"), MAP])
expect(isinstance(nodes, list) and offered(nodes) and fake.taps == [WAIT_CENTRE],
       f"a dialog written isn&apos;t: {fake.taps} taps, map read {isinstance(nodes, list) and offered(nodes)}")

# No dialog: one read, no tap, no sleep.
nodes, fake = run([MAP])
expect(offered(nodes) and (fake.dumps, fake.taps, fake.sleeps) == (1, [], []),
       f"no dialog: {(fake.dumps, fake.taps, fake.sleeps)}, not one read")

# The dialog going away: a failed read after the dismissal is read again.
nodes, fake = run([anr("System UI"), "", MAP])
expect(isinstance(nodes, list) and offered(nodes) and (fake.dumps, fake.taps) == (3, [WAIT_CENTRE]),
       f"a failed read after a dismissal: {(fake.dumps, fake.taps)}, not the map on the third read")

# A failed read with no dialog before it is not read again (find reads again itself).
nodes, fake = run(["", MAP])
expect((nodes, fake.dumps, fake.sleeps) == ([], 1, []), f"a failed read without a dialog: {nodes!r} after {fake.dumps} dumps, sleeps {fake.sleeps}")

# A dialog that stays: 3 reads, each dismissed, then the dialog's nodes (no map node to match).
nodes, fake = run([anr("Pixel Launcher")])
expect(isinstance(nodes, list) and not any(probe.is_("Settings, update ready")(n) for n in nodes),
       f"a dialog that stays: a map node read")
expect((fake.dumps, fake.taps, fake.sleeps) == (3, [WAIT_CENTRE] * 3, [1, 1]),
       f"a dialog that stays: {fake.dumps} dumps, taps {fake.taps}, sleeps {fake.sleeps}, not 3 reads 1 s apart")

# This app's own dialog: no tap, the read fails, names it and keeps a screenshot.
err, fake = run([anr("Pubky Maps"), MAP])
expect(isinstance(err, RuntimeError) and "Pubky Maps is not responding" in str(err), f"our own ANR: {str(err)[:80]!r}, not an error naming it")
expect((fake.taps, fake.shots) == ([], ["app-not-responding"]), f"our own ANR: taps {fake.taps}, shots {fake.shots}")

# ... also as the read of a negative check after other reads (the restart's "not offered again").
err, fake = run([anr("Pubky Maps", "&apos;")])
expect(isinstance(err, RuntimeError), f"our own ANR written isn&apos;t: {str(err)[:80]!r}, not an error")

# find waits through another app's dialog and stops at once on this app's.
hit, fake = run([anr("Pixel Launcher"), MAP], lambda: probe.find(probe.is_("Settings, update ready"), 30, "Settings"))
expect(isinstance(hit, str) and probe.center(hit) == (1000, 227), f"find through a dialog: {hit!r}")
err, fake = run([anr("Pubky Maps"), MAP], lambda: probe.find(probe.is_("Settings, update ready"), 30, "Settings"))
expect(isinstance(err, RuntimeError) and "not responding" in str(err) and fake.dumps == 1,
       f"find on our own ANR: {err!r} after {fake.dumps} dumps, not stopped at the first")

# ... and a wait that runs out is told apart from that (the Open button after the install may not show).
err, fake = run([QUIET_MAP], lambda: probe.find(probe.is_("Open"), 0.05, "Open"))
expect(isinstance(err, probe.Missing) and fake.shots == ["missing-open"], f"find running out: {err!r}, shots {fake.shots}")
err, fake = run([anr("Pubky Maps")], lambda: probe.find(probe.is_("Open"), 30, "Open"))
expect(not isinstance(err, probe.Missing), f"our own ANR in find taken for a wait that ran out: {err!r}")

# N+1 opens Settings through You when the map shows "You" instead of "Settings".
YOU_MAP = hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]"),
                    node("", "to.pubky.maps", "[948,175][1052,279]", desc="You, update ready"))
YOU_SCREEN = hierarchy(node("You", "to.pubky.maps", "[221,160][500,265]"),
                       node("", "to.pubky.maps", "[948,175][1052,279]", desc="Settings, update ready"))
_, fake = run([YOU_MAP, YOU_SCREEN], lambda: probe.open_settings_from_map(dot=True, timeout=30))
expect(fake.taps == [("1000", "227"), ("1000", "227")], f"open_settings_from_map via You: taps {fake.taps}")

# A dialog with no Wait button: read 3 times, nothing tapped, the dialog's nodes returned.
nodes, fake = run([anr("Pixel Launcher", wait=False), MAP])
expect(isinstance(nodes, list) and offered(nodes) and (fake.dumps, fake.taps) == (2, []),
       f"a dialog with no Wait: {(fake.dumps, fake.taps)}, not the map on the second read without a tap")

# The checks that no update is offered on the map: they say when the map could not be read.
for screens, reads, want, waits, what in [
        ([QUIET_MAP], 2, False, 2, "the map with nothing offered"),
        ([MAP], 2, True, 1, "the map offering the update"),
        ([QUIET_MAP, MAP], 2, True, 2, "an offer in the second read"),
        (["", QUIET_MAP], 2, False, 2, "a failed read, then the map"),
        ([""], 2, None, 2, "failed reads only"),
        ([anr("Pixel Launcher")], 2, None, 2, "a dialog that stays over the map"),
        ([hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]"))], 1, None, 1, "a screen without the Settings button")]:
    got, fake = run(screens, lambda: probe.update_offered("Settings, update ready", reads))
    expect(got is want, f"update_offered on {what}: {got!r}, not {want!r}")
    expect(fake.sleeps.count(3) == waits, f"update_offered on {what}: sleeps {fake.sleeps}, not {waits} of 3 s")
got, fake = run([QUIET_MAP, MAP], lambda: probe.update_offered("Settings, update ready", 1))
expect(got is False and fake.dumps == 1, f"update_offered with one read: {got!r} after {fake.dumps} dumps")

# Settings as the app lays it out: the list fills the screen behind the top bar (whose Back button ends
# at y 275), and "Check for updates" is a row 190 px tall centred at y.
def settings(y, also=()):
    return hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]"),
                     node("", "to.pubky.maps", "[0,0][1080,2400]").replace('scrollable="false"', 'scrollable="true"'),
                     node("Check for updates", "to.pubky.maps", f"[0,{y - 95}][1080,{y + 95}]"),
                     node("", "to.pubky.maps", "[21,149][189,275]", desc="Back"),
                     node("Settings", "to.pubky.maps", "[221,160][500,265]"), *also)


def scroll(screens):
    return run(screens, lambda: probe.scroll_to(probe.has("Check for updates"), "Check for updates"))


# The row half under the top bar (main 489a79e run 49191617983: a swipe flung the list past it and the
# tap at y 290 did nothing): the list is scrolled back and the row taken once it stands still.
hit, fake = scroll([settings(290), settings(890), settings(890)])
expect(isinstance(hit, str) and probe.center(hit) == (540, 890) and fake.swipes == ["down"],
       f"a row under the top bar: {hit if not isinstance(hit, str) else probe.center(hit)}, swipes {fake.swipes}")
# A read while the list still moves is read again, not tapped: the row is taken where two reads agree.
hit, fake = scroll([settings(1500), settings(1100), settings(1100)])
expect(isinstance(hit, str) and probe.center(hit)[1] == 1100 and (fake.swipes, fake.dumps) == ([], 3),
       f"a moving list: {fake.dumps} reads, swipes {fake.swipes}, row at {probe.center(hit) if isinstance(hit, str) else hit}")
# Below the fold, then well inside: one swipe up.
hit, fake = scroll([settings(2200), settings(1300), settings(1300)])
expect(isinstance(hit, str) and probe.center(hit)[1] == 1300 and fake.swipes == ["up"],
       f"a row below the fold: swipes {fake.swipes}")
# Not on screen yet: swipes up until it shows.
hit, fake = scroll([hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]")), settings(1000), settings(1000)])
expect(isinstance(hit, str) and fake.swipes == ["up"], f"a row not on screen: swipes {fake.swipes}")
# A row a swipe does not move is at the list's end: taken where it is.
hit, fake = scroll([settings(2250), settings(2250)])
expect(isinstance(hit, str) and probe.center(hit)[1] == 2250 and fake.swipes == ["up"] and fake.dumps == 2,
       f"a row at the list's end: {fake.dumps} reads, swipes {fake.swipes}")
# The row's top edge just under the bar is under it; just below the bar, well inside.
for y, want in [(250, -1), (360, -1), (371, 0)]:
    nodes = re.findall(r"<node [^>]*>", settings(y))
    expect(probe.side_of(nodes[2], nodes) == want, f"a row centred at {y}: side {probe.side_of(nodes[2], nodes)}, not {want}")
# A page with no Back button: rows are tapped from the screen's top.
expect(probe.list_span([node("", "x", "[0,0][1080,2400]")]) == (0, 2400), "a page without a top bar")
# A row under the bar that a swipe does not move is not taken where it is (the swipe may have been lost).
hit, fake = scroll([settings(290), settings(290), settings(290), settings(800), settings(800)])
expect(isinstance(hit, str) and probe.center(hit)[1] == 800 and fake.swipes == ["down"] * 3,
       f"a row under the bar a swipe did not move: swipes {fake.swipes}")

# Check for updates: the tap must make the app ask the feed; a tap that missed is made once more.
OFFER = node("Update available", "to.pubky.maps", "[42,900][1038,1000]")


def feed_asked(fake):
    probe.served.append({"path": "/update-edge.json"})


def check(screens, on_tap):
    probe.served.clear()
    return run(screens, lambda: probe.check_for_updates(probe.has("Update available"), "the update offer again"), on_tap)


# The feed asked, its answer slow to show: the tap worked and is not made again.
hit, fake = check([settings(1000)] * 6 + [settings(1000, [OFFER])], feed_asked)
expect(isinstance(hit, str) and len(fake.taps) == 1, f"a tap that asks the feed: {len(fake.taps)} taps, got {hit!r}")
taps_seen = []


def second_tap_asks(fake):
    taps_seen.append(1)
    if len(taps_seen) == 2:
        feed_asked(fake)


hit, fake = check([settings(1000)] * 4 + [settings(1000, [OFFER])], second_tap_asks)
expect(isinstance(hit, str) and len(fake.taps) == 2, f"a tap that missed: {len(fake.taps)} taps, got {hit!r}")
# The feed asked late, after the 45 s wait but while the row is found again: no second tap (it could
# land on the offer the late answer opens).
real_ui_nodes, reads = probe.ui_nodes, []


def ui_nodes_late():
    reads.append(1)
    if len(reads) == 3:  # the first read of the second attempt
        probe.served.append({"path": "/update-edge.json"})
    return real_ui_nodes()


probe.served.clear()
probe.ui_nodes = ui_nodes_late
try:
    hit, fake = run([settings(1000)] * 4 + [settings(1000, [OFFER])],
                    lambda: probe.check_for_updates(probe.has("Update available"), "the update offer again"))
finally:
    probe.ui_nodes = real_ui_nodes
expect(isinstance(hit, str) and len(fake.taps) == 1, f"a late feed request: {len(fake.taps)} taps, got {hit!r}")
err, fake = check([settings(1000)], lambda fake: None)
expect(isinstance(err, probe.Missing) and "tapped twice, no feed request" in str(err) and "the update offer again" in str(err)
       and len(fake.taps) == 2 and fake.shots == ["missing-the-update-offer-again"],
       f"two taps that missed: {err!r}, {len(fake.taps)} taps, shots {fake.shots}")


class Clock:
    """time as settle() reads it: sleeps move the clock."""

    def __init__(self):
        self.now = 0.0

    def time(self):
        return self.now

    def sleep(self, s):
        self.now += s

    def strftime(self, fmt):
        return "00:00:00"


def settle(answers):
    """settle() with the shell answering from `answers` (a command's first word -> output, or a
    callable of the clock); returns (seconds it took, what it logged)."""
    clock, logged = Clock(), []
    real = probe.time, probe.sh, probe.adb, probe.log
    probe.time, probe.log = clock, logged.append
    probe.adb = lambda *a, **k: ""
    probe.sh = lambda *a, **k: (lambda v: v(clock) if callable(v) else v)(answers[a[0]])
    try:
        probe.settle()
    finally:
        probe.time, probe.sh, probe.adb, probe.log = real
    return clock.now, logged


# The API 35 emulator's answers once booted: settled after system_server kept its pid 30 s.
BOOTED = {"getprop": "1\n", "pidof": "550\n", "pm": "package:/system/framework/framework-res.apk\n"}
took, logged = settle(BOOTED)
expect(took <= 33 and logged == [], f"a booted emulator: settled after {took} s, logged {logged}")
took, logged = settle({**BOOTED, "pidof": lambda c: "550\n" if c.now < 15 else "1207\n"})
expect(45 <= took <= 51 and logged == [], f"system_server restarting at 15 s: settled after {took} s")
took, logged = settle({**BOOTED, "pm": "cmd: Can't find service: package\n"})
expect(took >= 600 and len(logged) == 1 and "package service answers: False" in logged[0],
       f"no package service: gave up after {took} s, logged {logged}")

# A failed probe prints the app's last log lines into the job log: a re-run deletes the artifacts.
APP_LINE = "12-03 01:00:01.000  5881  5881 I PubkyMapsUpdates: updates: install: refused: BadHash"
LOGCAT = ("12-03 01:00:00.000   550   550 I ActivityManager: Start proc 5881:to.pubky.maps/u0a209 for next-top-activity\n"
          + APP_LINE + "\n")


def report(stdout=LOGCAT, timeout=False):
    """report_app_log() with `adb logcat -d` printing stdout (or timing out); returns (its output, what
    the fake adb was asked, logcat-all.txt or None)."""
    asked = []

    def fake_run(args, **kwargs):
        asked.append(args)
        if timeout:
            raise subprocess.TimeoutExpired(args, 120)
        return type("Done", (), {"returncode": 0, "stdout": stdout, "stderr": ""})()

    real = probe.subprocess
    probe.subprocess = type("Subprocess", (), {"run": staticmethod(fake_run), "TimeoutExpired": subprocess.TimeoutExpired})
    probe.log = lambda msg: None
    text = io.StringIO()
    with tempfile.TemporaryDirectory() as tmp:
        probe.out = Path(tmp)
        try:
            with contextlib.redirect_stdout(text):
                probe.report_app_log()
        finally:
            probe.subprocess = real
        whole = probe.out / "logcat-all.txt"
        return text.getvalue(), asked, whole.read_text() if whole.exists() else None


out, asked, whole = report()
expect(asked == [["adb", "logcat", "-d"]] and whole == LOGCAT, f"report_app_log saves the whole log: {asked}, {whole!r}")
expect(out.startswith("::group::The app's last log lines") and out.count(APP_LINE) == 1
       and out.endswith("::endgroup::\n"), f"report_app_log prints the app's lines: {out!r}")
out, asked, whole = report(timeout=True)
expect(whole is None and "::group::" in out and "could not read" in out, f"report_app_log when adb hangs: {out!r}")
# The offer-verdict helper used in main(): distinguishes an unreadable screen from an actual offer.
expect(probe.no_offer_failure(None, "unreadable", "offered") == "unreadable", "no_offer_failure(None)")
expect(probe.no_offer_failure(True, "unreadable", "offered") == "offered", "no_offer_failure(True)")
expect(probe.no_offer_failure(False, "unreadable", "offered") is None, "no_offer_failure(False)")


# Opening the installed update: taps Open when shown, starts directly if Open is missing, and fails on our ANR.
class OpenFake(Fake):
    def __init__(self, screens):
        super().__init__(screens)
        self.adb_calls = []

    def adb(self, *args, check=True, timeout=180):
        self.adb_calls.append(args)
        return super().adb(*args, check=check, timeout=timeout)


def run_open(screens, wait_log, timeout_open=False):
    fake = OpenFake(screens)
    logged = []
    probe.sh, probe.adb, probe.log = fake.sh, fake.adb, logged.append
    probe.shot = fake.shots.append
    real_find = probe.find

    def fast_find(pred, timeout, what):
        return real_find(pred, 0.05 if timeout_open else timeout, what)

    probe.find = fast_find
    time.sleep = fake.sleeps.append
    try:
        probe.open_installed_app("started", wait_log)
        return None, fake, logged
    except RuntimeError as e:
        return e, fake, logged
    finally:
        probe.find = real_find
        time.sleep = real_sleep


INSTALLED = hierarchy(node("App installed.", "com.android.packageinstaller", "[42,900][1038,1000]"),
                      node("Open", "com.android.packageinstaller", "[700,1200][1000,1300]"))
err, fake, logged = run_open([INSTALLED], lambda pat, t: object())
expect(err is None and fake.shots == ["3-android-installed"] and fake.taps == [("850", "1250")]
       and not any(c[:3] == ("shell", "am", "start") for c in fake.adb_calls),
       f"Open button found and logged start: err={err!r}, shots={fake.shots}, taps={fake.taps}, adb={fake.adb_calls}")

err, fake, logged = run_open([INSTALLED], lambda pat, t: None)
expect(err is None and fake.taps == [("850", "1250")]
       and ("shell", "am", "start", "-W", "-n", f"{probe.PKG}/.android.MainActivity") in fake.adb_calls,
       f"Open button tapped but start not seen in log: err={err!r}, adb={fake.adb_calls}")

err, fake, logged = run_open([QUIET_MAP], lambda pat, t: None, timeout_open=True)
expect(err is None and fake.shots == ["missing-android-s-open-button"] and fake.taps == []
       and any("no Open button" in m for m in logged)
       and ("shell", "am", "start", "-W", "-n", f"{probe.PKG}/.android.MainActivity") in fake.adb_calls,
       f"Missing Open button: err={err!r}, shots={fake.shots}, logged={logged}, adb={fake.adb_calls}")

err, fake, logged = run_open([anr("Pubky Maps")], lambda pat, t: None)
expect(isinstance(err, RuntimeError) and not isinstance(err, probe.Missing) and "not responding" in str(err)
       and not any(c[:3] == ("shell", "am", "start") for c in fake.adb_calls),
       f"our ANR while waiting for Open must not fall back to am start: err={err!r}, adb={fake.adb_calls}")


# Installing from the offer dialog: re-taps Install if the offer stays open, and stops after 3 misses.
OFFER_INSTALL = hierarchy(node("Update available", "to.pubky.maps", "[42,800][1038,900]"),
                          node("Install", "to.pubky.maps", "[700,1200][1000,1300]"))
DOWNLOADING = hierarchy(node("Downloading update", "to.pubky.maps", "[42,800][1038,900]"),
                        node("Cancel", "to.pubky.maps", "[700,1200][1000,1300]"))


def run_tap_install(screens, shot_name=None):
    fake = Fake(screens)
    clock = Clock()
    real = probe.time, probe.sh, probe.adb, probe.log, probe.shot
    probe.time, probe.sh, probe.adb, probe.log, probe.shot = clock, fake.sh, fake.adb, lambda msg: None, fake.shots.append
    try:
        probe.tap_install(shot_name)
        return None, fake
    except RuntimeError as e:
        return e, fake
    finally:
        probe.time, probe.sh, probe.adb, probe.log, probe.shot = real


err, fake = run_tap_install([OFFER_INSTALL, DOWNLOADING], shot_name="2-offer")
expect(err is None and fake.taps == [("850", "1250")] and fake.shots == ["2-offer"],
       f"tap_install normal: err={err!r}, taps={fake.taps}, shots={fake.shots}")

err, fake = run_tap_install([OFFER_INSTALL, anr("Pixel Launcher"), OFFER_INSTALL, DOWNLOADING])
expect(err is None and fake.taps == [("850", "1250"), WAIT_CENTRE, ("850", "1250")],
       f"tap_install recovers past launcher ANR and missed tap: err={err!r}, taps={fake.taps}")

err, fake = run_tap_install([OFFER_INSTALL, "", OFFER_INSTALL, DOWNLOADING])
expect(err is None and fake.taps == [("850", "1250"), ("850", "1250")],
       f"tap_install does not mistake an empty read for Install leaving: err={err!r}, taps={fake.taps}")

err, fake = run_tap_install([OFFER_INSTALL, "", DOWNLOADING])
expect(err is None and fake.taps == [("850", "1250")],
       f"tap_install succeeds after transient empty read then Downloading: err={err!r}, taps={fake.taps}")

err, fake = run_tap_install([OFFER_INSTALL, "", "", "", DOWNLOADING])
expect(err is None and fake.taps == [("850", "1250")],
       f"tap_install polls past 3 empty reads without re-tapping stale coordinates: err={err!r}, taps={fake.taps}")

err, fake = run_tap_install([OFFER_INSTALL, ""])
expect(isinstance(err, probe.Missing) and len(fake.taps) == 1 and fake.shots == ["missing-install-leave"],
       f"tap_install never re-taps on empty screen reads: err={err!r}, taps={fake.taps}, shots={fake.shots}")

err, fake = run_tap_install([OFFER_INSTALL])
expect(isinstance(err, probe.Missing) and len(fake.taps) == 3 and fake.shots == ["missing-install-leave"],
       f"tap_install stuck offer fails after 3 taps: err={err!r}, taps={fake.taps}, shots={fake.shots}")

err, fake = run_tap_install([OFFER_INSTALL, anr("Pubky Maps")])
expect(isinstance(err, RuntimeError) and not isinstance(err, probe.Missing) and "not responding" in str(err),
       f"tap_install fails on our own ANR: err={err!r}")


# Opening Install unknown apps settings: waits past 4 s for a slow Settings launch and re-taps if
# "Open settings" stays on screen after a missed tap or an ANR dialog.
OPEN_SETTINGS = hierarchy(node("Allow updates", "to.pubky.maps", "[42,800][1038,900]"),
                          node("Open settings", "to.pubky.maps", "[700,1200][1000,1300]"))
FOCUS_MAIN = "  mCurrentFocus=Window{123 u0 to.pubky.maps/to.pubky.maps.android.MainActivity}\n"
FOCUS_SETTINGS = "  mCurrentFocus=Window{456 u0 com.android.settings/.applications.ManageAppExternalSourcesActivity}\n"


def run_open_settings(screens, focuses, timeout=30):
    fake = Fake(screens)
    clock = Clock()
    focus_reads = []
    real = probe.time, probe.sh, probe.adb, probe.log, probe.shot

    def settings_sh(*args, timeout=30):
        if args[:2] == ("dumpsys", "window"):
            idx = min(len(focus_reads), len(focuses) - 1)
            focus_reads.append(idx)
            return focuses[idx]
        return fake.sh(*args, timeout=timeout)

    probe.time, probe.sh, probe.adb, probe.log, probe.shot = clock, settings_sh, fake.adb, lambda msg: None, fake.shots.append
    try:
        return probe.open_install_settings(timeout=timeout), fake, len(focus_reads), clock.now
    except RuntimeError as e:
        return e, fake, len(focus_reads), clock.now
    finally:
        probe.time, probe.sh, probe.adb, probe.log, probe.shot = real


res, fake, reads, took = run_open_settings([OPEN_SETTINGS], [FOCUS_SETTINGS])
expect(res == (True, FOCUS_SETTINGS.strip()) and fake.taps == [("850", "1250")]
       and fake.dumps == 1 and reads == 1 and fake.shots == ["3-allow-explained", "3-android-settings"],
       f"open_install_settings fast: res={res!r}, taps={fake.taps}, dumps={fake.dumps}, reads={reads}, shots={fake.shots}")

res, fake, reads, took = run_open_settings([OPEN_SETTINGS, QUIET_MAP], [FOCUS_MAIN, FOCUS_MAIN, FOCUS_MAIN, FOCUS_SETTINGS])
expect(res == (True, FOCUS_SETTINGS.strip()) and fake.taps == [("850", "1250")] and reads == 4,
       f"open_install_settings slow launch (8 s) without extra tap: res={res!r}, taps={fake.taps}, reads={reads}")

res, fake, reads, took = run_open_settings(
    [OPEN_SETTINGS, anr("Pixel Launcher"), OPEN_SETTINGS, QUIET_MAP],
    [FOCUS_MAIN, FOCUS_MAIN, FOCUS_SETTINGS],
)
expect(res == (True, FOCUS_SETTINGS.strip())
       and fake.taps == [("850", "1250"), WAIT_CENTRE, ("850", "1250")] and reads == 3,
       f"open_install_settings missed tap + ANR re-taps and opens: res={res!r}, taps={fake.taps}, reads={reads}")

res, fake, reads, took = run_open_settings([OPEN_SETTINGS, QUIET_MAP], [FOCUS_MAIN], timeout=10)
expect(res == (False, FOCUS_MAIN.strip()) and took >= 10 and fake.taps == [("850", "1250")]
       and fake.shots == ["3-allow-explained", "3-android-settings"],
       f"open_install_settings timeout returns False: res={res!r}, took={took}, taps={fake.taps}, shots={fake.shots}")

res, fake, reads, took = run_open_settings([OPEN_SETTINGS], [FOCUS_MAIN], timeout=18)
expect(res == (False, FOCUS_MAIN.strip()) and took >= 18 and len(fake.taps) == 3,
       f"open_install_settings caps re-taps at 3 total: res={res!r}, took={took}, taps={fake.taps}")

res, fake, reads, took = run_open_settings([OPEN_SETTINGS, anr("Pubky Maps")], [FOCUS_MAIN])
expect(isinstance(res, RuntimeError) and "not responding" in str(res),
       f"open_install_settings fails on our own ANR: res={res!r}")

def check_main_wiring(source):
    """Checks via AST that main() wires no_offer_failure, tap_install, open_install_settings,
    open_installed_app, and reports the app log on failures before logging/exiting."""
    tree = ast.parse(source)
    main_fn = next((n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == "main"), None)
    if main_fn is None:
        return "main() not found"

    def calls(node, name):
        return [c for c in ast.walk(node)
                if isinstance(c, ast.Call) and isinstance(c.func, ast.Name) and c.func.id == name]

    def is_failures_if(stmt):
        return isinstance(stmt, ast.If) and isinstance(stmt.test, ast.Name) and stmt.test.id == "failures"

    def is_nonzero_exit(stmt):
        return any(
            isinstance(c, ast.Call) and isinstance(c.func, ast.Attribute)
            and isinstance(c.func.value, ast.Name) and c.func.value.id == "sys"
            and c.func.attr == "exit" and len(c.args) == 1
            and isinstance(c.args[0], ast.Constant) and isinstance(c.args[0].value, int) and c.args[0].value != 0
            for c in ast.walk(stmt)
        )

    try_stmt = next((n for n in ast.walk(main_fn) if isinstance(n, ast.Try)), None)
    if try_stmt is None:
        return "main() has no try/finally block"
    if len(calls(try_stmt, "no_offer_failure")) < 2:
        return "main() does not check both map offer reads with no_offer_failure()"
    if len(calls(try_stmt, "tap_install")) < 2:
        return "main() does not tap Install via tap_install() in both steps"
    if not calls(try_stmt, "open_install_settings"):
        return "main() does not open Install unknown apps settings via open_install_settings()"
    if not calls(try_stmt, "open_installed_app"):
        return "main() does not open the installed app via open_installed_app()"

    after_try = main_fn.body[main_fn.body.index(try_stmt) + 1:] if try_stmt in main_fn.body else main_fn.body

    # Flatten statements inside top-level `if failures:` blocks (ignoring `else:`) so ordering holds
    # whether checks sit in separate `if failures:` blocks or a single one, and never counts `else:`.
    steps = []
    for stmt in after_try:
        if is_failures_if(stmt):
            for inner in stmt.body:
                steps.append((inner, True))
        else:
            steps.append((stmt, False))

    def find_step(pred):
        return next((i for i, (s, guarded) in enumerate(steps) if pred(s, guarded)), None)

    set_failures = find_step(
        lambda s, g: isinstance(s, ast.Assign) and len(s.targets) == 1 and isinstance(s.targets[0], ast.Subscript)
        and isinstance(s.targets[0].value, ast.Name) and s.targets[0].value.id == "report"
        and isinstance(s.targets[0].slice, ast.Constant) and s.targets[0].slice.value == "failures"
        and isinstance(s.value, ast.Name) and s.value.id == "failures")
    write_report = find_step(
        lambda s, g: isinstance(s, ast.Expr)
        and any(isinstance(c, ast.Call) and isinstance(c.func, ast.Attribute) and c.func.attr == "write_text"
                for c in ast.walk(s)))
    report_log = find_step(lambda s, g: g and bool(calls(s, "report_app_log")))
    fail_loop = find_step(
        lambda s, g: isinstance(s, ast.For) and isinstance(s.iter, ast.Name) and s.iter.id == "failures"
        and bool(calls(s, "log")))
    exit_stmt = find_step(lambda s, g: g and is_nonzero_exit(s))

    indices = [set_failures, write_report, report_log, fail_loop, exit_stmt]
    if any(i is None for i in indices) or any(a >= b for a, b in zip(indices, indices[1:])):
        return f"main() failure-reporting wiring out of order or missing: {indices}"
    return None


source = PROBE.read_text()
err_msg = check_main_wiring(source)
expect(err_msg is None, err_msg or "")
reformatted = source.replace("    if failures:\n        report_app_log()", "    if failures:\n        # keep app log before FAIL lines\n        report_app_log()")
expect(check_main_wiring(reformatted) is None, "check_main_wiring broke on a harmless comment/reformat")
for bad_src, what in [
    (source.replace("    if failures:\n        report_app_log()", "    if failures:\n        pass"), "removed report_app_log()"),
    (source.replace("    if failures:\n        report_app_log()", "    if failures:\n        pass\n    else:\n        report_app_log()"),
     "report_app_log() only in else"),
    (source.replace('    if failures:\n        report_app_log()\n    for f in failures:\n        log("FAIL " + f)',
                    '    for f in failures:\n        log("FAIL " + f)\n    if failures:\n        report_app_log()'),
     "report_app_log() moved after FAIL logs"),
    (source.replace("    if failures:\n        sys.exit(1)", "    if failures:\n        sys.exit(0)"),
     "zero exit code on failure"),
    (source.replace("    if failures:\n        report_app_log()\n    for f in failures:\n        log(\"FAIL \" + f)\n    if failures:\n        sys.exit(1)",
                    "    for f in failures:\n        log(\"FAIL \" + f)\n    if failures:\n        sys.exit(1)\n        report_app_log()"),
     "sys.exit(1) before report_app_log() in same if"),
    (source.replace("no_offer_failure", "check_offer"), "missing no_offer_failure"),
    (source.replace("tap_install", "tap_offer"), "missing tap_install"),
    (source.replace("open_install_settings", "open_settings_now"), "missing open_install_settings"),
    (source.replace("open_installed_app", "open_directly"), "missing open_installed_app"),
]:
    expect(check_main_wiring(bad_src) is not None, f"check_main_wiring missed mutation: {what}")

for f in failures:
    print(f"FAIL {f}")
if failures:
    sys.exit(1)
print("ok: update-probe.py reads past another app's ANR dialog and fails on its own, taps rows that stand still"
      " well inside the list, taps Check for updates again when no feed request came, retries missed Install"
      " taps, polls window focus for Install unknown apps settings, settles on a booted emulator, checks"
      " offers and Open fallback, and prints the app's last lines on a failure")
