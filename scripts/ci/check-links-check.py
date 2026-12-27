#!/usr/bin/env python3
"""Checks .agents/skills/verify/check-links.py on relative links, #anchors, and duplicate decisions
or headings in docs/decisions/*.md, and checks that .github/workflows/android.yml runs both this
self-check and check-links.py in its build job.
CI: android.yml, build job.

Usage: check-links-check.py
"""

import contextlib
import importlib.util
import io
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
CHECK_LINKS_PATH = ROOT / ".agents/skills/verify/check-links.py"
ANDROID_WORKFLOW = ROOT / ".github/workflows/android.yml"

spec = importlib.util.spec_from_file_location("check_links", CHECK_LINKS_PATH)
check_links = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_links)

failures: list[str] = []


def expect(cond: bool, what: str) -> None:
    if not cond:
        failures.append(what)


def run_check(files: dict[str, str], relative_pages: bool = False):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        pages: list[Path] = []
        for rel, content in files.items():
            path = root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
            pages.append(Path(rel) if relative_pages else path)
        return check_links.check_all(pages, root=root)


def run_cli(files: dict[str, str]) -> tuple[int, str]:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        for rel, content in files.items():
            path = root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_links.main(root=root)
        return code, out.getvalue()


# 1. Clean links, anchors (including trailing # with space vs C#), and decision file pass.
links, broken, dfiles, dissues, msgs = run_check(
    {
        "README.md": (
            "[Guide](docs/guide.md#intro) and [Second](docs/guide.md#notes-1) "
            "and [CSharp](docs/guide.md#c) and [Trimmed](docs/guide.md#topic) "
            "and `[ignored](missing.md)` [ext](https://example.com)\n"
        ),
        "docs/guide.md": "# Guide\n\n## Intro\n\n## Notes\n\n## Notes\n\n## C#\n\n## Topic ## \n",
        "docs/decisions/README.md": "# Decisions\n\n- YYYY-MM-DD **Template.** Example.\n- YYYY-MM-DD **Template.** Example.\n\n## Topics\n\n## Topics\n",
        "docs/decisions/places.md": (
            "# Decisions: places\n\n"
            "## Layout\n\n"
            "- 2026-12-14 **First decision.** Reason with **emphasis**.\n"
            "- 2026-12-15 **First decision.** Updated on a new date.\n"
            "- 2026-12-14 **Second decision.** Different heading on same date.\n\n"
            "### Details\n\n"
            "## Content\n\n"
            "### Details\n\n"
            "## C#\n\n"
            "## C\n"
        ),
    }
)
expect(
    links == 4 and broken == 0 and dfiles == 1 and dissues == 0 and not msgs,
    f"clean repo passes: links={links} broken={broken} dfiles={dfiles} dissues={dissues} msgs={msgs}",
)

# Relative pages paired with an explicit root also work without ValueError.
links, broken, dfiles, dissues, msgs = run_check(
    {
        "README.md": "[Places](docs/decisions/places.md#layout)\n",
        "docs/decisions/places.md": "# Decisions: places\n\n## Layout\n\n- 2026-12-14 **One.** Why.\n",
    },
    relative_pages=True,
)
expect(
    links == 1 and broken == 0 and dfiles == 1 and dissues == 0 and not msgs,
    f"relative pages with root: links={links} broken={broken} dfiles={dfiles} dissues={dissues} msgs={msgs}",
)

# 2. Duplicate (date, heading) fails even with different whitespace, casing, or body across sections.
_, broken, _, dissues, msgs = run_check(
    {
        "README.md": "[Places](docs/decisions/places.md#layout)\n",
        "docs/decisions/places.md": (
            "# Decisions: places\n\n"
            "## Layout\n\n"
            "- 2026-12-14 **Section titles.** First copy.\n\n"
            "## Content\n\n"
            "- 2026-12-14 **section   titles.** Second copy with different body.\n"
        ),
    }
)
expect(broken == 0 and dissues == 1, f"duplicate decision fails: broken={broken} dissues={dissues} msgs={msgs}")
expect(
    len(msgs) == 1 and "docs/decisions/places.md: 9: duplicate decision" in msgs[0] and "first at line 5" in msgs[0],
    f"duplicate decision line numbers: {msgs}",
)

# 3. Duplicate section heading fails (e.g. second ## Map notes from merge=union, or ## Topic ## ).
_, _, _, dissues, msgs = run_check(
    {
        "README.md": "[Places](docs/decisions/places.md#map-notes)\n",
        "docs/decisions/places.md": (
            "# Decisions: places\n\n"
            "## Map notes\n\n"
            "- 2026-11-27 **First.** Why.\n\n"
            "## Map notes ## \n\n"
            "- 2026-12-26 **Second.** Why.\n"
        ),
    }
)
expect(dissues == 1, f"duplicate section heading fails: {dissues} {msgs}")
expect(
    len(msgs) == 1 and "docs/decisions/places.md: 7: duplicate heading (Map notes; first at line 3)" in msgs[0],
    f"duplicate heading message: {msgs}",
)

# 4. Fenced blocks (4-backtick wrapping 3-backtick, ~~~, and ```info) are ignored and preserve line numbers.
_, _, _, dissues, msgs = run_check(
    {
        "README.md": "[Places](docs/decisions/places.md#layout)\n",
        "docs/decisions/places.md": (
            "# Decisions: places\n\n"
            "## Layout\n\n"
            "````markdown\n"
            "## Layout\n"
            "```foo\n"
            "- 2026-12-14 **Fake.** Inside nested fence.\n"
            "```\n"
            "- 2026-12-14 **Fake.** Inside 4-backtick fence.\n"
            "````\n\n"
            "~~~text\n"
            "- 2026-12-14 **Fake tilde.** First.\n"
            "- 2026-12-14 **Fake tilde.** Second.\n"
            "~~~\n\n"
            "- 2026-12-14 **Real.** First.\n"
            "- 2026-12-14 **Real.** Second.\n"
        ),
    }
)
expect(dissues == 1, f"fenced block ignored, real duplicate caught: {dissues} {msgs}")
expect(
    len(msgs) == 1 and "docs/decisions/places.md: 19: duplicate decision" in msgs[0] and "first at line 18" in msgs[0],
    f"line numbers preserved after fences: {msgs}",
)

# 5. Broken relative links and anchors still fail.
links, broken, _, _, msgs = run_check(
    {
        "README.md": "[Missing](docs/missing.md) [BadAnchor](docs/guide.md#nope)\n",
        "docs/guide.md": "# Guide\n",
    }
)
expect(links == 2 and broken == 2, f"broken link and anchor fail: links={links} broken={broken} msgs={msgs}")

# 6. CLI main() end-to-end exit codes and output via git ls-files.
code, out = run_cli(
    {
        "README.md": "[Places](docs/decisions/places.md#layout)\n",
        "docs/decisions/places.md": "# Decisions\n\n## Layout\n\n- 2026-12-14 **One.** Why.\n",
    }
)
expect(code == 0 and "1 links in 2 files, 0 broken; 1 decision files, 0 duplicates" in out, f"CLI pass: {code} {out!r}")

code, out = run_cli(
    {
        "README.md": "[Places](docs/decisions/places.md#layout)\n",
        "docs/decisions/places.md": "# Decisions\n\n## Layout\n\n- 2026-12-14 **One.** A.\n- 2026-12-14 **One.** B.\n",
    }
)
expect(code == 1 and "1 duplicates" in out, f"CLI duplicate fails: {code} {out!r}")

code, out = run_cli({"README.md": "No links at all.\n"})
expect(code == 1 and "0 links in 1 files" in out, f"CLI zero links fails: {code} {out!r}")

# 7. android.yml build job runs both check-links-check.py and check-links.py (ignoring # comments).
workflow = ANDROID_WORKFLOW.read_text(encoding="utf-8")
jobs_section = workflow[workflow.index("\njobs:\n") :]
parts = re.split(r"(?m)^  ([a-z0-9-]+):\s*$", jobs_section)
job_blocks = dict(zip(parts[1::2], parts[2::2]))
build_active_lines = "\n".join(
    line for line in job_blocks.get("build", "").splitlines() if not line.lstrip().startswith("#")
)
expect(
    re.search(r"python3\s+-I\s+scripts/ci/check-links-check\.py\b", build_active_lines) is not None,
    "android.yml build job does not run scripts/ci/check-links-check.py",
)
expect(
    re.search(r"python3\s+-I\s+\.agents/skills/verify/check-links\.py\b", build_active_lines) is not None,
    "android.yml build job does not run .agents/skills/verify/check-links.py",
)

if failures:
    for failure in failures:
        print(f"::error::check-links-check: {failure}")
    sys.exit(1)
print("check-links-check: ok")
