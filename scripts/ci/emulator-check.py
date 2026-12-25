#!/usr/bin/env python3
"""Checks that scripts/ci/emulator.py (the sign-in probe and the Synonym-blocked test) hides other
apps' "isn't responding" dialogs before it starts the app and reads this app's own ANR from the log
(check_alive, and any failure after it), and how it taps a row that opens a page when such a dialog
covers the screen anyway, against a fake adb that serves uiautomator dumps in turn (the dialog as
the API 35 emulator dumps it) on a fake clock. tap_to taps the row again on the first read that
shows it after a read dismissed another app's dialog and the page did not open, once per dismissal,
where the row is then, and never when no dialog came or the page opened behind it; a page given as a
function of the nodes counts as open when it says so; this app's own dialog fails the tap. run()
prints the app's last log lines into the job log (app_log.py) on a failure, also one that did not go
through Device.fail, after saving the log; a test that passes prints none.
CI: android.yml, build job.

Usage: emulator-check.py
"""
import ast
import contextlib
import io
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
        self.logcat, self.logcat_reads, self.calls = logcat, 0, []
        self.resumed = "  topResumedActivity=ActivityRecord{1 u0 to.pubky.maps/.android.MainActivity t9}"

    def run(self, args, capture_output=True, timeout=None, input=None, text=False):
        out = ""
        self.calls.append(" ".join(args[1:]))
        if args[:3] == ["adb", "shell", "uiautomator dump /sdcard/ui.xml > /dev/null 2>&1"]:
            self.dumps += 1
            self.at = min(self.at + 1, len(self.screens) - 1)
        elif args[:3] == ["adb", "exec-out", "cat"]:
            out = self.screens[self.at]
        elif args[:4] == ["adb", "shell", "input", "tap"]:
            self.taps.append(tuple(args[4:]))
        elif args[:3] == ["adb", "logcat", "-d"]:
            # The log as Android splits it: the system's lines (ActivityManager's) are in the system
            # buffer and a plain read; the crash buffer holds none here.
            self.logcat_reads += 1
            out = self.logcat if "-b" not in args or args[args.index("-b") + 1] == "system" else ""
        elif args[:2] == ["adb", "shell"] and "dumpsys activity activities" in " ".join(args[2:]):
            out = self.resumed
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

# Other apps' "isn't responding" dialogs are hidden before the app starts (Android closes such an
# app instead): Pixel Launcher's came back every few seconds and took a Back meant for the app.
raised, out, fake, saved = run_test(lambda dev: dev.start_app())
hidden = [i for i, c in enumerate(fake.calls) if c == "shell settings put global hide_error_dialogs 1"]
started = [i for i, c in enumerate(fake.calls) if c.startswith("shell am start")]
expect(raised is None and hidden and started and hidden[0] < started[0],
       f"start_app does not hide error dialogs before it starts the app: {raised!r}, {fake.calls}")

# With the dialogs hidden this app's own ANR shows only in the log: check_alive fails on it, and any
# failure after it names it; another app's ANR, or one of a package with a longer
# name or other characters in place of the dots, does not.
ANR_LINE = "12-03 01:00:05.000   550   600 E ActivityManager: ANR in to.pubky.maps (to.pubky.maps/.android.MainActivity)"
OTHER_ANRS = ("12-03 01:00:05.000   550   600 E ActivityManager: ANR in com.google.android.apps.nexuslauncher\n"
              "12-03 01:00:06.000   550   600 E ActivityManager: ANR in to.pubky.mapsx\n"
              "12-03 01:00:07.000   550   600 E ActivityManager: ANR in to-pubky-maps\n")


def alive_with(logcat):
    def main(dev):
        dev.fake.logcat = logcat
        dev.check_alive("map screen")
    return run_test(main)


raised, out, fake, saved = alive_with(LOGCAT + ANR_LINE + "\n")
expect(isinstance(raised, SystemExit) and "::error::Pubky Maps is not responding (ANR) (map screen): " + ANR_LINE in out,
       f"check_alive does not fail on our own ANR in the log: {raised!r}, {out!r}")
expect(out.count("(ANR)") == 2, f"check_alive's ANR failure names it more than once (error + FAIL): {out!r}")
raised, out, fake, saved = alive_with(LOGCAT + OTHER_ANRS)
expect(raised is None and "(ANR)" not in out, f"check_alive fails on another app's ANR: {raised!r}, {out!r}")
expect(emulator.own_anr("ANR in to.pubky.maps:sync") == "ANR in to.pubky.maps:sync" and emulator.own_anr(OTHER_ANRS) is None,
       "own_anr does not tell this app's processes from other packages")


def fails_after_anr(dev):
    dev.fake.logcat = LOGCAT + ANR_LINE + "\n"
    dev.fail("Back did not close Map data")


raised, out, fake, saved = run_test(fails_after_anr)
expect("::error::Back did not close Map data; Pubky Maps had stopped responding (ANR) and Android closed it: " + ANR_LINE in out,
       f"a failure after our own ANR does not name it: {out!r}")
raised, out, fake, saved = run_test(fails)
expect("(ANR)" not in out, f"a failure without an ANR names one: {out!r}")


def check_run_entrypoint(source):
    """Checks via AST that main() passes sys.argv[k] as `out` to Device(out) and __main__ calls run(main, sys.argv[k])."""
    tree = ast.parse(source)
    main_fn = next((n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == "main"), None)
    if main_fn is None:
        return "missing main()"

    def argv_index(node):
        if (isinstance(node, ast.Subscript) and isinstance(node.value, ast.Attribute)
                and isinstance(node.value.value, ast.Name) and node.value.value.id == "sys"
                and node.value.attr == "argv" and isinstance(node.slice, ast.Constant)
                and isinstance(node.slice.value, int)):
            return node.slice.value
        return None

    def unwrap_path_argv(node):
        idx = argv_index(node)
        if idx is not None:
            return idx
        if (isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == "Path"
                and len(node.args) == 1):
            return argv_index(node.args[0])
        return None

    def is_device_out(node):
        if not (isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == "Device"
                and len(node.args) == 1):
            return False
        arg = node.args[0]
        return (isinstance(arg, ast.Name) and arg.id == "out") or (
            isinstance(arg, ast.Call) and isinstance(arg.func, ast.Name) and arg.func.id == "Path"
            and len(arg.args) == 1 and isinstance(arg.args[0], ast.Name) and arg.args[0].id == "out"
        )

    out_idx = None
    saw_device_out = False
    for stmt in main_fn.body:
        if isinstance(stmt, ast.Assign) and len(stmt.targets) == 1:
            target, val = stmt.targets[0], stmt.value
            if isinstance(target, ast.Name) and target.id == "out":
                out_idx = unwrap_path_argv(val)
            elif isinstance(target, (ast.Tuple, ast.List)):
                if (isinstance(val, (ast.Tuple, ast.List)) and len(target.elts) == len(val.elts)):
                    for t, v in zip(target.elts, val.elts):
                        if isinstance(t, ast.Name) and t.id == "out":
                            out_idx = unwrap_path_argv(v)
                elif any(isinstance(t, ast.Name) and t.id == "out" for t in target.elts):
                    out_idx = None
            elif isinstance(target, ast.Name) and target.id == "dev" and is_device_out(val):
                saw_device_out = True
                break
    if out_idx is None or not saw_device_out:
        return f"main() does not assign out from sys.argv[k] before dev = Device(out) (out_idx={out_idx}, saw_device={saw_device_out})"

    main_guard = next(
        (n for n in tree.body
         if isinstance(n, ast.If) and isinstance(n.test, ast.Compare)
         and isinstance(n.test.left, ast.Name) and n.test.left.id == "__name__"
         and len(n.test.ops) == 1 and isinstance(n.test.ops[0], ast.Eq)
         and len(n.test.comparators) == 1 and isinstance(n.test.comparators[0], ast.Constant)
         and n.test.comparators[0].value == "__main__"),
        None,
    )
    if main_guard is None or main_guard.orelse or len(main_guard.body) != 1 or not isinstance(main_guard.body[0], ast.Expr):
        return "missing single-statement if __name__ == '__main__' guard"
    call = main_guard.body[0].value
    if (not isinstance(call, ast.Call) or not isinstance(call.func, ast.Name) or call.func.id != "run"
            or len(call.args) != 2 or not isinstance(call.args[0], ast.Name) or call.args[0].id != "main"
            or argv_index(call.args[1]) != out_idx):
        return f"__main__ guard does not call run(main, sys.argv[{out_idx}])"
    return None


# Both tests end through run(), given the out directory their main() writes into.
for script in ("sign-in-probe.py", "synonym-blocked.py"):
    source = (HERE / script).read_text()
    problem = check_run_entrypoint(source)
    expect(problem is None, f"{script}: {problem}")

sign_in_src = (HERE / "sign-in-probe.py").read_text()
reformatted = sign_in_src.replace(
    "apk, out = sys.argv[1], sys.argv[2]\n    dev = Device(out)",
    "out = sys.argv[2]\n    apk = sys.argv[1]\n\n    # setup device\n    dev = Device(out)",
)
expect(check_run_entrypoint(reformatted) is None, "check_run_entrypoint broke on reformatted main()")
for bad_src, what in [
    (sign_in_src.replace("run(main, sys.argv[2])", "run(main, sys.argv[1])"), "wrong argv index"),
    (sign_in_src.replace("run(main, sys.argv[2])", "main()"), "direct main() call"),
    (sign_in_src.replace("dev = Device(out)", "dev = Device('/tmp')"), "Device not using out"),
    (sign_in_src.replace("dev = Device(out)", "out = '/tmp'\n    dev = Device(out)"), "out overwritten before Device"),
    (sign_in_src + "\nelse:\n    pass\n", "__main__ has else"),
]:
    expect(check_run_entrypoint(bad_src) is not None, f"check_run_entrypoint missed mutation: {what}")

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("emulator.py: tap_to taps a row again only after another app's dialog was dismissed; a failure prints the app's last lines; "
      "error dialogs are hidden before the app starts and this app's own ANR is read from the log")
