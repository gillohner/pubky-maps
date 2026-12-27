#!/usr/bin/env python3
"""Checks how scripts/ci/synonym-blocked.py reads `dumpsys jobscheduler` after it killed the app during a
run of the outbox job, on excerpts of real dumps. How the job ran again (rerun_after_kill), run
45837259115: Android restarted the crashed job service at once on attempt 1 and the run's guard job ran
on attempt 2; both count, a restart whose run has not set its own guard yet waits, and no start since
the kill waits. That the kill ended a run (died_since), runs 45837259115 and 45874052666: a STOP naming
a dead process counts whichever way Android noticed it, other stops and stops before the kill do not.
How it waits for the phone's network (await_network), on a fake clock: a name that resolved once and
then not (Wi-Fi dropping after the boot, run 46040293875) is waited for until it kept resolving, and
the wait says how long it took and how many checks missed. How it names the phone's Wi-Fi state for
the log (wifi_state), on `cmd wifi status` as Android 15 writes it. How it finds the map's
missing-services notice (notice_chip) on a dump.
How it reads a closed-app `jobFinished(reschedule=true)` backoff rerun (`job_events`, `backoff_earliest_s`,
`backoff_ready_after_finished`, `backoff_started_after_finished`, `backoff_wait_limit`, and
`outbox_backoff_reruns_the_closed_app` without polling `dumpsys jobscheduler` past `earliest`).
CI: android.yml, build job.

Usage: synonym-blocked-check.py
"""
import contextlib
import importlib.util
import io
import re
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
spec = importlib.util.spec_from_file_location("synonym_blocked", HERE / "synonym-blocked.py")
blocked = importlib.util.module_from_spec(spec)
spec.loader.exec_module(blocked)
failures = []


def expect(got, want, what):
    if got != want:
        failures.append(f"{what}: {got!r}, not {want!r}")


def dump(jobs, history):
    """A `dumpsys jobscheduler` as Android 15 writes it, with only the parts the script reads."""
    return ("Registered 165 jobs:\n" + "".join(jobs)
            + "PrefetchController:\n  Cached launch times:\n\n  Job history:\n" + "".join(history)
            + "Pending queue:\n  None\n")


def job(job_id, key, enqueue):
    return (f"  JOB #u0a209/{job_id}: {key} to.pubky.maps/.android.OutboxJobService\n"
            "    u0a209 tag=*job*/to.pubky.maps/.android.OutboxJobService\n"
            "    Source: uid=u0a209 user=0 pkg=to.pubky.maps\n"
            f"    Enqueue time: -{enqueue}\n"
            "    Ready: false (job=true user=true !restricted=true !pending=true !active=false)\n")


def entry(age, kind, job_id, rest=""):
    return f"  {age:>17}   {kind:>5}: #u0a209/{job_id} to.pubky.maps/.android.OutboxJobService{rest}\n"


killed_run = [entry("-41s582ms", "START", 1), entry("-30s541ms", "STOP", 1, " unexpectedly disconnected")]

# Attempt 1, jobs-retry-030s.txt (30.5 s after the kill): Android started job 1 18 ms after the kill's STOP,
# and that run scheduled its own guard 0.66 s later.
android = dump([job(1, "b7bfa85", "30s533ms"), job(2, "4632718", "29s865ms")],
               killed_run + [entry("-30s523ms", "START", 1)])
expect(blocked.rerun_after_kill(android, 30.6), "android", "Android restarted the service (attempt 1)")

# Attempt 1, jobs-retry-000s.txt (0.2 s after the kill): restarted, but the guard registered is still the
# killed run's (scheduled before the restart), so it waits for the new run's.
early = dump([job(1, "b7bfa85", "173ms"), job(2, "efda89e", "10s443ms")],
             [entry("-11s231ms", "START", 1), entry("-190ms", "STOP", 1, " unexpectedly disconnected"),
              entry("-172ms", "START", 1)])
expect(blocked.rerun_after_kill(early, 0.2), None, "restart before its run set a guard")

# The same restart with no guard registered at all.
expect(blocked.rerun_after_kill(dump([job(1, "b7bfa85", "173ms")], killed_run[:1] + [
    entry("-190ms", "STOP", 1, " unexpectedly disconnected"), entry("-172ms", "START", 1)]), 0.2),
    None, "restart with no guard")

# Attempt 2, jobs-retry-after.txt (about 133 s after the kill): the guard ran, then job 1.
guard = dump([job(1, "6164734", "2s971ms"), job(2, "572afa3", "2s967ms")],
             [entry("-2m23s383ms", "START", 1), entry("-2m12s915ms", "STOP", 1, " unexpectedly disconnected"),
              entry("-3s471ms", "START", 2), entry("-2s975ms", "START", 1),
              entry("-2s974ms", "STOP", 2, " onStartJob returned false")])
expect(blocked.rerun_after_kill(guard, 133.0), "guard", "the guard job ran (attempt 2)")

# Attempt 2, jobs-retry-000s.txt and jobs-retry-030s.txt: no restart, the killed run's start (before the
# kill) and its guard (registered, not due yet) do not count.
killed_start = dump([job(1, "2386ea8", "177ms"), job(2, "f55bef4", "9s983ms")],
                    [entry("-10s660ms", "START", 1), entry("-192ms", "STOP", 1, " unexpectedly disconnected")])
expect(blocked.rerun_after_kill(killed_start, 0.2), None, "no start since the kill (0 s)")
waiting = dump([job(1, "2386ea8", "30s343ms"), job(2, "f55bef4", "40s149ms")],
               [entry("-40s821ms", "START", 1), entry("-30s353ms", "STOP", 1, " unexpectedly disconnected")])
expect(blocked.rerun_after_kill(waiting, 30.4), None, "no start since the kill (30 s)")

# Made up: Android restarted the service, that run was stopped, and the next run has not set its guard
# yet; a guard scheduled before the latest start is not that run's.
second = dump([job(1, "b7bfa85", "5s"), job(2, "4632718", "39s")],
              killed_run + [entry("-40s", "START", 1), entry("-6s", "STOP", 1, " stopped by the system"),
                            entry("-5s", "START", 1)])
expect(blocked.rerun_after_kill(second, 40.5), None, "a guard from before the latest start")

# That the kill ended a run. Run 45837259115: Android's service connection saw the process die.
expect(blocked.died_since(waiting, 30.4), ["unexpectedly disconnected"], "died: unexpectedly disconnected")
# Run 45874052666, jobs-retry-after.txt (about 82 s after the kill): Android met the dead process first
# when it told the run of a network change; then the guard ran and scheduled job 1 anew.
network = dump([job(1, "db7f313", "1s216ms"), job(2, "dbf84e", "1s210ms")],
               [entry("-1m32s540ms", "START", 1),
                entry("-1m21s550ms", "STOP", 1, " host crashed when trying to inform of network change"),
                entry("-1s778ms", "START", 2), entry("-1s219ms", "START", 1),
                entry("-1s217ms", "STOP", 2, " onStartJob returned false")])
expect(blocked.died_since(network, 81.6), ["host crashed when trying to inform of network change"],
       "died: host crashed when informed of a network change")
expect(blocked.rerun_after_kill(network, 81.6), "guard", "the guard job ran (run 45874052666)")
# A STOP from before the kill, and runs that ended on their own, do not count.
expect(blocked.died_since(network, 81.5), [], "died: a STOP before the kill")
expect(blocked.died_since(dump([], [entry("-6s", "STOP", 1, " stopped by the system"),
                                    entry("-1s", "STOP", 2, " onStartJob returned false")]), 7.0),
       [], "died: runs that ended on their own")
expect(blocked.died_since(dump([], [entry("-2s", "STOP", 2, " unexpectedly disconnected")]), 3.0), [],
       "died: the guard's own stop")
# Made up: the other two ways Android 15 ends a run whose process died.
expect(blocked.died_since(dump([], [entry("-2s", "STOP", 1, " binding died"),
                                    entry("-1s", "STOP", 1, " host crashed when trying to stop")]), 3.0),
       ["binding died", "host crashed when trying to stop"], "died: binding died, host crashed when stopped")

for age, want in (("172ms", 0.172), ("30s523ms", 30.523), ("2m12s915ms", 132.915), ("1h0m1s", 3601.0),
                  ("1d0h0m0s0ms", 86400.0)):
    expect(blocked.seconds(age), want, f"seconds({age})")
expect(blocked.enqueued(android, 2), 29.865, "enqueued(job 2)")
expect(blocked.enqueued(android, 1), 30.533, "enqueued(job 1)")
expect(blocked.enqueued(dump([job(1, "b7bfa85", "173ms")], []), 2), None, "enqueued(no job 2)")


class Phone:
    """A fake clock and a phone whose names resolve while `up(t, host)` is true; each check takes a second."""

    def __init__(self, up):
        self.t = 0.0
        self.up = up

    def resolves(self, host):
        self.t += 1.0
        return self.up(self.t, host)

    def now(self):
        return self.t

    def sleep(self, s):
        self.t += s


def await_network(up, hosts=("tiles.versatiles.org",)):
    """What await_network returns on a phone where names resolve while `up(t, host)`, and when."""
    phone = Phone(up)
    wait = blocked.await_network(phone.resolves, list(hosts), now=phone.now, sleep=phone.sleep)
    return wait, phone.t


def wait(problem, seconds, misses):
    return blocked.NetworkWait(problem, seconds, misses), seconds


# A check is a second, then 2 s until the next one.
# Run 46040293875 attempt 1: the first check resolves, Wi-Fi drops right after it (the log ends there, so
# its return at 20 s is made up); the test goes on only once the name kept resolving for the settle time
# after that (checks at 22..34 s). The misses are the checks at 4..19 s.
expect(await_network(lambda t, h: t <= 1 or t >= 20), wait(None, 34.0, 6), "Wi-Fi up, down, up again")
# Up from the start: on after the settle time (checks at 1..13 s), not at the first check.
expect(await_network(lambda t, h: True), wait(None, 13.0, 0), "up from the start")
# Every host is checked in each round; the settle time counts from the round's end. A round with one
# host missing is one miss.
expect(await_network(lambda t, h: True, ("a.example", "b.example")), wait(None, 14.0, 0), "two hosts up")
expect(await_network(lambda t, h: h != "b.example" or t >= 10, ("a.example", "b.example")),
       wait(None, 22.0, 2), "one of two hosts late")
expect(await_network(lambda t, h: h != "b.example", ("a.example", "b.example")),
       wait("b.example does not resolve on the phone after 120 s", 122.0, 31), "a host that never resolves")
expect(await_network(lambda t, h: False, ("a.example", "b.example")),
       wait("a.example, b.example do not resolve on the phone after 120 s", 122.0, 31), "no network, two hosts")
expect(await_network(lambda t, h: False),
       wait("tiles.versatiles.org does not resolve on the phone after 120 s", 121.0, 41), "no network")
# A network that comes up just before the wait is over gets its settle time.
expect(await_network(lambda t, h: t >= 115), wait(None, 127.0, 38), "a network up late")
# A network that comes and goes for the whole wait is no network either: it fails on its first miss after it.
expect(await_network(lambda t, h: t % 9 < 6),
       wait("the phone's network did not stay up for 10 s in 120 s (tiles.versatiles.org does not resolve)",
            124.0, 14),
       "a network that comes and goes")
# The time is the wait's own, counted from its call, not the clock's.
started_late = Phone(lambda t, h: True)
started_late.t = 500.0
expect(blocked.await_network(started_late.resolves, ["a.example"], now=started_late.now, sleep=started_late.sleep),
       blocked.NetworkWait(None, 13.0, 0), "a wait that starts at 500 s")

# `cmd wifi status` (WifiShellCommand) on the API 35 emulator: enabled and connected; enabled with no
# network; disabled (it says no more); an answer with no "Wifi is" line; none.
CONNECTED = """Wifi is enabled
Wifi scanning is always available
==== Primary ClientModeManager instance ====
Wifi is connected to "AndroidWifi"
WifiInfo: SSID: "AndroidWifi", BSSID: 00:13:10:85:fe:01, MAC: 02:15:b2:00:01:00, IP: /10.0.2.16, Security type: 0
successful tx packets: 1503
"""
NOT_CONNECTED = """Wifi is enabled
Wifi scanning is always available
==== Primary ClientModeManager instance ====
Wifi is not connected
"""
expect(blocked.wifi_state(CONNECTED), 'Wifi is enabled; Wifi is connected to "AndroidWifi"', "Wi-Fi connected")
expect(blocked.wifi_state(NOT_CONNECTED), "Wifi is enabled; Wifi is not connected", "Wi-Fi not connected")
expect(blocked.wifi_state("Wifi is disabled\nWifi scanning is only available when wifi is enabled\n"),
       "Wifi is disabled", "Wi-Fi off")
expect(blocked.wifi_state("\nUnknown command: status\nWifi (wifi) commands:\n"), "Unknown command: status",
       "no Wifi is line")
expect(blocked.wifi_state(""), "cmd wifi status said nothing", "no output")

# The notice chip on a real dump (run 49552580084): its text is a leaf node without children, which an
# `or` between two finds took for none, so the test never tapped it.
import xml.etree.ElementTree as ET  # noqa: E402
CHIP = ET.fromstring(
    '<hierarchy><node text="" clickable="true" bounds="[205,273][876,399]">'
    '<node text="Can\'t reach your homeserver" clickable="false" bounds="[305,310][776,363]" /></node>'
    '<node text="Search" bounds="[169,147][901,210]" /></hierarchy>')
nodes = list(CHIP.iter("node"))
chip = blocked.notice_chip(nodes)
expect(chip is not None and chip.get("bounds"), "[305,310][776,363]", "the homeserver notice found")
SOME = ET.fromstring('<hierarchy><node text="Some services can\'t be reached" bounds="[1,2][3,4]" /></hierarchy>')
expect(blocked.notice_chip(list(SOME.iter("node"))).get("text"), "Some services can't be reached", "several parts")
expect(blocked.notice_chip(nodes[2:]), None, "no notice")

# Closed-app backoff rerun helpers (`job_events`, `backoff_earliest_s`, `backoff_ready_after_finished`,
# `backoff_wait_limit`, `backoff_started_after_finished`, `outbox_backoff_reruns_the_closed_app`).
# Note: calling `dumpsys jobscheduler` between `earliest` and Android's delay alarm triggers AOSP
# Android 15 `TimeController.evaluateStateLocked`, so the wait loop must poll `pidof` only.
def job_with_earliest(job_id, key, enqueue, earliest):
    return (f"  JOB #u0a209/{job_id}: {key} to.pubky.maps/.android.OutboxJobService\n"
            "    u0a209 tag=*job*/to.pubky.maps/.android.OutboxJobService\n"
            "    Source: uid=u0a209 user=0 pkg=to.pubky.maps\n"
            f"    Enqueue time: -{enqueue}\n"
            f"    Run time: earliest={earliest}, latest=none, original latest=none\n"
            "    Ready: false (job=true user=true !restricted=true !pending=true !active=false)\n")


finished_only = dump(
    [job_with_earliest(1, "783f626", "1s200ms", "+28s800ms")],
    [entry("-1m2s0ms", "START", 1), entry("-1s200ms", "STOP", 1, " app called jobFinished")],
)
expect(blocked.job_events(finished_only, 1),
       [("START", "", 62.0), ("STOP", "app called jobFinished", 1.2)],
       "job_events chronological")
expect(blocked.backoff_earliest_s(finished_only, 1), 28.8, "backoff_earliest_s positive")
expect(blocked.backoff_earliest_s(dump([job_with_earliest(1, "783f626", "35s", "-5s87ms")], []), 1),
       -5.087, "backoff_earliest_s negative")
expect(blocked.backoff_earliest_s(dump([job_with_earliest(1, "783f626", "1s", "none")], []), 1),
       None, "backoff_earliest_s none")
expect(blocked.backoff_ready_after_finished(finished_only), (1.2, 28.8),
       "backoff_ready_after_finished after jobFinished")
expect(blocked.backoff_ready_after_finished(
    dump([job_with_earliest(1, "783f626", "1s", "+29s")],
         [entry("-1m", "START", 1), entry("-1s", "STOP", 1, " app called jobFinished"),
          entry("-500ms", "START", 1)])),
    None, "backoff_ready_after_finished ignores when already restarted")
expect(blocked.backoff_ready_after_finished(
    dump([job_with_earliest(1, "783f626", "1s", "none")],
         [entry("-1m", "START", 1), entry("-1s", "STOP", 1, " unexpectedly disconnected")])),
    None, "backoff_ready_after_finished ignores kill STOP")
expect(blocked.backoff_started_after_finished(finished_only), [],
       "backoff_started_after_finished empty before restart")
restarted_after_backoff = dump(
    [job_with_earliest(1, "783f626", "54s", "-24s")],
    [entry("-1m54s", "START", 1), entry("-54s", "STOP", 1, " app called jobFinished"),
     entry("-1s900ms", "START", 1)],
)
expect(blocked.backoff_started_after_finished(restarted_after_backoff), [1.9],
       "backoff_started_after_finished finds post-backoff START only")
expect(blocked.backoff_wait_limit(30.0), 90.0, "backoff_wait_limit 30s")
expect(blocked.backoff_wait_limit(60.0), 135.0, "backoff_wait_limit 60s")
expect(blocked.backoff_wait_limit(-2.0), 60.0, "backoff_wait_limit clamps negative")


class Failed(Exception):
    pass


class BackoffDevice:
    """Fake device for outbox_backoff_reruns_the_closed_app without touching adb."""

    def __init__(self, tmp_dir, dumps_sequence, pid_sequence, logcat_lines=None, resumed=""):
        self.out = Path(tmp_dir)
        self.dumps = list(dumps_sequence)
        self.pids = list(pid_sequence)
        self.t = 0.0
        self.dumpsys_calls = []
        self.shells = []
        self.logcat_lines = logcat_lines if logcat_lines is not None else [
            "ActivityManager: Start proc 5493:to.pubky.maps/u0a217 for service {to.pubky.maps/.android.OutboxJobService}"
        ]
        self.resumed = resumed

    def now(self):
        return self.t

    def sleep(self, s):
        self.t += s

    def shell(self, cmd, check=False, timeout=60):
        self.shells.append(cmd)
        if cmd == "input keyevent KEYCODE_HOME":
            self.resumed = ""
            return ""
        if cmd.startswith("dumpsys jobscheduler"):
            self.dumpsys_calls.append(self.t)
            return self.dumps.pop(0) if len(self.dumps) > 1 else self.dumps[0]
        if cmd == f"pidof {blocked.PKG}":
            return self.pids.pop(0) if len(self.pids) > 1 else self.pids[0]
        if cmd.startswith("dumpsys activity activities"):
            return self.resumed
        return ""

    def adb(self, *args, check=False, timeout=120):
        if "ActivityManager:I" in args:
            return "Process to.pubky.maps (pid 4800) has died: cch \n"
        if "logcat" in args:
            return "\n".join(self.logcat_lines)
        return ""

    def fail(self, msg):
        raise Failed(msg)


# Run 52072645286: Android started the job again 7 ms after the process died, while the script was still
# reading the log for the death. The kill is timed before it is sent, so that start counts as after it.
with tempfile.TemporaryDirectory() as tmp:
    class SlowKill(BackoffDevice):
        def shell(self, cmd, check=False, timeout=60):
            if cmd.startswith("run-as"):
                self.t += 2.0
            return super().shell(cmd, check, timeout)

    kdev = SlowKill(tmp, dumps_sequence=[""], pid_sequence=["4800", "5775"])
    kdev.t = 10.0
    expect(blocked.kill_in_background(kdev, "killed.txt", now=kdev.now, sleep=kdev.sleep), ("4800", 10.0),
           "the kill is timed before it is sent")
at_once = dump([job(1, "ef8248d", "1s900ms"), job(2, "e2ee8f8", "1s200ms")],
               [entry("-17s", "START", 1), entry("-1s907ms", "STOP", 1, " unexpectedly disconnected"),
                entry("-1s900ms", "START", 1)])
expect(blocked.rerun_after_kill(at_once, 2.0), "android", "a restart 7 ms after the death")

with tempfile.TemporaryDirectory() as tmp:
    # First dumpsys sees active run at 2 s; sleeps 56 s; second dumpsys sees jobFinished (earliest +28.8 s);
    # kills pid 4800; polls pidof only (zero dumpsys!) until pid 5493 appears; final dumpsys sees START.
    active_dump = dump([job(1, "783f626", "2s")], [entry("-2s", "START", 1)])
    dev = BackoffDevice(
        tmp,
        dumps_sequence=[active_dump, finished_only, restarted_after_backoff],
        pid_sequence=["4800", "", ""] + [""] * 25 + ["5493"],
    )
    with contextlib.redirect_stdout(io.StringIO()):
        blocked.outbox_backoff_reruns_the_closed_app(dev, now=dev.now, sleep=dev.sleep)
    # Only 3 dumpsys calls total: initial active check, post-jobFinished, and post-restart (none during wait!).
    expect(len(dev.dumpsys_calls), 3, "zero dumpsys calls while waiting for backoff restart")
    expect(dev.dumpsys_calls[1] < dev.dumpsys_calls[2], True, "final dumpsys ran after restart")
    expect((Path(tmp) / "jobs-backoff-before.txt").exists(), True, "saved jobs-backoff-before.txt")
    expect((Path(tmp) / "jobs-backoff-after.txt").exists(), True, "saved jobs-backoff-after.txt")
    expect((Path(tmp) / "outbox-backoff.txt").exists(), True, "saved outbox-backoff.txt")

    # Resumed app moves to HOME before kill; already-exited app skips kill cleanly; large stop_age
    # keeps full backoff_wait_limit(stop_age + earliest_s) from finished_at (90 s from -20 s = t 70 s).
    resumed_dir = Path(tmp) / "resumed_home"
    resumed_dir.mkdir()
    rdev = BackoffDevice(
        resumed_dir,
        dumps_sequence=[finished_only, restarted_after_backoff],
        pid_sequence=["4800", "", "", "5493"],
        resumed=f"mResumedActivity: ActivityRecord{{123 u0 {blocked.PKG}/.android.MainActivity}}",
    )
    with contextlib.redirect_stdout(io.StringIO()):
        blocked.outbox_backoff_reruns_the_closed_app(rdev, now=rdev.now, sleep=rdev.sleep)
    expect("input keyevent KEYCODE_HOME" in rdev.shells, True, "moves resumed app off-screen before kill")

    exited_dir = Path(tmp) / "already_exited_large_stop_age"
    exited_dir.mkdir()
    late_dump = dump(
        [job_with_earliest(1, "783f626", "20s", "+10s")],
        [entry("-1m20s", "START", 1), entry("-20s", "STOP", 1, " app called jobFinished")],
    )
    # stop_age=20s, earliest_s=10s -> delay_after_finished=30s -> limit=90s -> deadline=t+70s.
    # Restart at iteration 32 (t=64s, past the old 50s bug!).
    edev = BackoffDevice(
        exited_dir,
        dumps_sequence=[late_dump, restarted_after_backoff],
        pid_sequence=[""] * 33 + ["5493"],
    )
    with contextlib.redirect_stdout(io.StringIO()):
        blocked.outbox_backoff_reruns_the_closed_app(edev, now=edev.now, sleep=edev.sleep)
    expect(any(cmd.startswith("run-as") for cmd in edev.shells), False, "skips kill when app already exited")
    expect(len(edev.dumpsys_calls), 2, "zero dumpsys calls during large-stop-age wait")

    for name, kwargs in (
        ("jobFinished never arrived within 45 s", dict(
            dumps_sequence=[active_dump],
            pid_sequence=["4800"],
        )),
        ("dumpsys ran past earliest", dict(
            dumps_sequence=[dump([job_with_earliest(1, "783f626", "27s", "+3s")],
                                 [entry("-87s", "START", 1), entry("-27s", "STOP", 1, " app called jobFinished")])],
            pid_sequence=["4800", ""],
        )),
        ("process stalled and never restarted", dict(
            dumps_sequence=[finished_only, finished_only],
            pid_sequence=["4800", ""] + [""] * 60,
        )),
        ("process restarted without OutboxJobService START", dict(
            dumps_sequence=[finished_only, finished_only],
            pid_sequence=["4800", "", "", "5493"],
        )),
        ("process restarted without logcat Start proc", dict(
            dumps_sequence=[finished_only, restarted_after_backoff],
            pid_sequence=["4800", "", "", "5493"],
            logcat_lines=["unrelated log line"],
        )),
        ("outbox job vanished after restart", dict(
            dumps_sequence=[finished_only, dump([], [
                entry("-1m54s", "START", 1), entry("-54s", "STOP", 1, " app called jobFinished"),
                entry("-1s900ms", "START", 1),
            ])],
            pid_sequence=["4800", "", "", "5493"],
        )),
    ):
        sub = Path(tmp) / name.replace(" ", "_")
        sub.mkdir()
        bdev = BackoffDevice(sub, **kwargs)
        failed = False
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                blocked.outbox_backoff_reruns_the_closed_app(bdev, now=bdev.now, sleep=bdev.sleep)
        except Failed:
            failed = True
        expect(failed, True, f"outbox_backoff_reruns_the_closed_app must fail when {name}")


# A boot without a network (run 49628998510): with the step's output file the run saves the boot's log,
# writes network=missing there (after what the step wrote before) and warns instead of failing; without
# one it fails as before.
class NoNetworkPhone:
    def __init__(self):
        self.failed = None
        self.saved = 0

    def fail(self, msg):
        self.failed = msg
        raise Failed(msg)

    def save_logcat(self):
        self.saved += 1


PROBLEM = "tiles.versatiles.org does not resolve on the phone after 120 s, missed checks: 61"
with tempfile.TemporaryDirectory() as tmp:
    output = Path(tmp) / "github-output"
    output.write_text("earlier=1\n")
    phone = NoNetworkPhone()
    printed = io.StringIO()
    with contextlib.redirect_stdout(printed):
        blocked.without_network(phone, PROBLEM, str(output))
    expect(output.read_text(), "earlier=1\nnetwork=missing\n", "the step's outputs after a boot without network")
    expect((phone.failed, phone.saved), (None, 1), "a boot without network, to be booted again: failed, logs saved")
    expect(printed.getvalue(), f"::warning::{PROBLEM}; the case runs once more on a new boot\n", "the warning")
phone = NoNetworkPhone()
try:
    blocked.without_network(phone, PROBLEM, None)
except Failed:
    pass
expect(phone.failed, PROBLEM, "a boot without network and no new boot to come fails")
# Where the run writes network=missing: the step's output file, only when the step asked for a new boot.
FLAG = "--boot-again-without-network"
expect(blocked.boot_again_output([FLAG], {"GITHUB_OUTPUT": "/o"}), "/o", "the flag, in a workflow step")
expect(blocked.boot_again_output([], {"GITHUB_OUTPUT": "/o"}), None, "no flag: the boot must pass")
expect(blocked.boot_again_output([FLAG], {}), None, "the flag outside a workflow (no GITHUB_OUTPUT)")

# android.yml: each case runs first with --boot-again-without-network under an id, then on a new boot
# only when that step's output says network=missing, without the flag (that boot must pass) and into its
# own out directory; no other step runs the script.
WORKFLOW = (HERE.parent.parent / ".github/workflows/android.yml").read_text()
job = re.split(r"\n  [a-z-]+:\n", WORKFLOW.split("\n  synonym-blocked:\n", 1)[1], maxsplit=1)[0]
steps = [step for step in job.split("\n      - ") if "synonym-blocked.py" in step]


def field(step, name):
    found = re.search(rf"^\s*{name}: (.*)$", step, re.M)
    return found.group(1).strip() if found else None


key, value = blocked.BOOT_AGAIN.split("=")
# main() ends a run without network through without_network, with the output file from its arguments.
MAIN = (HERE / "synonym-blocked.py").read_text().split("\ndef main():\n", 1)[1]
expect("        without_network(dev, problem, boot_again_output(sys.argv[5:], os.environ))\n        return\n" in MAIN,
       True, "main() hands a wait without network to without_network and ends there")
cases = [field(step, "script").split()[5] for step in steps]
expect(cases, ["synonym", "synonym", "openfreemap", "openfreemap"], "the steps that run synonym-blocked.py, by case")
for first, again in zip(steps[::2], steps[1::2]):
    first_script, again_script = field(first, "script"), field(again, "script")
    expect(first_script.endswith(" --boot-again-without-network"), True, f"first boot asks for a new boot: {first_script}")
    expect(field(again, "if"), f"${{{{ !cancelled() && steps.{field(first, 'id')}.outputs.{key} == '{value}' }}}}",
           f"the new boot runs on the first boot's {blocked.BOOT_AGAIN}")
    expect("--boot-again-without-network" in again_script, False, f"the new boot must pass: {again_script}")
    expect(again_script.split()[6] != first_script.split()[6], True, f"the new boot writes into the first's out directory: {again_script}")
expect('"$RUNNER_TEMP/dns"' in job, True, "synonym-blocked passes $RUNNER_TEMP/dns to block-hosts.sh")
expect(re.search(r"^\s*SYNONYM_DOMAINS:\s*\S+", job, re.M) is not None, True, "synonym-blocked sets SYNONYM_DOMAINS")
expect('if case == "openfreemap" and dns_dir:' in MAIN and "automatic_map_retry(dev, dns_dir, synonym_domains)" in MAIN,
       True, "main() runs automatic_map_retry in openfreemap when dns_dir is set")

# Automatic map retry checks: notice detection and recovery never pass on empty or unrelated dumps.
RETRY_SHOWN = ET.fromstring(
    '<hierarchy><node text="The map could not load" bounds="[1,2][3,4]" />'
    '<node text="Retry" bounds="[5,6][7,8]" />'
    '<node content-desc="Show my location" bounds="[9,10][11,12]" /></hierarchy>')
MAP_OK = ET.fromstring(
    '<hierarchy><node content-desc="Show my location" bounds="[9,10][11,12]" />'
    '<node content-desc="Map data: OpenFreeMap" bounds="[1,2][3,4]" /></hierarchy>')
UNRELATED = ET.fromstring('<hierarchy><node text="Settings" bounds="[1,2][3,4]" /></hierarchy>')

class RetryDevice:
    """Fake device driving automatic_map_retry without touching adb or dnsmasq."""

    def __init__(self, dumps, credits_texts=None, resolves_blocked=False):
        self.dumps = list(dumps)
        self.idx = 0
        self.t = 0.0
        self.shells = []
        self.taps = []
        self.cleared_logs = 0
        self.started = 0
        self.screenshots = []
        self.waited_map = []
        self.checked_alive = []
        self.checked_strict = []
        self.credits_texts = ["Report a map error", *(credits_texts or ["OpenFreeMap", "OpenStreetMap"])]
        self.resolves_blocked = resolves_blocked
        self.host_calls = []

    def find(self, nodes, text, exact=True):
        return blocked.Device.find(None, nodes, text, exact)

    def texts(self, nodes):
        return blocked.Device.texts(None, nodes)

    def dump(self, name="ui"):
        if name == "map-retry-credits":
            return [ET.Element("node", text=t) for t in self.credits_texts]
        node_root = self.dumps[min(self.idx, len(self.dumps) - 1)]
        self.idx += 1
        return list(node_root.iter("node"))

    def wait_for(self, text, timeout, exact=True):
        if text == "Map data":
            return ET.Element("node", bounds="[10,20][30,40]", **{"content-desc": "Map data"})
        if text in ("Report a map error", "Show my location"):
            return ET.Element("node", text=text, bounds="[1,2][3,4]")
        return None

    def tap_node(self, node):
        self.taps.append(node.get("content-desc") or node.get("text"))

    def back(self):
        pass

    def shell(self, *args, check=False, timeout=60):
        self.shells.append(" ".join(args))
        return ""

    def clear_logs(self):
        self.cleared_logs += 1

    def start_app(self):
        self.started += 1

    def screenshot(self, name):
        self.screenshots.append(name)

    def wait_for_map(self, name):
        self.waited_map.append(name)

    def check_alive(self, step):
        self.checked_alive.append(step)

    def check_strict_mode(self, step):
        self.checked_strict.append(step)

    def fail(self, msg):
        raise Failed(msg)


probe_dev = RetryDevice([])
expect(blocked.retry_notice_shown(probe_dev, list(RETRY_SHOWN.iter("node"))), True, "retry notice shown")
expect(blocked.retry_notice_shown(probe_dev, list(MAP_OK.iter("node"))), False, "retry notice absent")
expect(blocked.retry_notice_shown(probe_dev, []), False, "retry notice on empty dump")
expect(blocked.map_recovered_without_retry(probe_dev, list(MAP_OK.iter("node"))), True, "map recovered")
expect(blocked.map_recovered_without_retry(probe_dev, list(RETRY_SHOWN.iter("node"))), False, "not recovered while Retry shown")
expect(blocked.map_recovered_without_retry(probe_dev, []), False, "empty dump is not recovered")
expect(blocked.map_recovered_without_retry(probe_dev, list(UNRELATED.iter("node"))), False, "unrelated screen is not recovered")


def run_retry(dumps, credits_texts=None, resolves_blocked=False):
    dev = RetryDevice(dumps, credits_texts=credits_texts, resolves_blocked=resolves_blocked)
    dev.airplane_calls = []

    def set_hosts(dns_dir, domains):
        dev.host_calls.append((dns_dir, list(domains)))

    def set_airplane(_dev, on):
        dev.airplane_calls.append(on)

    def is_open(_dev, host):
        if host == "openstreetmap.org":
            return True
        return resolves_blocked

    def now():
        return dev.t

    def sleep(s):
        dev.t += s

    with contextlib.redirect_stdout(io.StringIO()):
        blocked.automatic_map_retry(
            dev, "/tmp/dns", ["pubky.app"],
            set_hosts=set_hosts,
            is_open=is_open,
            set_airplane=set_airplane,
            now=now,
            sleep=sleep,
        )
    return dev


dev = run_retry([RETRY_SHOWN, RETRY_SHOWN, MAP_OK])
expect(dev.airplane_calls, [True, False], "toggles airplane mode to flush netd DNS cache")
expect(dev.host_calls, [
    ("/tmp/dns", ["pubky.app", "tiles.openfreemap.org", "tiles.versatiles.org"]),
    ("/tmp/dns", ["pubky.app"]),
], "blocks both style hosts then unblocks them")
expect("Retry" in dev.taps, False, f"Retry must not be tapped during automatic retry: {dev.taps}")
expect(dev.waited_map, ["map-retry-recovered"], "waited for recovered map")
expect(dev.checked_strict, ["synonym-blocked, map-retry"], "checked StrictMode after recovery")
expect("pm clear to.pubky.maps" in dev.shells, True, "clears app cache before testing blocked styles")

for name, args in (
    ("still resolves when blocked", dict(dumps=[RETRY_SHOWN], resolves_blocked=True)),
    ("notice never appeared", dict(dumps=[MAP_OK])),
    ("never recovered after unblock", dict(dumps=[RETRY_SHOWN])),
    ("no style in credits", dict(dumps=[RETRY_SHOWN, MAP_OK], credits_texts=["Unknown"])),
):
    failed = False
    try:
        run_retry(**args)
    except Failed:
        failed = True
    expect(failed, True, f"automatic_map_retry must fail when {name}")

if failures:
    print("FAIL synonym-blocked.py:\n  " + "\n  ".join(failures))
    sys.exit(1)
print("synonym-blocked.py waits for a network that stays up, says how long it took, names the Wi-Fi state, "
      "reads the job states as Android 15 writes them (including backoff reruns without dumpsys polling), "
      "finds the notice chip, and on a boot without network has android.yml run the case on a new boot")
