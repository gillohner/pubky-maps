"""A stand-in for Pubky Passport's web page, for the sign-in probe (sign-in-probe.py).

Passport approves a sign-in on `<origin>/authorize#d=<pubkyauth link, URL-encoded once>`; the link is in
the fragment, so a browser never sends it to the server. This page reads it where Passport does, in
the browser (`location.hash`), and posts it back to the runner, so the probe can check the exact URL
the app opened in the browser tab. It never approves anything.

The phone reaches it on its own 127.0.0.1 through `adb reverse`. The link holds the flow's relay
secret: the fragments are kept in memory only, never printed or saved; requests are recorded as
method, path without its query and whether a query was there. A check's message names the part that
is wrong, never the link. Checked by fixture-passport-check.py.
"""
import http.server
import re
import threading
import time
import urllib.parse

TITLE = "Fixture Pubky Passport"

PAGE = f"""<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>{TITLE}</title></head>
<body><h1>{TITLE}</h1>
<script>
fetch("/opened", {{method: "POST", headers: {{"content-type": "text/plain"}}, body: location.hash}});
</script></body></html>
""".encode()

# encodeURIComponent leaves these as they are and writes every other byte as %XX.
_ENCODED_ONCE = re.compile(r"(?:[A-Za-z0-9\-_.!~*'()]|%[0-9A-Fa-f]{2})+")
# Passport takes no return links that are not HTTPS same-origin, nor a parameter it does not know
# (the parameters of a pubkyauth link, as core/src/signin.rs's Passport test lists them).
_REFUSED = ("x-success", "x-error", "x-cancel", "callback")
_KNOWN = ("relay", "secret", "caps", "x-source", "cid", "cpk", "af", "epk", "spk")


class FixturePassport:
    def __init__(self, port):
        self.port = port
        self.requests = []
        self._opened = []
        self._lock = threading.Lock()
        passport = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                path, _, query = self.path.partition("?")
                passport._record("GET", path, bool(query))
                if path == "/authorize":
                    self._send(200, PAGE, "text/html; charset=utf-8")
                else:
                    self._send(404, b"Not found")

            def do_POST(self):
                path, _, query = self.path.partition("?")
                n = int(self.headers.get("content-length") or 0)
                body = self.rfile.read(n).decode(errors="replace") if n else ""
                passport._record("POST", path, bool(query))
                if path == "/opened":
                    with passport._lock:
                        passport._opened.append(body)
                    self._send(204, b"")
                else:
                    self._send(404, b"Not found")

            def _send(self, code, body, kind="text/plain"):
                self.send_response(code)
                self.send_header("content-type", kind)
                self.send_header("content-length", str(len(body)))
                self.send_header("cache-control", "no-store")
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        self._server = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
        self._server.daemon_threads = True

    def _record(self, method, path, query):
        with self._lock:
            self.requests.append({"method": method, "path": path, "query": query, "at": time.time()})

    @property
    def url(self):
        return f"http://127.0.0.1:{self.port}"

    def start(self):
        threading.Thread(target=self._server.serve_forever, daemon=True).start()
        return self

    def stop(self):
        self._server.shutdown()
        self._server.server_close()

    def opened(self):
        """The fragments (`location.hash`) the page was opened with, in order. Secret: never print them."""
        with self._lock:
            return list(self._opened)

    def snapshot(self):
        with self._lock:
            return [dict(r) for r in self.requests]


def check_opened(fragment, relay_url):
    """None when `fragment` is `#d=<a pubkyauth://signin_grant link, URL-encoded once>` for a Pubky
    Passport sign-in on `relay_url` (x-source "Pubky Maps", no return links, no parameter Passport does
    not know), else what is wrong."""
    if not fragment.startswith("#d="):
        return "the page's fragment does not start with #d="
    encoded = fragment[3:]
    if not _ENCODED_ONCE.fullmatch(encoded):
        return "the link in the fragment is not URL-encoded (a character encodeURIComponent writes as %XX is there as it is)"
    link = urllib.parse.unquote(encoded)
    if not link.startswith("pubkyauth://"):
        if urllib.parse.unquote(link).startswith("pubkyauth://"):
            return "the link in the fragment is URL-encoded twice"
        return "the fragment does not hold a pubkyauth:// link"
    split = urllib.parse.urlsplit(link)
    if split.netloc != "signin_grant":
        return f"the link is a pubkyauth://{split.netloc} link, not Passport's pubkyauth://signin_grant"
    query = urllib.parse.parse_qs(split.query)
    for key in _REFUSED:
        if key in query:
            return f"the link has {key}, which Passport refuses"
    unknown = sorted(k for k in query if k not in _KNOWN)
    if unknown:
        return f"the link has parameters Passport does not know: {unknown}"
    for key in ("relay", "secret", "caps"):
        if not query.get(key, [""])[0]:
            return f"the link has no {key}"
    if query["relay"][0].rstrip("/") != relay_url.rstrip("/"):
        return f"the link's relay is {query['relay'][0]!r}, not {relay_url}"
    if query.get("x-source", [""])[0] != "Pubky Maps":
        return f"the link's x-source is {query.get('x-source', [''])[0]!r}, not 'Pubky Maps'"
    return None
