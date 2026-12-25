#!/usr/bin/env python3
"""The Pubky Ring sign-in on a running emulator, up to the link and back (CI: android.yml).

Pubky Ring cannot run in CI, so the test plays both other sides: a fixture sign-in relay on the
runner (fixture_relay.py, reached as the phone's 127.0.0.1 through adb reverse, set as the app's
sign-in relay in its settings file) and Ring's return links (opened with `am start`). It checks:

- You > Settings > Sign in with Pubky Ring opens the sign-in page; "Sign in with Pubky Ring" starts a sign-in and, with
  no Ring on the phone, shows a QR code. The QR code holds a pubkyauth:// link on the fixture relay
  whose return links are pubkymaps://auth/...?nonce=<n>, and the app listens on that relay.
- Ring's success link brings the app back and shows "Finishing the sign-in".
- The process is killed while the user is in Ring; a new start shows the same sign-in (same link),
  continued from its stored state.
- Ring's cancel link, opening the killed app, ends the sign-in with Ring's message and the app
  stops listening.
- A return link with another nonce changes nothing.
- "Sign in with Pubky Passport" opens the browser on a fixture Passport page (fixture_passport.py,
  the phone's 127.0.0.1 too, the first address of the app's Pubky Passport list) as a Custom Tab, at
  /authorize#d=<a pubkyauth://signin_grant link on the fixture relay, URL-encoded once>, with no
  return links; the app listens on the relay meanwhile. Back from the tab shows "Approve in Pubky
  Passport"; "Open Pubky Passport" opens the same link again; Cancel ends the sign-in.

The link holds the flow's relay secret, so it is never printed or saved (nor a screenshot of its QR
code or of the browser tab); only its parts are checked.

Usage: sign-in-probe.py <apk> <out dir>
"""
import json
import subprocess
import sys
import tempfile
import time
import urllib.parse
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from emulator import PKG, Device, Failure, decode_qr, log, run  # noqa: E402
from fixture_passport import FixturePassport, check_opened  # noqa: E402
from fixture_relay import FixtureRelay  # noqa: E402

PORT = 18490
# Not 18491: emulator-search.sh needs nothing to listen there.
PASSPORT_PORT = 18494
# The buttons of a browser's first-run and chooser screens that let a page open; tapped only on
# another app's screen.
BROWSER_WELCOME = ("Accept & continue", "Use without an account", "No thanks", "No, thanks", "Continue",
                   "Got it", "Just once", "Don't allow")


def settings_with_relay(relay_url, passport_url):
    """The app's settings document with the fixture relay as the only sign-in relay and the fixture
    Passport page as the only Pubky Passport address."""
    return json.dumps({
        "schemaVersion": 1,
        "servers": {
            "auth_relay": [{"name": "Fixture relay", "url": relay_url}],
            "passport": [{"name": "Fixture Passport", "url": passport_url}],
        },
    }).encode()


def link_parts(link):
    if not link.startswith("pubkyauth://"):
        raise Failure("the QR code is not a pubkyauth:// link")
    query = urllib.parse.parse_qs(urllib.parse.urlsplit(link).query)
    return {k: v[0] for k, v in query.items()}


def read_qr(dev):
    """The QR code's link. The screenshot holds the relay secret, so it is read from a temporary
    file and deleted, never kept with the test's output."""
    node = dev.wait_for("QR code of the sign-in link", 30)
    if node is None:
        dev.fail("no QR code on the sign-in page")
    time.sleep(1)
    with tempfile.TemporaryDirectory() as tmp:
        shot = Path(tmp) / "qr.png"
        shot.write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)
        link = decode_qr(shot)
    if link is None:
        dev.fail("the QR code on the sign-in page does not decode")
    return link


def on_account_page(dev, nodes):
    # Settings has an Account section too; the account page has no Settings title.
    return dev.find(nodes, "Account") is not None and dev.find(nodes, "Settings") is None


def open_account(dev, row):
    """The account page after a start: Android may bring back the page the app was on (the account
    page) or start on the map; from the map it goes through You, Settings and the row labelled `row`."""
    deadline = time.time() + 60
    while time.time() < deadline:
        nodes = dev.dump("start")
        if on_account_page(dev, nodes):
            return
        if dev.find(nodes, "Show my location") is not None:
            if dev.tap_to("You", "Settings", 20) is None:
                dev.fail("You did not open (no Settings button)")
            if dev.tap_to("Settings", row, 20) is None:
                dev.fail(f"Settings did not open (no {row!r} row)")
            if dev.tap_to(row, lambda nodes: on_account_page(dev, nodes), 20) is None:
                dev.fail(f"the {row!r} row did not open the account page")
            return
        time.sleep(2)
    dev.fail("neither the map nor the account page showed after the start")


def resumed_activity(dev):
    line = dev.shell("dumpsys activity activities | grep -E 'topResumedActivity'").strip()
    return line.splitlines()[0] if line else ""


def wait_opened(dev, passport, before, timeout=90):
    """Waits until the fixture Passport page is opened once more than the `before` times so far,
    getting past a browser's first-run screens; the fragment it was opened with (secret: never print
    it). The browser's screen may show the URL, so its reads are deleted and it is never captured."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        opened = passport.opened()
        if len(opened) > before:
            return opened[before]
        nodes = dev.dump("browser")
        (dev.out / "browser.xml").unlink(missing_ok=True)
        for node in nodes:
            if node.get("package") != PKG and node.get("text") in BROWSER_WELCOME and node.get("clickable") == "true":
                log(f"tapping {node.get('text')!r} on {node.get('package')}")
                dev.tap_node(node)
                break
        time.sleep(2)
    loads = [r for r in passport.snapshot() if r["method"] == "GET" and r["path"] == "/authorize"]
    dev.fail(f"the Passport page was not opened ({len(loads)} page loads, {len(passport.opened())} reports; "
             f"in front: {resumed_activity(dev)})")


def back_to_app(dev, step):
    """Back from the browser tab to the app's "Approve in Pubky Passport" page. A read that still shows
    the browser is deleted before the failure."""
    dev.back()
    if dev.wait_for("Approve in Pubky Passport", 20) is None:
        (dev.out / "wait.xml").unlink(missing_ok=True)
        dev.fail(f"back from {step} does not show 'Approve in Pubky Passport'")


def passport_sign_in(dev, relay, passport):
    """Pubky Passport on the signed-out account page, through the browser tab and back."""
    browser = dev.shell("cmd package resolve-activity --brief -a android.intent.action.VIEW "
                        "-c android.intent.category.BROWSABLE -d http://127.0.0.1/").strip().splitlines()
    browser = browser[-1] if browser else ""
    log(f"browser for web links: {browser}")
    chrome = browser.startswith("com.android.chrome/")
    if chrome:
        # Chrome reads this file on a debuggable emulator when it starts: no first-run screens over
        # the page. It is stopped first, as a running Chrome would not read it.
        dev.shell("am force-stop com.android.chrome")
        dev.shell("echo '_ --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line")
        dev.shell("am set-debug-app --persistent com.android.chrome")
    try:
        # Plain taps: what they open is the browser's page, which wait_opened reads from the runner.
        dev.tap("Sign in with Pubky Passport")
        first = wait_opened(dev, passport, 0)
        error = check_opened(first, relay.url)
        if error:
            dev.fail(f"Passport's page was opened with a wrong link: {error}")
        loads = [r for r in passport.snapshot() if r["method"] == "GET" and r["path"] == "/authorize"]
        if not loads or any(r["query"] for r in loads):
            dev.fail(f"the browser did not load /authorize without a query ({len(loads)} loads)")
        log("the browser opened the fixture Passport's /authorize#d=<signin_grant link encoded once> on the fixture relay")
        front = resumed_activity(dev)
        log(f"in front: {front}")
        if chrome and "CustomTabActivity" not in front:
            dev.fail(f"Chrome did not open Passport as a Custom Tab over the app: {front}")
        # The app goes on listening with the tab in front (each poll is held 5 s).
        polls_before = len(relay.channel_polls())
        deadline = time.time() + 30
        while time.time() < deadline and len(relay.channel_polls()) == polls_before:
            time.sleep(1)
        if len(relay.channel_polls()) == polls_before:
            dev.fail("the app did not listen on the relay while Passport was open")

        # Back from the tab: the app waits for the approval.
        back_to_app(dev, "Passport's tab")
        dev.check_alive("back from Passport's tab")
        dev.screenshot("passport-waiting")

        # The same sign-in opens in Passport again.
        before = len(passport.opened())
        dev.tap("Open Pubky Passport")
        again = wait_opened(dev, passport, before)
        if again != first:
            dev.fail("'Open Pubky Passport' opened another link than the sign-in's")
        log("'Open Pubky Passport' opened the same link again")
        back_to_app(dev, "Passport's second tab")

        if dev.tap_to("Cancel", "Sign in with Pubky Passport", 20) is None:
            dev.fail("Cancel did not end the Passport sign-in")
        dev.check_alive("after cancelling the Passport sign-in")
        time.sleep(3)
        left = dev.shell(f"run-as {PKG} ls no_backup/secrets").split()
        if "pending-sign-in.bin" in left:
            dev.fail("the Passport sign-in's stored state is still there after Cancel")
    finally:
        dev.adb("reverse", "--remove", f"tcp:{PASSPORT_PORT}", check=False)
        if chrome:
            dev.shell("am clear-debug-app")
            dev.shell("rm -f /data/local/tmp/chrome-command-line")
            dev.shell("am force-stop com.android.chrome")


def main():
    apk, out = sys.argv[1], sys.argv[2]
    dev = Device(out)
    relay = FixtureRelay(PORT).start()
    passport = FixturePassport(PASSPORT_PORT).start()
    dev.adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    dev.adb("reverse", f"tcp:{PASSPORT_PORT}", f"tcp:{PASSPORT_PORT}")
    dev.install(apk)
    # The settings file must be in place before the app first reads it.
    dev.shell(f"am force-stop {PKG}")
    dev.adb("shell", f"run-as {PKG} sh -c 'mkdir -p files/datastore && cat > files/datastore/settings.json'",
            stdin=settings_with_relay(relay.url, passport.url))
    dev.clear_logs()
    dev.start_app()
    if dev.wait_for("Show my location", 60) is None:
        dev.fail("the map screen did not appear")

    if dev.tap_to("You", "Settings", 20) is None:
        dev.fail("You did not open (no Settings button)")
    if dev.tap_to("Settings", "Sign in with Pubky Ring", 20) is None:
        dev.fail("Settings did not open (no 'Sign in with Pubky Ring' row)")
    if dev.tap_to("Sign in with Pubky Ring", "Sign in with Pubky", 15) is None:
        dev.fail("the account page did not open")
    dev.screenshot("account")

    def not_on_phone(nodes):
        return dev.find(nodes, "Pubky Ring is not on this phone", exact=False) is not None

    if dev.tap_to("Sign in with Pubky Ring", not_on_phone, 20) is None:
        dev.fail("no 'Ring is not on this phone' text: the emulator has no Ring, the QR code should show")
    link = read_qr(dev)
    parts = link_parts(link)
    log(f"QR link: pubkyauth, relay {parts.get('relay')}, return links {sorted(k for k in parts if k.startswith('x-'))}")
    if parts.get("relay", "").rstrip("/") != relay.url:
        dev.fail(f"the link's relay is {parts.get('relay')!r}, not the fixture relay {relay.url}")
    nonce = None
    for outcome in ("success", "error", "cancel"):
        back = parts.get(f"x-{outcome}", "")
        if not back.startswith(f"pubkymaps://auth/{outcome}?nonce="):
            dev.fail(f"the link's x-{outcome} is not a pubkymaps://auth/{outcome} return link")
        n = back.split("nonce=", 1)[1]
        if nonce not in (None, n):
            dev.fail("the return links have different nonces")
        nonce = n

    # The core listens on the fixture relay for Ring's approval.
    deadline = time.time() + 30
    while time.time() < deadline and not relay.channel_polls():
        time.sleep(1)
    channels = set(relay.channel_polls())
    if not channels:
        dev.fail(f"the app never listened on the fixture relay ({len(relay.snapshot())} requests)")
    log(f"the app listens on the fixture relay ({len(relay.channel_polls())} polls, {len(channels)} channel)")

    # A return link of another sign-in is ignored.
    dev.open_link("pubkymaps://auth/cancel?nonce=not-this-one")
    time.sleep(3)
    if dev.find(dev.dump("foreign"), "QR code of the sign-in link") is None:
        dev.fail("a return link with another nonce changed the sign-in")

    # Ring approved and sent the user back.
    dev.open_link(f"pubkymaps://auth/success?nonce={nonce}")
    if dev.wait_for("Finishing the sign-in…", 20) is None:
        dev.fail("Ring's success link did not show 'Finishing the sign-in'")
    dev.screenshot("sign-in-returned")
    dev.check_alive("after Ring's success link")

    # The user goes back to Ring and Android kills the app meanwhile.
    dev.shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    dev.shell(f"am kill {PKG}")
    time.sleep(2)
    if dev.shell(f"pidof {PKG}").strip():
        dev.shell(f"am force-stop {PKG}")
    log("the app was killed during the sign-in")

    # A new start continues the same sign-in.
    dev.start_app()
    open_account(dev, "Signing in…")
    resumed = read_qr(dev)
    if resumed != link:
        dev.fail("after the kill the sign-in shows a different link: it did not continue the stored one")
    log("after the kill the same sign-in continues")

    # Killed again; Ring's cancel link starts the app.
    dev.shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    dev.shell(f"am kill {PKG}")
    time.sleep(2)
    if dev.shell(f"pidof {PKG}").strip():
        dev.shell(f"am force-stop {PKG}")
    polls_before = len(relay.channel_polls())
    dev.open_link(f"pubkymaps://auth/cancel?nonce={nonce}")
    if dev.wait_for("The sign-in was cancelled in Pubky Ring.", 30) is None:
        dev.fail("Ring's cancel link did not end the sign-in on the account page")
    dev.screenshot("sign-in-cancelled")
    dev.check_alive("after Ring's cancel link")
    time.sleep(12)
    late = len(relay.channel_polls()) - polls_before
    # At most the poll that was running when the link came.
    if late > 2:
        dev.fail(f"the app kept listening on the relay after the cancel ({late} more polls)")

    # Nothing of the flow is left: a restart is signed out.
    dev.shell(f"am force-stop {PKG}")
    dev.start_app()
    open_account(dev, "Sign in with Pubky Ring")
    if dev.wait_for("Sign in with Pubky Ring", 20) is None:
        dev.fail("after the cancel and a restart the account is not signed out")
    left = dev.shell(f"run-as {PKG} ls no_backup/secrets").split()
    if "pending-sign-in.bin" in left:
        dev.fail("the sign-in's stored state is still there after the cancel")

    passport_sign_in(dev, relay, passport)
    dev.check_strict_mode("sign-in probe")
    (Path(out) / "fixture-relay.json").write_text(json.dumps([{"method": r["method"], "path": r["path"]} for r in relay.snapshot()], indent=1))
    (Path(out) / "fixture-passport.json").write_text(json.dumps(
        [{"method": r["method"], "path": r["path"], "query": r["query"]} for r in passport.snapshot()], indent=1))
    log("sign-in probe passed")


if __name__ == "__main__":
    run(main, sys.argv[2])
