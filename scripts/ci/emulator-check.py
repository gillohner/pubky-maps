#!/usr/bin/env python3
"""Checks how scripts/ci/emulator.py (the sign-in probe and the Synonym-blocked test) taps a row that
opens a page when a system "isn't responding" dialog covers the screen, against a fake adb that serves
uiautomator dumps in turn (the dialog as the API 35 emulator dumps it) on a fake clock. tap_to taps
the row again on the first read that shows it after a read dismissed another app's dialog and the page
did not open, once per dismissal, where the row is then, and never when no dialog came or the page
opened behind it; a page given as a function of the nodes counts as open when it says so; this app's
own dialog fails the tap. run() prints the app's last log lines into the job log (app_log.py) on a
failure, also one that did not go through Device.fail, after saving the log; a test that passes
prints none.
CI: android.yml, build job.

Usage: emulator-check.py
"""
import contextlib
import io
import re
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path.insert(0, str(HERE))
import emulator  # noqa: E402

failures = []


def expect(cond, what):
    if not cond:
        failures.append(what)


def node(text, pkg, bounds, desc="", children=""):
    return (f'<node index="0" text="{text}" resource-id="" class="android.view.View" package="{pkg}" '
            f'content-desc="{desc}" checkable="false" checked="false" clickable="true" enabled="true" '
            f'focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" '
            f'selected="false" bounds="{bounds}">{children}</node>')


def hierarchy(*nodes):
    return "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">" + "".join(nodes) + "</hierarchy>"


def anr(app):
    """The dialog of app over the screen: only the dialog's nodes."""
    return hierarchy(node("", "android", "[28,979][1052,1485]", children=(
        node(f"{app} isn't responding", "android", "[133,1068][947,1131]")
        + node("Close app", "android", "[70,1170][1010,1296]")
        + node("Wait", "android", "[70,1296][1010,1422]"))))


def page(*nodes):
    return hierarchy(node("", "to.pubky.maps", "[0,0][1080,2400]", children="".join(nodes)))


# Settings, signed out: its title, the Account section and the row that opens the account page.
SETTINGS = page(node("Settings", "to.pubky.maps", "[148,175][356,249]"),
                node("Account", "to.pubky.maps", "[42,300][300,360]"),
                node("Sign in with Pubky Ring", "to.pubky.maps", "[42,400][600,460]"))
# The account page it opens (its button has the row's words).
ACCOUNT = page(node("Account", "to.pubky.maps", "[148,175][356,249]"),
               node("Sign in with Pubky", "to.pubky.maps", "[42,400][600,460]"),
               node("Sign in with Pubky Ring", "to.pubky.maps", "[300,1200][780,1300]"))
ROW, BUTTON, WAIT = ("321", "430"), ("540", "1250"), ("540", "1359")


class Fake:
    """adb as emulator.py calls it: each uiautomator dump moves to the next screen (the last one stays),
    cat prints it ("" stands for a failed dump), taps are recorded; a clock that sleeps by moving on."""

    def __init__(self, screens, logcat=""):
        self.screens, self.at, self.dumps, self.taps, self.now = screens, -1, 0, [], 1000.0
        self.logcat, self.logcat_reads = logcat, 0

    def run(self, args, capture_output=True, timeout=None, input=None, text=False):
        out = ""
        if args[:3] == ["adb", "shell", "uiautomator dump /sdcard/ui.xml > /dev/null 2>&1"]:
            self.dumps += 1
            self.at = min(self.at + 1, len(self.screens) - 1)
        elif args[:3] == ["adb", "exec-out", "cat"]:
            out = self.screens[self.at]
        elif args[:4] == ["adb", "shell", "input", "tap"]:
            self.taps.append(tuple(args[4:]))
        elif args[:3] == ["adb", "logcat", "-d"]:
            self.logcat_reads += 1
            out = self.logcat
        return type("Done", (), {"returncode": 0, "stdout": out.encode(), "stderr": b""})()

    def time(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds

    @staticmethod
    def strftime(fmt):
        return "00:00:00"


def run(screens, opens="Sign in with Pubky", text="Sign in with Pubky Ring", timeout=15):
    """tap_to(text, opens) on screens; returns (its result or the Failure it raised, the fake, the log)."""
    fake = Fake(screens)
    logged = []
    emulator.subprocess = type("Subprocess", (), {"run": staticmethod(fake.run)})
    emulator.time = fake
    emulator.log = logged.append
    emulator.print = lambda *a, **k: None
    with tempfile.TemporaryDirectory() as tmp:
        dev = emulator.Device(tmp)
        try:
            return dev.tap_to(text, opens, timeout), fake, logged
        except emulator.Failure as e:
            return e, fake, logged


def text_of(got):
    return got.get("text") if hasattr(got, "get") else got


# The flake: the tap on the row fell on Pixel Launcher's dialog; the read after it dismisses the
# dialog, still shows Settings and taps the row again.
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), SETTINGS, ACCOUNT])
expect(text_of(got) == "Sign in with Pubky", f"tap_to on a dialog: {got!r}, not the account page's heading")
expect(fake.taps == [ROW, WAIT, ROW], f"tap_to on a dialog: taps {fake.taps}, not the row, Wait, the row again")
expect(any("tapping 'Sign in with Pubky Ring' again" in m for m in logged), f"tap_to on a dialog: the second tap is not logged: {logged}")

# No dialog: a page that is slow to open is not tapped again.
got, fake, logged = run([SETTINGS, SETTINGS, SETTINGS, ACCOUNT])
expect(text_of(got) == "Sign in with Pubky" and fake.taps == [ROW], f"tap_to on a slow page: {got!r}, taps {fake.taps}, not one tap")

# A dialog that opened after the tap went through: the page shows behind it, no second tap.
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), ACCOUNT])
expect(text_of(got) == "Sign in with Pubky" and fake.taps == [ROW, WAIT], f"tap_to, dialog after the page opened: {got!r}, taps {fake.taps}")

# One dialog, one more tap: a page that still does not open is not tapped on and on, and is None.
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), SETTINGS], timeout=10)
expect(got is None and fake.taps == [ROW, WAIT, ROW], f"tap_to on a page that does not open: {got!r}, taps {fake.taps}, not None after 2 taps on the row")

# A dialog in each of two reads: the row is tapped again after each.
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), SETTINGS, anr("System UI"), SETTINGS, ACCOUNT])
expect(text_of(got) == "Sign in with Pubky" and fake.taps == [ROW, WAIT, ROW, WAIT, ROW], f"tap_to with two dialogs: {got!r}, taps {fake.taps}")

# A read that ends empty or on the dialog again leaves the second tap owed to the next read that
# shows the row.
for screens in ([SETTINGS, anr("Pixel Launcher"), "", "", "", SETTINGS, ACCOUNT],
                [SETTINGS] + [anr("Pixel Launcher")] * 3 + [SETTINGS, ACCOUNT]):
    got, fake, logged = run(screens)
    expect(text_of(got) == "Sign in with Pubky" and fake.taps.count(ROW) == 2,
           f"tap_to, the owed tap after {len(screens)} screens: {got!r}, taps {fake.taps}")

# The second tap goes where the row is now (the page scrolled while the dialog showed).
MOVED = SETTINGS.replace("[42,400][600,460]", "[42,1000][600,1060]")
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), MOVED, ACCOUNT])
expect(fake.taps == [ROW, WAIT, ("321", "1030")], f"tap_to, row moved: taps {fake.taps}, not the row where it is now")

# A dismissal with neither the row nor the page on screen: no tap until the row shows.
MAP = page(node("", "to.pubky.maps", "[948,175][1052,279]", desc="Settings"))
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), MAP, SETTINGS, ACCOUNT])
expect(text_of(got) == "Sign in with Pubky" and fake.taps == [ROW, WAIT, ROW], f"tap_to, no row after the dialog: {got!r}, taps {fake.taps}")

# A page given as a function: the account page (Account and no Settings title) opens; Settings, which
# has an Account section, is not taken for it. The button on the account page has the row's words,
# so a read of the account page after a dialog is not tapped again either.
def on_account(nodes):
    return emulator.Device.find(None, nodes, "Account") is not None and emulator.Device.find(None, nodes, "Settings") is None


got, fake, logged = run([SETTINGS, SETTINGS, anr("Pixel Launcher"), ACCOUNT], opens=on_account)
expect(got is True and fake.taps == [ROW, WAIT], f"tap_to to a page as a function: {got!r}, taps {fake.taps}")
got, fake, logged = run([SETTINGS, anr("Pixel Launcher"), SETTINGS], opens=on_account, timeout=10)
expect(got is None and fake.taps == [ROW, WAIT, ROW], f"tap_to to a page as a function that does not open: {got!r}, taps {fake.taps}")

# A page shown by a node without children still counts (an Element without children is false).
got, fake, logged = run([SETTINGS, ACCOUNT])
expect(got is not None and not isinstance(got, emulator.Failure) and fake.taps == [ROW], f"tap_to to a leaf node: {got!r}")

# This app's own dialog after the tap fails it there.
got, fake, logged = run([SETTINGS, anr("Pubky Maps"), ACCOUNT])
expect(isinstance(got, emulator.Failure) and "not responding" in str(got) and fake.taps == [ROW],
       f"tap_to on our own ANR: {got!r}, taps {fake.taps}, not a failure after the tap")

# No row on screen: the tap fails without tapping.
got, fake, logged = run([MAP])
expect(isinstance(got, emulator.Failure) and fake.taps == [], f"tap_to with no row: {got!r}, taps {fake.taps}")

# A failure prints the app's last log lines into the job log (app_log.py): a re-run of the job deletes
# the artifacts, logcat.txt with them.
APP_LINE = "12-03 01:00:01.000  5881  5881 E maplibre-compose: [HttpRequest] Request failed due to a connection error"
LOGCAT = ("12-03 01:00:00.000   550   550 I ActivityManager: Start proc 5881:to.pubky.maps/u0a209 for next-top-activity\n"
          + APP_LINE + "\n")


def run_test(main):
    """emulator.run(main(dev)) on a fake adb with LOGCAT; returns (what it raised or None, its output,
    the fake, app-log.txt after it or None)."""
    fake = Fake([SETTINGS], LOGCAT)
    emulator.subprocess = type("Subprocess", (), {"run": staticmethod(fake.run)})
    emulator.time = fake
    emulator.log = lambda msg: None
    emulator.print = print
    text = io.StringIO()
    with tempfile.TemporaryDirectory() as tmp:
        dev = emulator.Device(tmp)
        dev.fake = fake
        raised = None
        with contextlib.redirect_stdout(text):
            try:
                emulator.run(lambda: main(dev), tmp)
            except BaseException as e:  # noqa: BLE001 (SystemExit is what run() ends with)
                raised = e
        saved = Path(tmp) / "app-log.txt"
        return raised, text.getvalue(), fake, saved.read_text() if saved.exists() else None


def group_once(out):
    return out.count("::group::The app's last log lines") == 1 and out.count(APP_LINE) == 1 and out.count("::endgroup::") == 1


def fails(dev):
    dev.fail("the map screen did not appear")


raised, out, fake, saved = run_test(fails)
expect(isinstance(raised, SystemExit) and raised.code == 1, f"run() on a failure ends with {raised!r}, not exit 1")
expect(group_once(out) and out.index("::error::the map screen did not appear") < out.index("::group::")
       < out.index("FAIL the map screen did not appear"), f"a failure prints the app's lines after its error: {out!r}")
expect(saved is not None and APP_LINE in saved, f"the printed lines are not kept as app-log.txt: {saved!r}")


def adb_fails(dev):
    raise emulator.Failure("adb shell: device offline")


raised, out, fake, saved = run_test(adb_fails)
expect(isinstance(raised, SystemExit) and raised.code == 1 and fake.logcat_reads == 1 and group_once(out)
       and "FAIL adb shell: device offline" in out, f"a Failure that did not go through fail(): {raised!r}, {fake.logcat_reads} log reads, {out!r}")


def offline_after_a_save(dev):
    dev.save_logcat()
    dev.fake.logcat = ""
    raise emulator.Failure("adb shell: device offline")


raised, out, fake, saved = run_test(offline_after_a_save)
expect(isinstance(raised, SystemExit) and fake.logcat_reads == 2 and group_once(out),
       f"an empty log replaced the one saved before: {raised!r}, {fake.logcat_reads} log reads, {out!r}")


def breaks(dev):
    raise KeyError("bounds")


raised, out, fake, saved = run_test(breaks)
expect(isinstance(raised, KeyError) and group_once(out) and "FAIL" not in out,
       f"a broken script: raised {raised!r} (its traceback must show), {out!r}")


def passes(dev):
    dev.dump()


raised, out, fake, saved = run_test(passes)
expect(raised is None and "::group::" not in out and fake.logcat_reads == 0 and saved is None,
       f"a passing test prints the app's lines: {raised!r}, {out!r}")

# Both tests end through run(), given the out directory their main() writes into.
for script in ("sign-in-probe.py", "synonym-blocked.py"):
    source = (HERE / script).read_text()
    names = re.search(r"\n    ([a-z_, ]+) = (sys\.argv\[\d\][^\n]*)\n    dev = Device\(out\)", source)
    argv = dict(zip(names.group(1).split(", "), re.findall(r"sys\.argv\[\d\]", names.group(2)))) if names else {}
    tail = source[source.index('if __name__ == "__main__":'):] if 'if __name__ == "__main__":' in source else ""
    expect("out" in argv and tail.strip() == f'if __name__ == "__main__":\n    run(main, {argv["out"]})',
           f"{script} does not end through run(main, <its out directory>): {tail!r}, {argv}")

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("emulator.py: tap_to taps a row again only after another app's dialog was dismissed; a failure prints the app's last lines")
