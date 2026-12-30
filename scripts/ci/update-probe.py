#!/usr/bin/env python3
"""The app updating itself, on an emulator (CI: android.yml, update-probe).

Two release builds (R8 on) of the `direct` APK, signed with one throwaway key and built with
-Ppubkymaps.updateProbe=true, a throwaway feed key and the feed http://127.0.0.1:18480/update-edge.json:
build N (versionCode 1000) and N+1 (1001). The feed for N+1 is written and signed by
scripts/release/update-feed.py, as a release does, and served here on the runner; `adb reverse`
makes it the phone's localhost. Nothing reaches GitHub.

1. Tampered feed: N starts and its start-up check gets the feed with one field changed after
   signing. No update is offered; Settings shows why.
2. Tampered APK: the feed is right, but the APK served has one byte changed. "Check for updates",
   Install: the app must refuse the download, say why, and Android must keep N.
2b. Restart the same day: the app is stopped and started again; the update found in 2 is ready at
   once (the map's Settings button has its dot, Settings its card), read again from its kept signed
   feed and confirmed by the start-up check, and the map does not offer it again.
3. Update: automatic checks are turned off (data that must survive), the right APK is served.
   Install; "Install unknown apps" is off, so the app explains and opens its settings page; the
   setting is allowed (appops), back to the app, which hands the APK to Android; Android's
   confirmation is accepted. N+1 must be installed, open from Android's "App installed" dialog, start
   with automatic checks still off, drop the kept feed (it is that version: no dot), and find itself
   the newest version.

Usage: update-probe.py <apk N> <apk N+1> <feed key PEM> <feed public key file> <out dir>
"""
import hashlib
import http.server
import json
import re
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # python3 -I leaves this directory out
import app_log  # noqa: E402
from emulator import HIDE_ERROR_DIALOGS, own_anr  # noqa: E402

PKG = "to.pubky.maps"
PORT = 18480
OLD_CODE, NEW_CODE = 1000, 1001
NEW_NAME = "0.0.1-probe.2"
apk_old, apk_new, feed_key, feed_pub, out = map(Path, sys.argv[1:6])
out.mkdir(parents=True, exist_ok=True)
served = []
state = {"feed": "tampered", "apk": "tampered"}


def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def adb(*args, check=True, timeout=180):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout


def sh(*args, timeout=30):
    """An adb shell command whose failure is an answer, not an error."""
    try:
        r = subprocess.run(["adb", "shell", *args], capture_output=True, text=True, timeout=timeout)
        return r.stdout + r.stderr
    except subprocess.TimeoutExpired:
        return ""


def settle(steady=30, limit=600):
    """Boot complete, the package service answers, and system_server kept its pid for `steady` s.
    `pm path android` prints the framework's APK (`package:/system/framework/framework-res.apk`), so
    any `package:` line is the package service answering. Giving up names what was missing."""
    adb("wait-for-device", check=False, timeout=300)
    deadline = time.time() + limit
    pid, since = None, time.time()
    booted = pm_ok = False
    while time.time() < deadline:
        booted = sh("getprop", "sys.boot_completed").strip() == "1"
        now = sh("pidof", "system_server").strip() or None
        pm_ok = "package:" in sh("pm", "path", "android")
        if now != pid:
            pid, since = now, time.time()
        if booted and pm_ok and pid and time.time() - since >= steady:
            return
        time.sleep(3)
    log(f"the system did not settle in {limit} s; going on (boot completed: {booted}, package service "
        f"answers: {pm_ok}, system_server pid {pid} for {int(time.time() - since)} s of {steady})")


def version_code():
    m = re.search(r"versionCode=(\d+)", sh("dumpsys", "package", PKG))
    return int(m.group(1)) if m else None


def build_feeds(work):
    """update-edge.json for N+1 as a release writes it, and a copy changed after signing."""
    r = subprocess.run([sys.executable, "-I", str(Path(__file__).parent.parent / "release" / "update-feed.py"),
                        "--apk", str(apk_new), "--channel", "edge", "--url", f"http://127.0.0.1:{PORT}/pubky-maps.apk",
                        "--package", PKG, "--version-code", str(NEW_CODE), "--version-name", NEW_NAME,
                        "--min-sdk", "26", "--signing-key", str(feed_key), "--public-key", str(feed_pub),
                        "--out", str(work / "update-edge.json")], capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"update-feed.py: {r.stderr}")
    good = (work / "update-edge.json").read_bytes()
    outer = json.loads(good)
    feed = json.loads(outer["feed"])
    assert feed["apk"]["sha256"] == hashlib.sha256(apk_new.read_bytes()).hexdigest(), feed
    outer["feed"] = outer["feed"].replace(NEW_NAME, "0.0.1-probe.9")
    tampered = json.dumps(outer, indent=2).encode()
    (out / "update-edge.json").write_bytes(good)
    (out / "update-edge-tampered.json").write_bytes(tampered)
    return good, tampered


class Fixture(http.server.BaseHTTPRequestHandler):
    feeds = {}

    def do_GET(self):
        served.append({"path": self.path, **state, "at": time.strftime("%H:%M:%S")})
        if self.path == "/update-edge.json":
            body, kind = self.feeds[state["feed"]], "application/json"
        elif self.path == "/pubky-maps.apk":
            body = apk_new.read_bytes()
            if state["apk"] == "tampered":
                i = len(body) // 2
                body = body[:i] + bytes([body[i] ^ 0xFF]) + body[i + 1:]
            kind = "application/vnd.android.package-archive"
        else:
            self.send_response(404)
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("content-type", kind)
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


def ui_nodes():
    """The nodes on screen, each as its opening tag. As emulator.py's dump: another app's "isn't
    responding" dialog is dismissed with Wait and the screen read again (up to 3 reads, 1 s apart; a
    failed read right after a dismissal is read again), so a check that something is not shown sees
    the app, not the dialog; this app's own dialog fails the probe."""
    nodes = []
    for attempt in range(3):
        if attempt:
            time.sleep(1)
        sh("rm", "-f", "/sdcard/ui.xml")
        sh("uiautomator", "dump", "/sdcard/ui.xml", timeout=60)
        xml = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
        nodes = re.findall(r"<node [^>]*>", xml)
        if not nodes and attempt == 0:
            break  # a failed read is returned; find reads again
        if nodes and not dismissed_anr(nodes):
            break
    return nodes


def dismissed_anr(nodes):
    """Raises on this app's "isn't responding" dialog; taps Wait on another app's. True on another
    app's dialog (read the screen again)."""
    for n in nodes:
        m = re.search(r'text="([^"]*?) isn\S{0,6}t responding"', n)
        if not m:
            continue
        if m.group(1) == "Pubky Maps":
            shot("app-not-responding")
            raise RuntimeError("Pubky Maps is not responding (ANR)")
        wait = next((w for w in nodes if re.search(r'text="Wait"', w)), None)
        if wait:
            adb("shell", "input", "tap", *map(str, center(wait)))
            log(f"dismissing an ANR dialog of {m.group(1)}")
        else:
            log(f"an ANR dialog of {m.group(1)} with no Wait button")
        return True
    return False


def center(node):
    x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def shot(name):
    png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    (out / f"{name}.png").write_bytes(png)


class Missing(RuntimeError):
    """What find waited for did not show."""


def find(pred, timeout, what):
    deadline = time.time() + timeout
    while time.time() < deadline:
        hit = next((n for n in ui_nodes() if pred(n)), None)
        if hit:
            return hit
        time.sleep(2)
    shot("missing-" + re.sub(r"[^a-z0-9]+", "-", what.lower()).strip("-"))
    raise Missing(f"timed out waiting for {what}")


BOUNDS = r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'


def bounds(node):
    return tuple(map(int, re.search(BOUNDS, node).groups()))


def list_span(nodes):
    """The top and bottom of the part of the screen a list row can be tapped in: below the page's top
    bar (the bottom of its Back button; Settings lays its list out behind the bar, so the list node
    starts at the screen's top) and above the screen's bottom."""
    boxes = [bounds(n) for n in nodes if re.search(BOUNDS, n)]
    top = max((bounds(n)[3] for n in nodes if is_("Back")(n) and re.search(BOUNDS, n)), default=0)
    return top, max((b[3] for b in boxes), default=0)


def side_of(node, nodes):
    """-1 when the node's top edge is above the list's top (a row half under the top bar takes no tap
    there), 1 when its centre is below the list's top 80 % (a row cut by the bottom edge would be
    tapped on the gesture bar), 0 when well inside."""
    top, bottom = list_span(nodes)
    if bounds(node)[1] < top:
        return -1
    if center(node)[1] > top + 0.8 * (bottom - top):
        return 1
    return 0


def scroll_to(pred, what, swipes=6):
    """Scrolls the Settings list until a node matching `pred` is well inside it (About is below the
    fold on a phone), and returns it once two reads 1 s apart show it in the same place: a swipe
    flings the list on, and on a slow emulator a read taken while it still moves sends the tap where
    the row was. A swipe that went past the row scrolls back; a row by the bottom edge that a swipe
    does not move is at the list's end and is taken where it is. Waits for it like find when the
    swipes run out."""
    prev = moved_from = None  # the hit's centre at the read before, and before the last swipe
    for _ in range(swipes + 10):
        nodes = ui_nodes()
        hit = next((n for n in nodes if pred(n)), None)
        at = center(hit) if hit is not None else None
        side = side_of(hit, nodes) if hit is not None else 1
        if hit is not None and (side == 0 or side > 0 and at == moved_from):
            if at == prev:
                return hit
            prev = at
            time.sleep(1)
            continue
        prev = at
        if not swipes:
            break
        swipes -= 1
        moved_from = at
        if side < 0:
            adb("shell", "input", "swipe", "540", "900", "540", "1500", "300")
        else:
            adb("shell", "input", "swipe", "540", "1800", "540", "900", "300")
        time.sleep(1)
    return find(pred, 60, what)


def feed_requests():
    return sum(1 for s in served if s["path"] == "/update-edge.json")


def check_for_updates(answer, what):
    """Taps Check for updates, waits for the app to ask the feed, then for `answer`. With no request
    within 45 s the tap missed the row (in green runs the request comes within a second), so the row
    is found and tapped once more, unless a late request came in meanwhile; a second miss fails the
    step, saying so."""
    before = feed_requests()
    for attempt in range(2):
        row = scroll_to(has("Check for updates"), "Check for updates")
        if feed_requests() > before:
            return find(answer, 120, what)
        tap(row, "Check for updates")
        for _ in range(15):
            if feed_requests() > before:
                return find(answer, 120, what)
            time.sleep(3)
        log("Check for updates: no feed request within 45 s"
            + ("; tapping it again" if not attempt else ""))
    shot("missing-" + re.sub(r"[^a-z0-9]+", "-", what.lower()).strip("-"))
    raise Missing(f"Check for updates tapped twice, no feed request: timed out waiting for {what}")


def has(text):
    """A node whose text or content description contains `text` (Compose merges a row's texts)."""
    return lambda n: re.search(r'(text|content-desc)="[^"]*' + re.escape(text), n) is not None


def is_(text):
    return lambda n: re.search(r'(text|content-desc)="' + re.escape(text) + '"', n) is not None


def has_any(*labels):
    return lambda n: any(is_(label)(n) for label in labels)


def open_settings_from_map(dot=False, timeout=120):
    """Opens Settings from the map: via You on builds that moved Settings into You, or directly."""
    suffix = ", update ready" if dot else ""
    node = find(has_any(f"Settings{suffix}", f"You{suffix}"), timeout, f"the map button{' with its dot' if dot else ''}")
    if is_(f"You{suffix}")(node):
        tap(node, "You")
        tap(find(is_(f"Settings{suffix}"), 30, "Settings on You"), "Settings")
    else:
        tap(node, "Settings")


def update_offered(button, reads):
    """Whether the map offers an update, read `reads` times 3 s apart: True at the first read that
    shows an offer, False when none does and a read showed the map (its You or Settings button,
    labelled `button`), None when no read showed the map (a failed read, a dialog over it)."""
    buttons = (button,) if isinstance(button, str) else tuple(button)
    seen = False
    for _ in range(reads):
        time.sleep(3)
        nodes = ui_nodes()
        if any(has("Update available")(n) or has("Update ready")(n) for n in nodes):
            return True
        seen = seen or any(is_(b)(n) for b in buttons for n in nodes)
    return False if seen else None


def no_offer_failure(offered, unreadable, still_offered):
    """Failure text when `update_offered` did not confirm the map without an offer, or None."""
    if offered is None:
        return unreadable
    if offered:
        return still_offered
    return None


def open_installed_app(start_line, wait_log):
    """Opens N+1 from Android's "App installed" dialog, or directly with am start when missing."""
    try:
        node = find(lambda n: "packageinstaller" in n and re.search(r'text="(Open|OPEN)"', n), 60,
                    "Android's Open button")
        shot("3-android-installed")
        tap(node, "Open")
    except Missing:
        log("no Open button after the install; starting the app directly")
    if not wait_log(start_line, 60):
        adb("shell", "am", "start", "-W", "-n", f"{PKG}/.android.MainActivity", timeout=120)


def tap_install(shot_name=None):
    """Taps Install on the update offer dialog, taking `shot_name` first if given, and taps again
    only when Install is still seen after a missed tap or a dismissed ANR dialog."""
    node = find(is_("Install"), 30, "Install")
    if shot_name:
        shot(shot_name)
    for attempt in range(3):
        tap(node, "Install")
        nodes = []
        for _ in range(5):
            time.sleep(1)
            nodes = ui_nodes()
            if nodes:
                break
        if not nodes:
            shot("missing-install-leave")
            raise Missing("could not read screen after tapping Install")
        again = next((n for n in nodes if is_("Install")(n)), None)
        if again is None:
            return
        if attempt == 2:
            shot("missing-install-leave")
            raise Missing("Install dialog stayed open after 3 taps")
        node = again


def window_focus():
    return "\n".join(
        line.strip() for line in sh("dumpsys", "window", timeout=60).splitlines()
        if "mCurrentFocus" in line or "mFocusedApp" in line
    )


def is_settings_focus(focus):
    return "settings" in focus.lower() or "ManageAppExternalSources" in focus


def open_install_settings(timeout=30):
    """Taps "Open settings" and polls up to `timeout` s for Android's "Install unknown apps"
    settings page to take focus, tapping "Open settings" again if it stays on screen after a
    missed tap or a dismissed ANR dialog."""
    node = find(is_("Open settings"), 240, "the explanation for Install unknown apps")
    shot("3-allow-explained")
    tap(node, "Open settings")
    taps = 1
    deadline = time.time() + timeout
    next_retap = time.time() + 4
    while True:
        time.sleep(2)
        focus = window_focus()
        if is_settings_focus(focus):
            opened = True
            break
        now = time.time()
        if now >= deadline:
            opened = False
            break
        if taps < 3 and now >= next_retap:
            again = next((n for n in ui_nodes() if is_("Open settings")(n)), None)
            if again is not None:
                tap(again, "Open settings")
                taps += 1
            next_retap = time.time() + 4
    shot("3-android-settings")
    return opened, focus


def tap(node, what):
    x, y = center(node)
    adb("shell", "input", "tap", str(x), str(y))
    log(f"tapped {what} at {x},{y}")


def report_app_log():
    """The app's last log lines into the job log (app_log.py): a re-run of the job deletes this
    attempt's artifacts, its job log stays. logcat.txt holds only the probe's tags, so the whole log
    is saved first, as logcat-all.txt."""
    try:
        r = subprocess.run(["adb", "logcat", "-d"], capture_output=True, text=True, errors="replace", timeout=120)
        (out / "logcat-all.txt").write_text(r.stdout)
    except (OSError, subprocess.TimeoutExpired) as e:
        log(f"could not save the whole log: {e}")
    app_log.report(out / "logcat-all.txt", PKG, out / "app-log.txt")


def launch():
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1")


def main():
    # Setup runs before the app starts, so failures here raise directly without an app log.
    work = Path(tempfile.mkdtemp())
    good, tampered = build_feeds(work)
    Fixture.feeds = {"good": good, "tampered": tampered}
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Fixture)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    report = {"android": sh("getprop", "ro.build.version.release").strip(), "steps": {}}
    failures = []
    settle()
    # Another app's "isn't responding" dialog would take the probe's taps; Android closes that app
    # instead, and this app's own ANR is read from the log (emulator.py, HIDE_ERROR_DIALOGS).
    sh(HIDE_ERROR_DIALOGS)
    log(f"hide_error_dialogs: {sh('settings', 'get', 'global', 'hide_error_dialogs').strip() or '(no answer)'}")
    adb("install", "-r", str(apk_old), timeout=600)
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    logfile = out / "logcat.txt"
    # Large enough to keep the app's lines of the whole probe for a failure's report (report_app_log).
    adb("logcat", "-G", "16M", check=False)
    adb("logcat", "-c")
    lc = subprocess.Popen(["adb", "logcat", "-v", "time", "PubkyMapsUpdates:V", "PackageInstaller:V",
                           "AndroidRuntime:E", "ActivityManager:I", "*:S"],
                          stdout=open(logfile, "w"), stderr=subprocess.STDOUT)

    def logtext():
        return logfile.read_text(errors="replace")

    def wait_log(pattern, timeout):
        deadline = time.time() + timeout
        while time.time() < deadline:
            m = re.search(pattern, logtext())
            if m:
                return m
            time.sleep(2)
        return None

    def confirm_update():
        """Taps Android's Update once its dialog has settled (same place in two dumps 2 s apart)."""
        def pred(n):
            return ("packageinstaller" in n and 'enabled="true"' in n
                    and re.search(r'text="(Update|Install|UPDATE|INSTALL)"', n))
        node = find(pred, 240, "Android's install confirmation")
        for _ in range(10):
            time.sleep(2)
            again = find(pred, 60, "Android's install confirmation (again)")
            if center(again) == center(node):
                break
            node = again
        shot("3-android-confirm")
        tap(again, "Android's Update")

    try:
        if version_code() != OLD_CODE:
            failures.append(f"build N installed as versionCode {version_code()}, not {OLD_CODE}")

        # 1. A feed changed after signing: refused, nothing offered, Settings says why.
        launch()
        refused = wait_log(r"updates: automatic check: refused: BadSignature", 180)
        report["steps"]["tampered_feed_refused"] = bool(refused)
        if not refused:
            failures.append("tampered feed: the start-up check did not refuse it")
        find(has_any("Settings", "You"), 120, "the map screen")
        err = no_offer_failure(
            update_offered(("Settings", "You"), 1),
            "tampered feed: the screen could not be read to check that nothing was offered",
            "tampered feed: an update was offered",
        )
        if err:
            failures.append(err)
        open_settings_from_map(dot=False, timeout=120)
        scroll_to(has("not signed with the Pubky Maps key"), "the refused feed's reason in Settings")
        shot("1-tampered-feed")

        # 2. The right feed, a changed APK: the download is refused and N stays.
        state["feed"] = "good"
        check_for_updates(has("Update available"), "the update offer")
        tap_install("2-offer")
        find(has("Update not installed"), 240, "the refusal of the tampered APK")
        shot("2-tampered-apk")
        refusal = wait_log(r"updates: not installed: .*SHA-256", 30)
        report["steps"]["tampered_apk_refused"] = bool(refusal)
        if not refusal:
            failures.append("tampered APK: no SHA-256 refusal in the log")
        if "handed to the installer" in logtext():
            failures.append("tampered APK: the app handed it to Android")
        if not any(s["path"] == "/pubky-maps.apk" and s["apk"] == "tampered" for s in served):
            failures.append("tampered APK: the app never downloaded it")
        time.sleep(5)
        report["steps"]["tampered_version_code"] = version_code()
        if version_code() != OLD_CODE:
            failures.append(f"tampered APK: versionCode is {version_code()} afterwards, not {OLD_CODE}")
        # A file that came damaged may come right next time: the dialog offers Try again, and Not now closes it.
        find(is_("Try again"), 30, "Try again on the refusal of the tampered APK")
        tap(find(is_("Not now"), 30, "Not now"), "Not now")

        # 2b. The app stops and starts again the same day: the update found in 2 is ready at once, read
        # again from its kept signed feed, stays so while the start-up check confirms it (it runs while
        # an update waits, even when the daily one is not due), and is not offered on the map again.
        adb("shell", "am", "force-stop", PKG)
        launch()
        kept = wait_log(r"updates: \S+ \(\d+\), found before, is still ready", 120)
        report["steps"]["kept_after_restart"] = bool(kept)
        if not kept:
            failures.append("restart: the update found before was not read again from its kept feed")
        if not wait_log(r"updates: automatic check: \S+ \(\d+\) is available", 120):
            failures.append("restart: no start-up check confirmed the kept update")
        find(has_any("Settings, update ready", "You, update ready"), 120,
             "the You or Settings button with its update dot after a restart")
        err = no_offer_failure(
            update_offered(("Settings, update ready", "You, update ready"), 2),
            "restart: the screen could not be read to check that the update was not offered again",
            "restart: the update was offered again over the map after the dialog had offered it",
        )
        if err:
            failures.append(err)
        open_settings_from_map(dot=True, timeout=30)
        card = f"Pubky Maps {NEW_NAME} is ready"
        find(lambda n: has(card)(n) and not has(card + " to install")(n), 60,
             "the update card at the top of Settings after a restart")
        shot("2b-ready-after-restart")

        # 3. The real update.
        state["apk"] = "good"
        tap(scroll_to(has("Check automatically"), "Check automatically"), "Check automatically (off)")
        check_for_updates(has("Update available"), "the update offer again")
        tap_install()
        opened, focus = open_install_settings()
        report["steps"]["settings_opened"] = {"opened": opened, "focus": focus}
        if not opened:
            failures.append(f"Install unknown apps: its settings page did not open ({focus!r})")
        sh("appops", "set", PKG, "REQUEST_INSTALL_PACKAGES", "allow")
        log("Install unknown apps: allowed (appops)")
        if opened:
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
        confirm_update()
        deadline = time.time() + 240
        while time.time() < deadline and version_code() != NEW_CODE:
            time.sleep(3)
        report["steps"]["updated_version_code"] = version_code()
        if version_code() != NEW_CODE:
            failures.append(f"update: versionCode is {version_code()}, not {NEW_CODE}")
        else:
            if "handed to the installer" not in logtext():
                failures.append("update: no hand-over to the installer in the log")
            # Android's "App installed" dialog: Open, as a user would; else start the app directly.
            start_line = rf"updates: {re.escape(NEW_NAME)} \({NEW_CODE}\) on edge; automatic checks (on|off)"
            open_installed_app(start_line, wait_log)
            started = wait_log(start_line, 180)
            report["steps"]["new_build_started"] = started.group(0) if started else None
            if not started:
                failures.append("update: build N+1 did not start")
            elif started.group(1) != "off":
                failures.append("update: the app's data did not survive (automatic checks are on again)")
            if not wait_log(r"updates: the update found before is no longer offered: this is the newest version", 30):
                failures.append("update: N+1 did not drop the kept feed of the update it is")
            open_settings_from_map(dot=False, timeout=120)
            check_for_updates(has("Up to date"), "N+1 finding itself the newest")
            shot("4-up-to-date")
    except Exception as e:  # noqa: BLE001 (reported with the evidence)
        failures.append(f"harness: {e}")
    finally:
        time.sleep(1)
        lc.terminate()
        srv.shutdown()
        try:
            r = subprocess.run(["adb", "logcat", "-d", "-v", "time", "-b", "crash"], capture_output=True,
                               text=True, timeout=60)
            (out / "crash.txt").write_text(r.stdout)
            if f"Process: {PKG}" in r.stdout:
                failures.append("the app crashed (crash.txt)")
        except subprocess.TimeoutExpired:
            pass
        anr = own_anr(logtext())
        if anr:
            failures.append(f"Pubky Maps is not responding (ANR): {anr}")
    report["served"] = served
    report["failures"] = failures
    (out / "update-probe.json").write_text(json.dumps(report, indent=1))
    print(json.dumps(report, indent=1))
    if failures:
        report_app_log()
    for f in failures:
        log("FAIL " + f)
    if failures:
        sys.exit(1)
    log("ok: a tampered feed and a tampered APK are refused; the update installs over the app and keeps its data")


if __name__ == "__main__":
    main()
