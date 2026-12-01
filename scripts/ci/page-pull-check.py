#!/usr/bin/env python3
"""Checks scripts/ci/page_pull.py on the place page as run 46567649012 attempt 1 dumped it when it failed
'no Street-level photos title' (the nodes that matter, at their bounds): the title hidden under the
header, the page's ScrollView from y=1303, the first licence line at 1674-1716. The pull starts beside
that line (x 811, not on its text), inside the scroll view, and goes 300 px down; it is shortened above
the scroll view's bottom, refused when that leaves less than 100 px, when the line is missing, outside
a vertical scroll view that scrolls (the photo row scrolls sideways) or outside the scroll view's bounds. A title as
text or content-desc is "shown"; a photo whose description starts with the title is not. An unreadable
dump or bounds exits 2.
CI: android.yml, build job.

Usage: page-pull-check.py
"""
import contextlib
import importlib.util
import io
import sys
import tempfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("page_pull", Path(__file__).with_name("page_pull.py"))
page_pull = importlib.util.module_from_spec(spec)
spec.loader.exec_module(page_pull)
failures = []

TITLE = "Street-level photos"
ANCHOR = "Photos: Panoramax, CC BY-SA 4.0"


def node(bounds, text="", desc="", cls="android.view.View", scrollable="false", children=""):
    return (
        f'<node text="{text}" content-desc="{desc}" class="{cls}" scrollable="{scrollable}" '
        f'bounds="{bounds}">{children}</node>'
    )


def dump(scroll_bounds="[0,1303][1080,2400]", anchor_bounds="[42,1674][543,1716]", anchor=ANCHOR, extra="",
         scroll_cls="android.widget.ScrollView", anchor_in_row=False, header_extra="", scrolls="true"):
    licence = node(anchor_bounds, text=anchor, cls="android.widget.TextView")
    photos = node(
        "[42,1240][462,1621]", desc="Street-level photo by Koreller taken Jul 2025", cls="android.widget.Button"
    ) + node("[483,1240][903,1621]", desc="Street-level photo by immergis taken Apr 2026", cls="android.widget.Button")
    row = node("[0,1303][1080,1621]", scrollable="true", children=photos + (licence if anchor_in_row else ""))
    page = row + ("" if anchor_in_row else licence) + node(
        "[42,1800][496,1842]", text="Photos: Panoramax, Etalab 2.0", cls="android.widget.TextView"
    ) + node("[142,1995][504,2048]", text="Report a map problem", cls="android.widget.TextView") + extra
    header = node("[42,380][933,464]", text="Conditorei schober", cls="android.widget.TextView") + node(
        "[74,1197][780,1239]", text="© OpenStreetMap contributors · Report a map error", cls="android.widget.TextView"
    ) + header_extra
    scroll = node(scroll_bounds, cls=scroll_cls, scrollable=scrolls, children=page)
    return (
        "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">"
        + node("[0,0][1080,2400]", cls="android.widget.FrameLayout", children=header + scroll)
        + "</hierarchy>"
    )


def run(xml):
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "ui.xml"
        path.write_text(xml, encoding="utf-8")
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            code = page_pull.main(["page_pull.py", str(path), TITLE, ANCHOR])
        return code, out.getvalue().strip()


def expect(what, xml, code, output=None):
    got_code, got = run(xml)
    if got_code != code or (output is not None and got != output):
        failures.append(f"{what}: got exit {got_code} '{got}', want exit {code}" + (f" '{output}'" if output else ""))


expect("run 46567649012's dump: beside the licence line, 300 px down", dump(), 0, "811 1695 811 1995")
expect("title as text", dump(extra=node("[42,1350][600,1420]", text=TITLE)), 0, "shown")
expect("title as content-desc", dump(extra=node("[42,1350][600,1420]", desc=TITLE)), 0, "shown")
expect("title in the header part", dump(header_extra=node("[42,1250][600,1300]", text=TITLE)), 0, "shown")
expect("a photo's description is not the title", dump(extra=node("[0,0][1,1]", desc=TITLE + " by X")), 0,
       "811 1695 811 1995")
expect("shortened above the scroll view's bottom", dump(anchor_bounds="[42,1990][543,2030]"), 0,
       "811 2010 811 2250")
expect("too low to pull 100 px", dump(anchor_bounds="[42,2140][543,2182]"), 1)
expect("just enough to pull 100 px", dump(anchor_bounds="[42,2129][543,2171]"), 0, "811 2150 811 2250")
expect("no licence line", dump(anchor="Photos: Panoramax, Etalab 2.0 only"), 1)
expect("licence line not in a vertical scroll view", dump(scroll_cls="android.view.View"), 1)
expect("licence line in a scroll view that does not scroll", dump(scrolls="false"), 1)
expect("licence line only in the sideways photo row", dump(scroll_cls="android.view.View", anchor_in_row=True), 1)
expect("licence line above the scroll view's top", dump(anchor_bounds="[42,1260][543,1300]"), 1)
expect("full-width line: from the scroll view's middle", dump(anchor_bounds="[0,1674][1000,1716]"), 0,
       "540 1695 540 1995")
expect("unreadable dump", "<hierarchy><node", 2)
expect("unreadable bounds", dump(anchor_bounds="[42,1674]"), 2)

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("page_pull.py: all cases pass")
