"""Checks the relative links and #anchors of every tracked Markdown file. No network.

Usage, from the repository root: python3 -I .agents/skills/verify/check-links.py
"""

import pathlib
import re
import subprocess
import sys

LINK = re.compile(r"\]\(([^)\s]+)\)")
FENCE = re.compile(r"^(```|~~~).*?^\1", re.M | re.S)


def anchors(page: pathlib.Path) -> set[str]:
    """The anchors GitHub gives the headings of a page; a repeated heading gets -1, -2, ..."""
    seen: dict[str, int] = {}
    found = set()
    for heading in re.findall(r"^#{1,6} +(.+?) *#*$", FENCE.sub("", page.read_text()), re.M):
        text = re.sub(r"\[([^]]*)\]\([^)]*\)", r"\1", heading).lower()
        slug = re.sub(r"[^\w\- ]", "", text).replace(" ", "-")
        count = seen.get(slug, 0)
        seen[slug] = count + 1
        found.add(f"{slug}-{count}" if count else slug)
    return found


def main() -> int:
    listed = subprocess.run(
        ["git", "ls-files", "-co", "--exclude-standard", "*.md"], capture_output=True, text=True, check=True
    )
    pages = [pathlib.Path(p) for p in listed.stdout.splitlines() if pathlib.Path(p).is_file()]
    links = broken = 0
    for page in pages:
        text = re.sub(r"`[^`\n]*`", "", FENCE.sub("", page.read_text()))
        for link in LINK.findall(text):
            if re.match(r"[a-z][a-z0-9+.-]*:", link):
                continue
            links += 1
            path, _, anchor = link.partition("#")
            target = page.parent / path if path else page
            if not target.exists():
                problem = "no such file"
            elif anchor and target.suffix == ".md" and anchor not in anchors(target):
                problem = "no such heading"
            else:
                continue
            broken += 1
            print(f"{page}: {link}: {problem}")
    print(f"{links} links in {len(pages)} files, {broken} broken")
    return 1 if broken or not links else 0


sys.exit(main())
