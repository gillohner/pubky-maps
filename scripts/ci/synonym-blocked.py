#!/usr/bin/env python3
"""The app with every Synonym-run host unreachable, on a running emulator (CI: android.yml).

The workflow starts the emulator with a DNS server on the runner (dnsmasq) that answers NXDOMAIN
for *.pubky.app, *.pubky.org, *.synonym.to and *.coder.riginode.xyz (our development hosts), which
covers Synonym's homeservers, Pkarr relays and sign-in relay; in the `openfreemap` case it also
blocks tiles.openfreemap.org, the first map style. This script first waits until the phone's network
has stayed up for a while (NETWORK_SETTLE_S; the log says how long that took, how many checks missed and
the phone's Wi-Fi state, which a failed wait names too) and checks from inside the phone that the block
works (with `--boot-again-without-network`, a wait that fails instead writes `network=missing` to the
step's outputs and ends the run without a failure, so the workflow runs the case once more on a new
boot), then:

- seeds a signed-in account (debug builds read files/ci-fixture.json): a stored session made by
  core/examples/offline_session_fixture.rs, a cached profile name, two tags and a saved place;
- starts the app: the map draws (in the `openfreemap` case from the next style, VersaTiles, whose
  credits show, with no Retry notice);
- the session cannot be restored, so the map's notice chip names the missing part ("Can't reach
  your homeserver", or "Some services can't be reached" when Pubky places are missing too) while the
  map stays usable; a tap on it lists each missing part, and the homeserver is among them;
- You shows the cached name, tags and bookmarked place, and Settings and the Account page
  show the cached name and unreachable copy;
- (`synonym` case) a place saved in airplane mode waits in the outbox, which keeps a JobScheduler
  job; with the app closed (off screen, its process killed) and the network back, Android starts the
  app's process for that job (OutboxJobService). The homeserver stays unreachable, so no run can
  send: the app is closed again and its process killed during a run, and Android starts the app
  once more and runs the job: at once (Android restarts the crashed job service itself, on some
  runs) or for the run's guard job, which schedules the outbox job anew (on the others). That run
  then ends on its own with `jobFinished(reschedule=true)` while the app stays closed, and Android
  starts the closed app again on time after its backoff.

- (`openfreemap` case, with `DNS_DIR` or `RUNNER_TEMP` set) after the checks above, clears app data, blocks both map
  style hosts (`tiles.openfreemap.org` and `tiles.versatiles.org`) as well, confirms "The map could
  not load" with **Retry** shows, unblocks the style hosts, and waits without tapping Retry until
  the notice leaves and the map draws again.

Usage: synonym-blocked.py <apk> <session fixture json> <synonym|openfreemap> <out dir> [--boot-again-without-network]
"""
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from typing import NamedTuple, Optional

sys.path.insert(0, str(Path(__file__).resolve().parent))
from emulator import HERE, PKG, Device, log, run  # noqa: E402

STYLE_HOSTS = ("tiles.openfreemap.org", "tiles.versatiles.org")

BLOCKED = ["pkarr.pubky.app", "pkarr.pubky.org", "httprelay.pubky.app", "homeserver.pubky.app", "pubky.app",
           "synonym.to", "8092--main--pinakes--gil.coder.riginode.xyz"]
OPEN = ["tiles.versatiles.org"]
NAME = "Fixture Rider"
TAGS = [("https://www.openstreetmap.org/node/240109189", "great coffee"),
        ("geo:47.37689,8.54169", "bench with a view")]
SAVED = "https://www.openstreetmap.org/way/48210334"
WAITING_PLACE = "geo:47.3769,8.5417?q=Waiting%20write"
# As dumpsys and ActivityManager name it (in full or short form).
JOB_SERVICE = "OutboxJobService"
# `dumpsys jobscheduler <pkg>`: a registered job ("JOB #u0a190/1: 3f2a1b to.pubky.maps/.android.OutboxJobService"),
# and a start of it in the job history ("START: #u0a190/1 to.pubky.maps/.android.OutboxJobService").
REGISTERED = re.compile(r"^\s*JOB #u\d+a\d+/1: \S+ \S*OutboxJobService", re.M)
STARTED = re.compile(r"START: #u\d+a\d+/1 \S*OutboxJobService")
# An entry of the job history: "-5m10s376ms   START: #u0a209/1 to.pubky.maps/.android.OutboxJobService" (how
# long ago), or "... STOP: #u0a209/1 ... unexpectedly disconnected" for a run whose process died (DIED).
HISTORY = re.compile(r"^\s*-(?P<age>[\dmshd]+)\s+(?P<kind>START|STOP): #u\d+a\d+/(?P<id>\d+) \S*OutboxJobService(?P<rest>.*)$",
                     re.M)
# How JobScheduler ends a running job whose process died (Android 15, JobServiceContext): whichever of its
# binder calls or the service connection meets the dead process first. The death itself blocks the app's
# network, and JobScheduler telling the run so can come first: "host crashed when trying to inform of
# network change" (run 45874052666).
DIED = ("unexpectedly disconnected", "binding died", "host crashed when trying to inform of network change",
        "host crashed when trying to stop")
HOMESERVER_MISSING = "Can't reach your homeserver"
SOME_MISSING = "Some services can't be reached"
# The texts the list of missing parts may hold: those the chip names (map/MapNotices.kt `partsOnTheChip`).
PART_TEXTS = [HOMESERVER_MISSING, "Can't reach Pubky places", "Can't reach street-level photos"]


def notice_chip(nodes):
    """The node of the map's missing-services notice in `nodes`: "Can't reach your homeserver" or
    "Some services can't be reached"; None when neither shows. By `is None`, not `or`: an XML
    element without children is false."""
    for text in (HOMESERVER_MISSING, SOME_MISSING):
        node = next((n for n in nodes if text in (n.get("content-desc") or "", n.get("text") or "")), None)
        if node is not None:
            return node
    return None


def resolves(dev, host):
    out = dev.shell(f"ping -c 1 -W 2 {host}", timeout=30)
    if "unknown host" in out:
        return False
    return f"PING {host}" in out


# How long the phone gets to have its network, and how long it must keep it before the test goes on.
# The one drop seen came 2.2 s after Wi-Fi was validated and about 3 s after a passing check (run
# 46040293875); 10 s covers that with room. With the network up from the start a case takes about
# 14-15 s from the script's start to its "blocked on the phone" line (run 46519872841: 13.8 s `synonym`,
# 15.0 s `openfreemap`, with the checks of the blocked names); each case's log says how long its wait took.
NETWORK_WAIT_S = 120
NETWORK_SETTLE_S = 10


class NetworkWait(NamedTuple):
    """How a wait for the phone's network ended. `problem`: None once it was up, else what was wrong;
    `seconds`: how long it took; `misses`: the rounds of checks in which a host did not resolve."""
    problem: Optional[str]
    seconds: float
    misses: int


def await_network(resolves, hosts, wait=NETWORK_WAIT_S, settle=NETWORK_SETTLE_S, now=time.monotonic,
                  sleep=time.sleep):
    """Waits until every one of `hosts` has kept resolving (`resolves(host)`) for `settle` s; a check where
    one does not (a miss) starts the settle time again. Its NetworkWait has no problem then, or what was
    wrong when the network was not up after `wait` s (a network that is up then gets its settle time, and
    fails on its next miss).

    One check that resolves does not prove the phone has its network: after the emulator boots from its
    snapshot, Wi-Fi can connect and drop again (run 46040293875 attempt 1: Wi-Fi validated at 17:45:24.8,
    tiles.versatiles.org resolved at 17:45:27, the phone dropped Wi-Fi itself at 17:45:27.0, and the check
    made right after that failed the test).
    """
    started = now()
    deadline = started + wait
    up_since = None
    was_up = False
    misses = 0
    while True:
        missing = [host for host in hosts if not resolves(host)]
        checked = now()
        if missing:
            up_since = None
            misses += 1
        elif up_since is None:
            up_since = checked
            was_up = True
        if up_since is not None and checked - up_since >= settle:
            return NetworkWait(None, checked - started, misses)
        if missing and checked >= deadline:
            names = ", ".join(missing)
            verb = "does" if len(missing) == 1 else "do"
            if was_up:
                problem = f"the phone's network did not stay up for {settle} s in {wait} s ({names} {verb} not resolve)"
            else:
                problem = f"{names} {verb} not resolve on the phone after {wait} s"
            return NetworkWait(problem, checked - started, misses)
        sleep(2)


def wifi_state(status):
    """What `adb shell cmd wifi status` says of the phone's Wi-Fi, in one line: its "Wifi is ..." lines
    (enabled or disabled; connected to which network, or not connected), else its first line.

    A wait that fails then says whether Wi-Fi was off, on but not connected, or connected while names
    did not resolve, which points to the DNS server on the runner rather than the phone's Wi-Fi.
    Connected means the phone joined the network, not that Android validated it."""
    lines = [line.strip() for line in status.splitlines() if line.strip()]
    said = [line for line in lines if line.startswith("Wifi is ")]
    return "; ".join(said or lines[:1]) or "cmd wifi status said nothing"


# What a run with `--boot-again-without-network` writes to its step's outputs ($GITHUB_OUTPUT) when the
# phone had no network: android.yml then runs the case once more on a new boot.
BOOT_AGAIN = "network=missing"


def boot_again_output(args, environ):
    """The step's output file ($GITHUB_OUTPUT) when `args` (the script's arguments after the out
    directory) ask for a new boot on a boot without network, else None: that boot fails."""
    return (environ.get("GITHUB_OUTPUT") or None) if "--boot-again-without-network" in args else None


def without_network(dev, problem, output):
    """Ends a run whose phone had no network (`problem`, the wait's message). With `output` (the step's
    $GITHUB_OUTPUT file, given when the workflow boots the emulator again for the case), saves the boot's
    log, writes BOOT_AGAIN there and warns, and the run ends without a failure. Else `dev.fail(problem)`.

    Such a boot proves nothing and a new one has the network: in run 49628998510 the phone's DNS server
    (10.0.2.3) refused every query of the first boot for 120 s, none of them reached dnsmasq, and the
    next boot of the same job, with the same dnsmasq and emulator, resolved within seconds."""
    if not output:
        dev.fail(problem)
    dev.save_logcat()
    with open(output, "a") as outputs:
        outputs.write(BOOT_AGAIN + "\n")
    print(f"::warning::{problem}; the case runs once more on a new boot", flush=True)


def main():
    apk, fixture_file, case, out = sys.argv[1], Path(sys.argv[2]), sys.argv[3], sys.argv[4]
    dev = Device(out)
    blocked = BLOCKED + (["tiles.openfreemap.org"] if case == "openfreemap" else [])
    allowed = OPEN + ([] if case == "openfreemap" else ["tiles.openfreemap.org"])

    # The block itself, from inside the phone: the others resolve (and keep resolving), blocked names do not.
    network = await_network(lambda host: resolves(dev, host), allowed)
    try:
        # adb writes its own errors (device offline, no Wi-Fi service) to stderr: check=True raises them.
        wifi = wifi_state(dev.adb("shell", "cmd wifi status", check=True, timeout=30))
    except Exception as e:  # The state only adds to the log: a failing adb must not hide the wait's problem.
        wifi = f"cmd wifi status failed: {e}"
    if network.problem:
        problem = (f"{network.problem}, missed checks: {network.misses} (Wi-Fi: {wifi}): "
                   "no network, the test would prove nothing")
        without_network(dev, problem, boot_again_output(sys.argv[5:], os.environ))
        return
    log(f"the phone's network is up: {', '.join(allowed)} kept resolving for {NETWORK_SETTLE_S} s, "
        f"after a wait of {network.seconds:.1f} s, missed checks: {network.misses} (Wi-Fi: {wifi})")
    for host in blocked:
        if resolves(dev, host):
            dev.fail(f"{host} still resolves on the phone: the Synonym block does not work")
    log(f"blocked on the phone: {', '.join(blocked)}; open: {', '.join(allowed)}")

    session = json.loads(fixture_file.read_text())
    seed = {
        "secret": session["secret"],
        "publicKey": session["publicKey"],
        "name": NAME,
        "tags": [{"place": p, "label": l} for p, l in TAGS],
        "bookmarks": [{"place": SAVED}],
    }
    dev.install(apk)
    dev.shell(f"am force-stop {PKG}")
    dev.write_app_file("ci-fixture.json", json.dumps(seed).encode())
    dev.clear_logs()
    dev.start_app()
    if dev.wait_for("Show my location", 60) is None:
        dev.fail("the map screen did not appear")
    dev.check_alive("map screen")

    dev.wait_for_map("map")
    credits = open_credits(dev, "map-credits")
    if case == "openfreemap":
        if "VersaTiles" not in credits or "OpenFreeMap" in credits:
            dev.fail(f"with OpenFreeMap blocked the map should draw from VersaTiles; credits shown: {credits!r}")
        log("the map draws from VersaTiles, the next style in the list")
    elif "OpenFreeMap" not in credits:
        dev.fail(f"the map should draw from OpenFreeMap (not a Synonym host); credits shown: {credits!r}")

    # The session cannot be restored (homeserver lookup and every Synonym host blocked): the chip names
    # the homeserver, or says "Some services can't be reached" once Pubky places are missing too.
    deadline = time.time() + 150
    chip = None
    while chip is None and time.time() < deadline:
        nodes = dev.dump("notice")
        chip = next((text for text in (HOMESERVER_MISSING, SOME_MISSING) if dev.find(nodes, text) is not None), None)
        if chip is None:
            time.sleep(2)
    if chip is None:
        dev.fail(f"no notice {HOMESERVER_MISSING!r} or {SOME_MISSING!r} on the map")
    dev.screenshot("map-degraded")
    dev.check_alive("missing services notice")
    log(f"the notice says {chip!r}")
    # Another part (Pubky places) can go missing between the read and the tap, and the chip then says
    # "Some services can't be reached": each try taps whichever of the two texts is on screen.
    opened = False
    for _ in range(3):
        node = notice_chip(dev.dump("notice-tap"))
        if node is None:
            time.sleep(2)
            continue
        dev.tap_node(node)
        if dev.wait_for("Try again", 15) is not None:
            opened = True
            break
    if not opened:
        dev.fail(f"a tap on the notice {chip!r} did not open the list of missing parts")
    listed = [text for text in dev.texts(dev.dump("missing-parts")) if text in PART_TEXTS]
    dev.screenshot("map-missing-parts")
    if HOMESERVER_MISSING not in listed:
        dev.fail(f"the list of missing parts does not name the homeserver: {listed!r}")
    log(f"the list names each missing part: {listed!r}")
    dev.back()
    if dev.wait_for("Show my location", 15) is None or dev.wait_for("Try again", 2) is not None:
        dev.fail("Back did not close the list of missing parts")
    log("the notice names what is missing; the map stays")

    if dev.tap_to("You", NAME, 20) is None:
        dev.fail("You does not show the signed-in user from the cache")
    if dev.wait_for("Your homeserver can't be reached. Showing this phone's copy.", 5) is None:
        dev.fail("the You page does not say the homeserver is unreachable")
    nodes = dev.dump("you")
    shown = dev.texts(nodes)
    # No name is stored for the bookmark here, so it reads as its link in words.
    if "OpenStreetMap way 48210334" not in shown:
        dev.fail("the cached bookmark is not on the You page")
    dev.screenshot("you")
    # Tags sits at the bottom of You under Bookmarks, Collections and Posts; scroll down if off-screen.
    for _ in range(3):
        if all(label in shown for _, label in TAGS):
            break
        dev.shell("input", "swipe", "540", "1700", "540", "500", "250")
        nodes = dev.dump("you-tags")
        shown = dev.texts(nodes)
    for _, label in TAGS:
        if label not in shown:
            dev.fail(f"the cached tag {label!r} is not on the You page")
    dev.check_alive("you page")
    if dev.tap_to("Settings", NAME, 20) is None:
        dev.fail("Settings does not show the signed-in user from the cache")
    if dev.wait_for("homeserver unreachable", 5, exact=False) is None:
        dev.fail("the Settings account row does not say the homeserver is unreachable")
    dev.screenshot("settings")
    if dev.tap_to(NAME, "Your homeserver can't be reached. Showing this phone's copy.", 20) is None:
        dev.fail("the Account page does not say it shows saved data")
    dev.screenshot("account")
    dev.check_alive("account page")
    dev.back()
    dev.back()
    dev.back()
    if dev.wait_for("Show my location", 15) is None:
        dev.fail("back did not return to the map")
    dev.check_alive("back on the map")
    if case == "synonym":
        outbox_wakes_the_closed_app(dev)
    dev.check_strict_mode(f"synonym-blocked, {case}")
    dns_dir = os.environ.get("DNS_DIR") or (
        f"{os.environ['RUNNER_TEMP']}/dns" if os.environ.get("RUNNER_TEMP") else None
    )
    if case == "openfreemap" and dns_dir:
        dev.save_logcat("logcat-openfreemap.txt")
        synonym_domains = (os.environ.get("SYNONYM_DOMAINS") or "").split() or BLOCKED
        automatic_map_retry(dev, dns_dir, synonym_domains)
    log(f"synonym-blocked ({case}) passed")


def open_credits(dev, dump_name):
    """Opens Map data from the credits chip, reads its texts, goes back to the map, and returns them."""
    chip = dev.wait_for("Map data", 15, exact=False)
    if chip is None:
        dev.fail("no credits chip on the map")
    dev.tap_node(chip)
    if dev.wait_for("Report a map error", 15) is None:
        dev.fail("the credits chip did not open Map data")
    credits = " ".join(dev.texts(dev.dump(dump_name)))
    dev.back()
    if dev.wait_for("Show my location", 15) is None:
        dev.fail("Back did not close Map data")
    return credits


def retry_notice_shown(dev, nodes):
    """Whether the map shows "The map could not load" with its Retry button."""
    return (dev.find(nodes, "The map could not load") is not None
            and dev.find(nodes, "Retry") is not None)


def map_recovered_without_retry(dev, nodes):
    """Whether the map screen is shown (not an empty dump) and the blank-map notice is gone."""
    return (dev.find(nodes, "Show my location") is not None
            and dev.find(nodes, "The map could not load") is None
            and dev.find(nodes, "Retry") is None)


def set_blocked_hosts(dns_dir, domains):
    """Replaces the runner's blocking dnsmasq with one blocking `domains`."""
    script = str(HERE / "block-hosts.sh")
    subprocess.run(["bash", script, "stop", str(dns_dir)], check=True)
    subprocess.run(["bash", script, "start", str(dns_dir), *domains], check=True)


def automatic_map_retry(dev, dns_dir, synonym_domains, set_hosts=set_blocked_hosts, is_open=resolves,
                        set_airplane=None, now=time.time, sleep=time.sleep):
    """Blocks both map style hosts, sees 'The map could not load', unblocks them, and waits for
    the map to draw by automatic retry without tapping Retry."""
    toggle_airplane = set_airplane or airplane
    dev.shell(f"am force-stop {PKG}")
    dev.shell(f"pm clear {PKG}")
    # Bounce airplane mode around reconfiguring dnsmasq so Android's netd drops any positive DNS
    # entries cached from earlier in this boot (e.g. tiles.versatiles.org).
    toggle_airplane(dev, True)
    set_hosts(dns_dir, [*synonym_domains, *STYLE_HOSTS])
    toggle_airplane(dev, False)
    net = await_network(lambda host: is_open(dev, host), ["openstreetmap.org"], settle=2, now=now, sleep=sleep)
    if net.problem:
        dev.fail(f"network did not return after blocking style hosts: {net.problem}")
    for host in STYLE_HOSTS:
        if is_open(dev, host):
            dev.fail(f"{host} still resolves on the phone: the style-hosts block does not work")
    dev.clear_logs()
    dev.start_app()

    deadline = now() + 60
    shown = False
    while now() < deadline:
        if retry_notice_shown(dev, dev.dump("map-retry-blocked")):
            shown = True
            break
        sleep(2)
    if not shown:
        dev.fail("with both map style hosts blocked, 'The map could not load' with Retry did not appear")
    dev.screenshot("map-retry-blocked")
    dev.check_alive("map retry blocked")

    set_hosts(dns_dir, list(synonym_domains))
    log("style hosts unblocked; waiting for automatic map retry without tapping Retry")

    deadline = now() + 120
    recovered = False
    while now() < deadline:
        if map_recovered_without_retry(dev, dev.dump("map-retry-wait")):
            recovered = True
            break
        sleep(3)
    if not recovered:
        dev.fail("after unblocking the map style hosts, the map did not recover on its own within 120 s")
    dev.wait_for_map("map-retry-recovered")
    credits = open_credits(dev, "map-retry-credits")
    if "OpenFreeMap" not in credits and "VersaTiles" not in credits:
        dev.fail(f"automatic retry did not draw a map style; credits shown: {credits!r}")
    log(f"automatic map retry drew the map without tapping Retry (credits: {credits})")
    dev.check_alive("map retry recovered")
    dev.check_strict_mode("synonym-blocked, map-retry")


def app_pid(dev):
    return dev.shell(f"pidof {PKG}").strip()


def airplane(dev, on):
    dev.shell(f"cmd connectivity airplane-mode {'enable' if on else 'disable'}")
    want = "1" if on else "0"
    deadline = time.time() + 30
    while time.time() < deadline and dev.shell("settings get global airplane_mode_on").strip() != want:
        time.sleep(1)
    if dev.shell("settings get global airplane_mode_on").strip() != want:
        dev.fail(f"airplane mode did not turn {'on' if on else 'off'}")


def outbox_wakes_the_closed_app(dev):
    """A write made without a network keeps a job; when the network is back, Android starts the closed app for it."""
    airplane(dev, True)
    # To the app itself: on this image Google Maps also opens geo: links, so a plain VIEW asks which app.
    started = dev.adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", f"'{WAITING_PLACE}'",
                      "-p", PKG, check=False)
    if "Error" in started:
        dev.fail(f"the geo: link did not reach the app: {started.strip()}")
    dev.tap("Bookmark", timeout=30)
    if dev.wait_for("Bookmarked", 15) is None:
        dev.fail("the place page does not show the place as bookmarked")
    dev.screenshot("saved-waiting")
    deadline = time.time() + 30
    jobs = ""
    while time.time() < deadline and not REGISTERED.search(jobs):
        time.sleep(2)
        jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
    (dev.out / "jobs.txt").write_text(jobs)
    if not REGISTERED.search(jobs):
        dev.fail("a write waits for a connection but no outbox job is registered (jobs.txt)")
    log("the waiting write keeps an outbox job")

    # Closed: off the screen, then the process killed (as Android does to a background app).
    dev.shell("input keyevent KEYCODE_HOME")
    time.sleep(2)
    before = app_pid(dev)
    if not before:
        dev.fail("the app's process is not running before it is killed")
    starts_before = len(STARTED.findall(dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)))
    dev.shell(f"run-as {PKG} kill {before}")
    deadline = time.time() + 20
    while time.time() < deadline and app_pid(dev):
        time.sleep(1)
    if app_pid(dev):
        dev.fail(f"the app's process {before} did not end")
    log("the app is closed; the network comes back")

    airplane(dev, False)
    deadline = time.time() + 180
    after = ""
    while time.time() < deadline:
        after = app_pid(dev)
        if after:
            break
        time.sleep(3)
    jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
    (dev.out / "jobs-after.txt").write_text(jobs)
    (dev.out / "standby-bucket.txt").write_text(dev.shell(f"am get-standby-bucket {PKG}") + "\n")
    if not after:
        dev.fail("with the network back, the closed app was not started for its waiting write (jobs-after.txt)")
    verify_outbox_proc_start(dev, after, "outbox-start.txt")
    if len(STARTED.findall(jobs)) <= starts_before:
        dev.fail(f"no new run of the outbox job after the network came back ({starts_before} before; jobs-after.txt)")
    log(f"with the network back, Android started the closed app (pid {before} -> {after}) for its outbox job")
    dev.start_app()
    if dev.wait_for("Show my location", 60) is None:
        dev.fail("the map screen did not appear after the outbox job ran")
    dev.check_alive("map after the outbox job")
    outbox_retries_the_closed_app(dev)
    outbox_backoff_reruns_the_closed_app(dev)


def seconds(age):
    """An age as dumpsys writes it ("2m12s915ms", "172ms") in seconds."""
    parts = dict((unit, int(n)) for n, unit in re.findall(r"(\d+)(ms|d|h|m|s)", age))
    return (parts.get("d", 0) * 86400 + parts.get("h", 0) * 3600 + parts.get("m", 0) * 60 + parts.get("s", 0)
            + parts.get("ms", 0) / 1000)


def job_events(jobs, job_id=1):
    """Chronological `(kind, rest, age_s)` history entries of `OutboxJobService` job `job_id`."""
    return [(m.group("kind"), m.group("rest").strip(), seconds(m.group("age")))
            for m in HISTORY.finditer(jobs) if m.group("id") == str(job_id)]


def history(jobs, kind, job_id=1):
    """How long ago (s) each START or STOP of the outbox job (or its guard, job 2) in the job history was."""
    return [(rest, age) for event_kind, rest, age in job_events(jobs, job_id) if event_kind == kind]


def job_block(jobs, job_id):
    """The registered `JOB #.../<job_id>` block from `dumpsys jobscheduler`, or None when absent."""
    match = re.search(rf"^\s*JOB #u\d+a\d+/{job_id}: .*?(?=^\s*JOB #|^\S|\Z)", jobs, re.M | re.S)
    return match.group(0) if match else None


def enqueued(jobs, job_id):
    """How long ago (s) the registered job `job_id` was scheduled, None when it is not registered."""
    block = job_block(jobs, job_id)
    age = block and re.search(r"Enqueue time: -(\S+)", block)
    return seconds(age.group(1)) if age else None


def backoff_earliest_s(jobs, job_id=1):
    """Signed seconds until `Run time: earliest=...` of registered job `job_id`, or None when none/absent."""
    block = job_block(jobs, job_id)
    if not block:
        return None
    match = re.search(r"Run time: earliest=([+-][^,\s]+|none)", block)
    if not match or match.group(1) == "none":
        return None
    raw = match.group(1)
    value = seconds(raw[1:])
    return value if raw.startswith("+") else -value


def backoff_ready_after_finished(jobs):
    """`(stop_age_s, earliest_s)` once job 1's latest history entry is `STOP ... app called jobFinished`
    and its registered job holds a backoff `earliest`; None otherwise."""
    events = job_events(jobs, 1)
    if not events:
        return None
    kind, rest, stop_age = events[-1]
    if kind != "STOP" or rest != "app called jobFinished":
        return None
    earliest = backoff_earliest_s(jobs, 1)
    return (stop_age, earliest) if earliest is not None else None


def backoff_started_after_finished(jobs):
    """Ages (s) of job 1 `START` entries recorded after its latest `STOP ... app called jobFinished`."""
    events = job_events(jobs, 1)
    last_finished = max((i for i, (kind, rest, _) in enumerate(events)
                         if kind == "STOP" and rest == "app called jobFinished"), default=-1)
    if last_finished < 0:
        return []
    return [age for kind, _, age in events[last_finished + 1:] if kind == "START"]


def backoff_wait_limit(earliest_s):
    """Maximum seconds after `jobFinished` to wait for the backoff rerun: `earliest` plus room for
    Android 15 `TimeController` (`AlarmManager.WINDOW_HEURISTIC` ~0.75 * delay and 30 s coalescing)."""
    delay = max(earliest_s, 0.0)
    return delay + max(60.0, 0.75 * delay + 30.0)


def verify_outbox_proc_start(dev, pid, out_name):
    """Checks ActivityManager/events logcat for `pid` starting for `OutboxJobService` and writes `out_name`."""
    log_lines = dev.adb("logcat", "-d", "-b", "all", check=False, timeout=120).splitlines()
    reasons = [line for line in log_lines
               if JOB_SERVICE in line and (f"Start proc {pid}:" in line or f",{pid}," in line)]
    (dev.out / out_name).write_text("\n".join(reasons) + "\n")
    if not reasons:
        dev.fail(f"process {pid} was not started for the outbox job ({out_name}, logcat.txt)")


def kill_in_background(dev, log_name, require_running=True, now=time.time, sleep=time.sleep):
    """Moves the app off-screen if resumed, kills its process, and checks ActivityManager saw a background death.

    Returns the killed pid ("" when none ran) and the time right before the kill was sent: Android can start the
    job again a few ms after the process died, long before this function is done, and that start counts."""
    if PKG in dev.shell("dumpsys activity activities | grep -i resumedactivity"):
        dev.shell("input keyevent KEYCODE_HOME")
        deadline = now() + 15
        while now() < deadline and PKG in dev.shell("dumpsys activity activities | grep -i resumedactivity"):
            sleep(1)
        sleep(2)
    before = app_pid(dev)
    if not before:
        if require_running:
            dev.fail("the app's process is not running before it is killed again")
        return "", now()
    killed = now()
    dev.shell(f"run-as {PKG} kill {before}")
    deadline = killed + 20
    while now() < deadline and app_pid(dev) == before:
        sleep(1)
    if app_pid(dev) == before:
        dev.fail(f"the app's process {before} did not end")
    # ActivityManager names the state the process died in: "Process <pkg> (pid <pid>) has died: prcl TRNB".
    died_as = [line for line in dev.adb("logcat", "-d", "-b", "all", "-s", "ActivityManager:I", check=False,
                                        timeout=120).splitlines()
               if f"Process {PKG} (pid {before}) has died" in line]
    (dev.out / log_name).write_text("\n".join(died_as) + "\n")
    if not died_as or " TOP" in died_as[-1]:
        dev.fail(f"the app was not killed in the background ({log_name}: {died_as[-1:]})")
    return before, killed


def died_since(jobs, since_kill):
    """The reasons of the runs of the outbox job that ended because their process died, in the last
    `since_kill` s of the job history."""
    return [rest.strip() for rest, age in history(jobs, "STOP")
            if age < since_kill and rest.strip() in DIED]


def rerun_after_kill(jobs, since_kill):
    """How the outbox job ran again after its process was killed during a run, from `dumpsys jobscheduler`
    taken `since_kill` s after the kill: "guard" (the run's guard job ran, which scheduled the job anew),
    "android" (Android restarted the crashed job service itself and ran the job, and the new run set its
    own guard), or None while neither has happened.

    Android does either for the same kill: after "Scheduling restart of crashed service" it restarts the
    service at once on some runs and not at all on others, where the guard runs. So a run of this test
    does not always see the guard run; what the guard does when due is OutboxJobTest's (guardRun,
    startJob).
    """
    restarts = [age for _, age in history(jobs, "START") if age < since_kill]
    if not restarts:
        return None
    if any(age < since_kill for _, age in history(jobs, "START", job_id=2)):
        return "guard"
    # The killed run's own guard stays registered until a new run schedules its own; a guard scheduled
    # after the latest start belongs to that run (it schedules one as it starts, runOutbox).
    guard = enqueued(jobs, 2)
    return "android" if guard is not None and guard <= min(restarts) else None


def active_run(jobs):
    """Whether `dumpsys jobscheduler` lists a run of the outbox job under "Active jobs" that started less
    than 20 s ago, so it is still going when the app is killed a few seconds later (a run lasts 60 s)."""
    active = jobs.split("Active jobs:", 1)[1].split("Idle contexts", 1)[0] if "Active jobs:" in jobs else ""
    if re.search(r"Slot #\d+.*#u\d+a\d+/1 \S*OutboxJobService", active) is None:
        return False
    starts = [age for _, age in history(jobs, "START")]
    return bool(starts) and min(starts) < 20


def outbox_retries_the_closed_app(dev):
    """The homeserver stays unreachable: a run of the job killed with the app closed is run again."""
    # Every Synonym host is blocked, so no run can send and each one lasts its whole minute; Android
    # runs the job again after a backoff (30 s, doubling). Wait until a run is going: the bug this
    # checks is a process that dies during a run.
    deadline = time.time() + 180
    jobs = ""
    while time.time() < deadline and not active_run(jobs):
        time.sleep(2)
        jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
    (dev.out / "jobs-retry-before.txt").write_text(jobs)
    if not active_run(jobs):
        dev.fail("no run of the outbox job is going while the write waits (jobs-retry-before.txt)")
    if "expeditedQuotaApproved: true" not in jobs:
        dev.fail("the outbox job is not an expedited one (jobs-retry-before.txt)")
    # Off the screen first: a process that dies on top makes JobScheduler look at the app's jobs again
    # (its state changes), one that dies in the background, as Android kills it, does not.
    before, killed = kill_in_background(dev, "outbox-killed.txt")
    log("the app is closed during a run of its outbox job, while its write still cannot be sent")
    # Android starts the app again and runs the job: at once, when it restarts the crashed service itself,
    # or for the run's guard job (after 90 s), which schedules the outbox job anew (rerun_after_kill). The
    # job's state is kept every 30 s, so a missed run can be read from the artifacts.
    after = ""
    how = None
    snapshot = 0
    while time.time() < killed + 300:
        if time.time() >= killed + 30 * snapshot:
            jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
            (dev.out / f"jobs-retry-{30 * snapshot:03d}s.txt").write_text(jobs)
            snapshot += 1
        after = app_pid(dev)
        if after and after != before:
            jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
            how = rerun_after_kill(jobs, time.time() - killed)
            if how:
                break
        time.sleep(3)
    (dev.out / "jobs-retry-after.txt").write_text(jobs)
    (dev.out / "standby-bucket.txt").write_text(dev.shell(f"am get-standby-bucket {PKG}") + "\n")
    since_kill = time.time() - killed
    if not died_since(jobs, since_kill):
        dev.fail("the kill did not end a run of the outbox job (no STOP naming a dead process since the kill; "
                 "jobs-retry-after.txt)")
    if not after or after == before:
        dev.fail(f"the killed app was not started again for its waiting write (pid {before}; jobs-retry-*.txt)")
    restarted = [age for _, age in history(jobs, "START") if age < since_kill]
    if not restarted:
        dev.fail(f"no run of the outbox job since the kill, {since_kill:.0f} s ago: neither Android nor the run's "
                 "guard job started it (jobs-retry-after.txt)")
    if not how:
        dev.fail("the outbox job ran again after the kill, but no dump showed the guard job run or a guard "
                 "scheduled after the latest start (jobs-retry-*.txt)")
    verify_outbox_proc_start(dev, after, "outbox-retry.txt")
    if not REGISTERED.search(jobs):
        dev.fail("the outbox job is gone while the write still waits (jobs-retry-after.txt)")
    by = ("for the run's guard job, which scheduled the outbox job anew" if how == "guard"
          else "itself, restarting the crashed job service")
    log(f"Android started the killed app again (pid {before} -> {after}) {by}; the outbox job ran again "
        f"about {since_kill - max(restarted):.0f} s after the kill")


def outbox_backoff_reruns_the_closed_app(dev, now=time.monotonic, sleep=time.sleep):
    """After a run ends with `jobFinished(reschedule=true)`, Android runs the backoff rerun on time.

    Never polls `dumpsys jobscheduler` past `Run time: earliest`: on Android 15 `dumpLocked` calls
    `TimeController.evaluateStateLocked`, which satisfies `TIMING_DELAY` and removes the job from
    `mTrackedJobs` without notifying `JobSchedulerService`, causing the delay alarm to miss the job
    and stall it indefinitely (`Ready: true`, `!pending=true`). Instead we wait out the 60 s run,
    read `earliest` while it is still > 5 s away, close the app, poll `pidof` only, and inspect
    `dumpsys jobscheduler` once after the restart (or deadline)."""
    jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
    dumped_at = now()
    ready = backoff_ready_after_finished(jobs)
    if ready is None:
        starts = [age for _, age in history(jobs, "START")]
        start_age = min(starts) if starts else 0.0
        if start_age < 58.0:
            sleep(58.0 - start_age)
        deadline = now() + 45.0
        while now() < deadline:
            jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
            dumped_at = now()
            ready = backoff_ready_after_finished(jobs)
            if ready is not None:
                break
            sleep(2)
    (dev.out / "jobs-backoff-before.txt").write_text(jobs)
    if ready is None:
        dev.fail("the outbox job run did not finish with jobFinished(reschedule=true) (jobs-backoff-before.txt)")
    stop_age, earliest_s = ready
    if earliest_s <= 5.0:
        dev.fail(f"the post-jobFinished dump ran too close to or past Run time: earliest ({earliest_s:.1f} s); "
                 "dumpsys would trigger Android 15 TimeController.evaluateStateLocked (jobs-backoff-before.txt)")
    before, _ = kill_in_background(dev, "outbox-backoff-killed.txt", require_running=False, now=now, sleep=sleep)
    finished_at = dumped_at - stop_age
    delay_after_finished = stop_age + earliest_s
    limit_s = backoff_wait_limit(delay_after_finished)
    deadline = finished_at + limit_s
    after = ""
    while now() < deadline:
        after = app_pid(dev)
        if after and after != before:
            break
        sleep(2)
    jobs = dev.shell(f"dumpsys jobscheduler {PKG}", timeout=60)
    (dev.out / "jobs-backoff-after.txt").write_text(jobs)
    if not after or (before and after == before):
        dev.fail(f"the closed app was not started again within {limit_s:.0f} s after jobFinished "
                 f"(earliest +{delay_after_finished:.1f} s; jobs-backoff-after.txt)")
    restarts = backoff_started_after_finished(jobs)
    if not restarts:
        dev.fail("the app started after backoff, but dumpsys jobscheduler shows no START of OutboxJobService "
                 "after app called jobFinished (jobs-backoff-after.txt)")
    verify_outbox_proc_start(dev, after, "outbox-backoff.txt")
    if not REGISTERED.search(jobs):
        dev.fail("the outbox job is gone while the write still waits (jobs-backoff-after.txt)")
    since_finished = now() - finished_at
    log(f"after jobFinished(reschedule=true), Android started the closed app again (pid {before or 'closed'} -> "
        f"{after}) ~{since_finished:.0f} s later (earliest +{delay_after_finished:.1f} s)")


if __name__ == "__main__":
    run(main, sys.argv[4])
