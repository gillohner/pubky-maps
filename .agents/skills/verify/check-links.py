"""Checks relative links, #anchors, and decision records across tracked Markdown files. No network.

Usage, from the repository root: python3 -I .agents/skills/verify/check-links.py
"""

import pathlib
import re
import subprocess
import sys

LINK = re.compile(r"\]\(([^)\s]+)\)")
FENCE_OPEN = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")
DECISION = re.compile(r"^- (\d{4}-\d{2}-\d{2}) \*\*(.+?)\*\*")
HEADING = re.compile(r"^(#{1,6})[ \t]+(.+?)(?:[ \t]+#+)?[ \t]*$")


def strip_fenced_preserve_lines(text: str) -> str:
    """Blanks fenced code blocks while keeping newlines so reported line numbers stay exact."""
    out: list[str] = []
    fence_char = ""
    fence_len = 0
    for line in text.splitlines():
        if fence_char:
            stripped = line.lstrip(" ")
            indent = len(line) - len(stripped)
            if (
                indent <= 3
                and stripped.startswith(fence_char * fence_len)
                and not stripped.strip(fence_char).strip(" \t")
            ):
                fence_char = ""
                fence_len = 0
            out.append("")
            continue
        match = FENCE_OPEN.match(line)
        if match:
            fence, info = match.group(1), match.group(2)
            # CommonMark: a backtick fence's info string cannot contain backticks.
            if fence[0] != "`" or "`" not in info:
                fence_char = fence[0]
                fence_len = len(fence)
                out.append("")
                continue
        out.append(line)
    return "\n".join(out)


def anchors(page: pathlib.Path) -> set[str]:
    """The anchors GitHub gives the headings of a page; a repeated heading gets -1, -2, ..."""
    seen: dict[str, int] = {}
    found = set()
    stripped = strip_fenced_preserve_lines(page.read_text(encoding="utf-8"))
    for line in stripped.splitlines():
        match = HEADING.match(line)
        if not match:
            continue
        text = re.sub(r"\[([^]]*)\]\([^)]*\)", r"\1", match.group(2)).lower()
        slug = re.sub(r"[^\w\- ]", "", text).replace(" ", "-")
        count = seen.get(slug, 0)
        seen[slug] = count + 1
        found.add(f"{slug}-{count}" if count else slug)
    return found


def display_path(page: pathlib.Path, root: pathlib.Path | None = None) -> str:
    if root is not None:
        resolved_root = root.resolve()
        resolved_page = (resolved_root / page if not page.is_absolute() else page).resolve()
        try:
            return resolved_page.relative_to(resolved_root).as_posix()
        except ValueError:
            return page.as_posix()
    if page.is_absolute():
        try:
            return page.resolve().relative_to(pathlib.Path.cwd().resolve()).as_posix()
        except ValueError:
            return page.as_posix()
    return pathlib.PurePosixPath(page.as_posix()).as_posix()


def is_decision_file(page: pathlib.Path, root: pathlib.Path | None = None) -> bool:
    """True for topic decision logs under docs/decisions/, excluding README.md."""
    rel = display_path(page, root)
    return rel.startswith("docs/decisions/") and rel.count("/") == 2 and page.name != "README.md"


def decision_problems(page: pathlib.Path, root: pathlib.Path | None = None) -> list[str]:
    """Finds duplicate (date, heading) decisions or duplicate section headings in a decision log."""
    if not is_decision_file(page, root):
        return []
    display = display_path(page, root)
    stripped = strip_fenced_preserve_lines(page.read_text(encoding="utf-8"))
    seen_decisions: dict[tuple[str, str], int] = {}
    seen_headings: dict[tuple[int, tuple[str, ...], str], int] = {}
    parent_stack: list[str] = [""] * 7
    problems: list[str] = []
    for lineno, line in enumerate(stripped.splitlines(), 1):
        heading_match = HEADING.match(line)
        if heading_match:
            level = len(heading_match.group(1))
            heading_text = " ".join(heading_match.group(2).split())
            norm_heading = heading_text.casefold()
            parent_stack[level] = norm_heading
            for deeper in range(level + 1, len(parent_stack)):
                parent_stack[deeper] = ""
            hkey = (level, tuple(parent_stack[1:level]), norm_heading)
            if hkey in seen_headings:
                problems.append(f"{display}: {lineno}: duplicate heading ({heading_text}; first at line {seen_headings[hkey]})")
            else:
                seen_headings[hkey] = lineno
            continue
        decision_match = DECISION.match(line)
        if decision_match:
            date = decision_match.group(1)
            heading = " ".join(decision_match.group(2).split())
            dkey = (date, heading.casefold())
            if dkey in seen_decisions:
                problems.append(
                    f"{display}: {lineno}: duplicate decision ({date} **{heading}**; first at line {seen_decisions[dkey]})"
                )
            else:
                seen_decisions[dkey] = lineno
    return problems


def check_all(pages: list[pathlib.Path], root: pathlib.Path | None = None) -> tuple[int, int, int, int, list[str]]:
    """Checks relative links, #anchors, and duplicate decisions/headings across [pages]."""
    links = broken = decision_files = decision_issue_count = 0
    anchor_cache: dict[pathlib.Path, set[str]] = {}
    messages: list[str] = []
    base = root.resolve() if root is not None else pathlib.Path.cwd()
    for page in pages:
        resolved_page = (base / page if not page.is_absolute() else page).resolve()
        display = display_path(resolved_page, root)
        stripped = strip_fenced_preserve_lines(resolved_page.read_text(encoding="utf-8"))
        text = re.sub(r"`[^`\n]*`", "", stripped)
        for link in LINK.findall(text):
            if re.match(r"[a-z][a-z0-9+.-]*:", link):
                continue
            links += 1
            path, _, anchor = link.partition("#")
            target = (resolved_page.parent / path if path else resolved_page).resolve()
            if not target.exists():
                problem = "no such file"
            elif anchor and target.suffix == ".md":
                target_anchors = anchor_cache.get(target)
                if target_anchors is None:
                    target_anchors = anchors(target)
                    anchor_cache[target] = target_anchors
                if anchor not in target_anchors:
                    problem = "no such heading"
                else:
                    continue
            else:
                continue
            broken += 1
            messages.append(f"{display}: {link}: {problem}")
        if is_decision_file(resolved_page, root):
            decision_files += 1
            issues = decision_problems(resolved_page, root)
            decision_issue_count += len(issues)
            messages.extend(issues)
    return links, broken, decision_files, decision_issue_count, messages


def listed_markdown_pages(root: pathlib.Path | None = None) -> list[pathlib.Path]:
    listed = subprocess.run(
        ["git", "ls-files", "-co", "--exclude-standard", "*.md"],
        cwd=root,
        capture_output=True,
        text=True,
        check=True,
    )
    base = root if root is not None else pathlib.Path(".")
    return [base / p for p in listed.stdout.splitlines() if (base / p).is_file()]


def main(root: pathlib.Path | None = None) -> int:
    pages = listed_markdown_pages(root)
    links, broken, decision_files, decision_issues, messages = check_all(pages, root)
    for message in messages:
        print(message)
    print(f"{links} links in {len(pages)} files, {broken} broken; {decision_files} decision files, {decision_issues} duplicates")
    return 1 if broken or decision_issues or not links else 0


if __name__ == "__main__":
    sys.exit(main())
