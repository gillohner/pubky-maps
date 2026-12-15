#!/usr/bin/env python3
"""Checks scripts/ci/fixture_passport.py, the Pubky Passport page the sign-in probe opens in the
browser: the page reads `location.hash` and posts it to /opened, which keeps it (no other path does);
a request's query is recorded as there, never its text; check_opened takes Passport's link encoded
once on the probe's relay and names what is wrong otherwise (raw, encoded twice, a Ring link, return
links, an unknown parameter, another relay or source, no secret, no #d=), never with the secret in its message.
CI: android.yml, build job.

Usage: fixture-passport-check.py
"""
import socket
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fixture_passport import FixturePassport, check_opened  # noqa: E402

failures = []


def expect(ok, msg):
    if not ok:
        failures.append(f"FAIL {msg}")


RELAY = "http://127.0.0.1:18490/inbox"
SECRET = "fixture-relay-secret"  # a placeholder: the fixture relay takes any secret


def link(kind="signin_grant", **params):
    base = {"relay": RELAY, "secret": SECRET, "caps": "/pub/pubky.app/:rw", "x-source": "Pubky Maps", "cid": "pubky-maps"}
    base.update(params)
    return f"pubkyauth://{kind}?" + urllib.parse.urlencode({k: v for k, v in base.items() if v is not None})


def once(value):
    return urllib.parse.quote(value, safe="-_.!~*'()")


good = "#d=" + once(link())
expect(check_opened(good, RELAY) is None, f"Passport's link encoded once is refused: {check_opened(good, RELAY)}")
expect(check_opened(good, RELAY + "/") is None, "a relay with a trailing slash is another relay")

bad = {
    "no #d=": once(link()),
    "another fragment key": "#x=" + once(link()),
    "not encoded": "#d=" + link(),
    "encoded twice": "#d=" + once(once(link())),
    "a Ring link": "#d=" + once(link(kind="signin")),
    "a return link": "#d=" + once(link(**{"x-success": "pubkymaps://auth/success?nonce=1"})),
    "a callback": "#d=" + once(link(callback="https://example.org/")),
    "another relay": "#d=" + once(link(relay="https://relay.example/inbox")),
    "another source": "#d=" + once(link(**{"x-source": "Someone else"})),
    "no source": "#d=" + once(link(**{"x-source": None})),
    "no secret": "#d=" + once(link(secret=None)),
    "no caps": "#d=" + once(link(caps=None)),
    "no link": "#d=",
    "an unknown parameter": "#d=" + once(link(theme="dark")),
}
for name, fragment in bad.items():
    error = check_opened(fragment, RELAY)
    expect(error is not None, f"{name} is taken as Passport's link")
    expect(error is None or SECRET not in error, f"the message for {name} shows the relay secret: {error}")
expect("twice" in (check_opened(bad["encoded twice"], RELAY) or ""), "a link encoded twice is not named so")
expect("x-success" in (check_opened(bad["a return link"], RELAY) or ""), "a return link is not named")

# The page on a real socket, as the browser reaches it.
with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
passport = FixturePassport(port).start()
try:
    page = urllib.request.urlopen(f"{passport.url}/authorize", timeout=10).read().decode()
    expect("location.hash" in page and '"/opened"' in page, "the page does not post location.hash to /opened")
    urllib.request.urlopen(f"{passport.url}/authorize?d=leaked", timeout=10).read()
    try:
        urllib.request.urlopen(f"{passport.url}/favicon.ico", timeout=10)
        expect(False, "a path other than /authorize is served")
    except urllib.error.HTTPError as e:
        expect(e.code == 404, f"/favicon.ico answers {e.code}, not 404")
    post = urllib.request.Request(f"{passport.url}/opened", data=good.encode(), method="POST",
                                  headers={"content-type": "text/plain"})
    urllib.request.urlopen(post, timeout=10).read()
    try:
        urllib.request.urlopen(urllib.request.Request(f"{passport.url}/other", data=b"x", method="POST"), timeout=10)
        expect(False, "a POST to another path is taken")
    except urllib.error.HTTPError as e:
        expect(e.code == 404, f"a POST to another path answers {e.code}, not 404")
    expect(passport.opened() == [good], f"the page kept {len(passport.opened())} fragments, not the one posted")
    seen = [(r["method"], r["path"], r["query"]) for r in passport.snapshot()]
    expect(seen == [("GET", "/authorize", False), ("GET", "/authorize", True), ("GET", "/favicon.ico", False),
                    ("POST", "/opened", False), ("POST", "/other", False)], f"requests recorded as {seen}")
    expect("leaked" not in repr(passport.snapshot()), "a request's query text is recorded")
finally:
    passport.stop()

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("fixture_passport.py: the page posts its fragment back; check_opened takes only Passport's link encoded once")
