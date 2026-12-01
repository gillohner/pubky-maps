#!/usr/bin/env python3
"""Where to swipe to pull a scrolled page back down until a title above an anchor line shows: from
beside the anchor (a line known to be in view), inside the vertical scroll view that holds it, down by
PULL_PX, ending at least BOTTOM_MARGIN_PX above the scroll view's bottom (the gesture bar).

A swipe that starts outside the scroll view moves something else: on the place page the header with the
route card stays above the scrolling sections and drags the sheet, which snaps back to its stop, so the
page does not move (in run 46567649012 attempt 1 the page's ScrollView began at y=1303, 3 px below where
a fixed swipe started).

Prints "shown" when a node whose text or content-desc is <title> is in the dump (as centre_of in
emulator-lib.sh), else the swipe as "X1 Y1 X2 Y2" for 'adb shell input swipe'. Exit 0: either; 1: no
way to pull (no anchor, anchor outside a vertical scroll view or too low to pull from; the reason is
printed); 2: the dump is unreadable.
CI: emulator-place.sh (the place page's Street-level photos title); checked by page-pull-check.py.

Usage: page_pull.py <dump.xml> <title> <anchor>
"""
import re
import sys
import xml.etree.ElementTree as ET

PULL_PX = 300
MIN_PULL_PX = 100
BOTTOM_MARGIN_PX = 150


def bounds(node):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds") or ""))
    return x1, y1, x2, y2


def named(node, name):
    return name in (node.get("text"), node.get("content-desc"))


def pull(root, title, anchor):
    """("shown", None), ("swipe", (x1, y1, x2, y2)) or ("no", reason)."""
    if any(named(node, title) for node in root.iter("node")):
        return "shown", None
    parents = {child: parent for parent in root.iter() for child in parent}
    line = next((node for node in root.iter("node") if named(node, anchor)), None)
    if line is None:
        return "no", f"'{anchor}' is not on the screen"
    view = parents.get(line)
    while view is not None and not (view.get("scrollable") == "true" and view.get("class") == "android.widget.ScrollView"):
        view = parents.get(view)
    if view is None:
        return "no", f"'{anchor}' is not in a vertical scroll view"
    ax1, ay1, ax2, ay2 = bounds(line)
    vx1, vy1, vx2, vy2 = bounds(view)
    y = (ay1 + ay2) // 2
    if not vy1 < y < vy2:
        return "no", f"'{anchor}' at y={y} is outside its scroll view {vy1}-{vy2}"
    # Beside the line's text where there is room, off anything a tap would open (a licence line with a
    # link is clickable across the page's width, and then this starts on it: a 300 px move is a drag).
    x = (ax2 + vx2) // 2 if vx2 - ax2 >= 100 else (vx1 + vx2) // 2
    end = min(y + PULL_PX, vy2 - BOTTOM_MARGIN_PX)
    if end - y < MIN_PULL_PX:
        return "no", f"'{anchor}' at y={y} is too low in its scroll view {vy1}-{vy2} to pull from"
    return "swipe", (x, y, x, end)


def main(argv):
    if len(argv) != 4:
        print(__doc__.strip().splitlines()[-1], file=sys.stderr)
        return 2
    try:
        root = ET.parse(argv[1]).getroot()
    except (OSError, ET.ParseError) as e:
        print(f"unreadable dump {argv[1]}: {e}")
        return 2
    try:
        kind, what = pull(root, argv[2], argv[3])
    except ValueError as e:
        print(f"unreadable bounds in {argv[1]}: {e}")
        return 2
    if kind == "shown":
        print("shown")
        return 0
    if kind == "swipe":
        print(*what)
        return 0
    print(what)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
