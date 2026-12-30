#!/usr/bin/env python3
"""Checks that every workflow in .github/workflows and every composite action in .github/actions
pins external actions and reusable workflows to full 40-character commit SHAs (and Docker actions
to sha256 digests), that each action uses the same pin everywhere, and that
.github/workflows/android.yml runs this check in its build job.
CI: android.yml, build job.

Usage: action-pins-check.py [path ...]   (default: .github/workflows/*.yml|yaml and .github/actions/**/action.yml|yaml)
"""
from pathlib import Path, PurePosixPath
import re
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
WORKFLOW_GLOBS = (".github/workflows/*.yml", ".github/workflows/*.yaml")
ACTION_GLOBS = (".github/actions/**/action.yml", ".github/actions/**/action.yaml")

SHA_REF = re.compile(r"^[0-9a-f]{40}$")
DOCKER_SHA256 = re.compile(r"^docker://.+@sha256:[0-9a-f]{64}$")
BLOCK_HEADER = re.compile(r"^([|>])(?:[0-9]+[+-]?|[+-][0-9]?)?\s*(?:#.*)?$")
YAML_KEY = re.compile(r"^([ \t]*)(-\s+)?([A-Za-z0-9_.-]+)[ \t]*:(.*)$")
JOB_KEY = re.compile(r"^([ \t]+)([A-Za-z0-9_-]+)[ \t]*:(?:[ \t]*(?:#.*)?)?$")


def strip_comment_and_quotes(raw):
    """Extracts a single-line YAML scalar value, removing any trailing comment and outer quotes."""
    text = raw.strip()
    if not text or text.startswith("#"):
        return ""
    if text[0] in ("'", '"'):
        quote = text[0]
        i = 1
        out = []
        while i < len(text):
            ch = text[i]
            if quote == "'" and ch == "'" and i + 1 < len(text) and text[i + 1] == "'":
                out.append("'")
                i += 2
                continue
            if quote == '"' and ch == "\\" and i + 1 < len(text):
                out.append(text[i + 1])
                i += 2
                continue
            if ch == quote:
                return "".join(out).strip()
            out.append(ch)
            i += 1
        return "".join(out).strip()
    return re.split(r"[ \t]+#", text, maxsplit=1)[0].strip()


def extract_uses(text, kind):
    """Returns [(context, line_number, uses_value)] from a workflow (`kind='workflow'`) or
    composite action (`kind='action'`) YAML text, ignoring comments and `run:` / other block scalars.
    """
    lines = text.splitlines()
    found = []
    i = 0

    def skip_block(base_indent):
        nonlocal i
        i += 1
        parts = []
        while i < len(lines):
            line = lines[i]
            stripped = line.strip()
            if not stripped:
                i += 1
                continue
            indent = len(line) - len(line.lstrip(" \t"))
            if indent <= base_indent:
                break
            parts.append(stripped)
            i += 1
        return " ".join(parts).strip()

    section = None  # "jobs" for workflows, "runs" for composite actions
    job_name = None
    job_indent = None
    job_field_indent = None
    in_steps = False
    steps_key_indent = None
    step_seq_indent = None
    step_field_indent = None

    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            i += 1
            continue
        indent = len(line) - len(line.lstrip(" \t"))

        if section is not None and indent == 0:
            section = None
            job_name = None
            job_indent = None
            job_field_indent = None
            in_steps = False
            steps_key_indent = None
            step_seq_indent = None
            step_field_indent = None

        if section is None:
            m = YAML_KEY.match(line)
            if indent == 0 and m and m.group(2) is None:
                key = m.group(3)
                if (kind == "workflow" and key == "jobs") or (kind == "action" and key == "runs"):
                    section = key
                    i += 1
                    continue
            if m and BLOCK_HEADER.match(m.group(4).strip()):
                skip_block(indent + len(m.group(2) or ""))
            else:
                i += 1
            continue

        if kind == "workflow" and section == "jobs":
            if job_indent is not None and indent <= job_indent:
                job_name = None
                job_indent = None
                job_field_indent = None
                in_steps = False
                steps_key_indent = None
                step_seq_indent = None
                step_field_indent = None
            if job_name is None:
                jm = JOB_KEY.match(line)
                if jm and indent > 0:
                    job_name = jm.group(2)
                    job_indent = indent
                    i += 1
                    continue
            if job_name is not None and job_field_indent is None and indent > job_indent:
                job_field_indent = indent

        if in_steps:
            if indent < steps_key_indent or (indent == steps_key_indent and not (stripped == "-" or stripped.startswith("- "))):
                in_steps = False
                steps_key_indent = None
                step_seq_indent = None
                step_field_indent = None
            elif step_seq_indent is None and (stripped == "-" or stripped.startswith("- ")):
                step_seq_indent = indent

        m = YAML_KEY.match(line)
        if in_steps and step_seq_indent is not None and indent == step_seq_indent and (stripped == "-" or stripped.startswith("- ")):
            # Entering a new sequence element inside `steps:`.
            step_field_indent = indent + len(m.group(2)) if m and m.group(2) is not None else None
        elif in_steps and step_seq_indent is not None and step_field_indent is None and indent > step_seq_indent:
            step_field_indent = indent

        if m:
            is_seq, key, rest = m.group(2) is not None, m.group(3), m.group(4).strip()
            block_indent = indent + len(m.group(2) or "")
            if not in_steps and not is_seq and key == "steps" and (
                (kind == "action" and indent > 0)
                or (kind == "workflow" and job_name is not None and indent == job_field_indent)
            ):
                in_steps = True
                steps_key_indent = indent
                step_seq_indent = None
                step_field_indent = None
                i += 1
                continue

            is_step_uses = in_steps and step_seq_indent is not None and (
                (is_seq and indent == step_seq_indent) or (not is_seq and indent == step_field_indent)
            )
            is_job_uses = kind == "workflow" and not in_steps and job_name is not None and not is_seq and indent == job_field_indent
            if key == "uses" and (is_step_uses or is_job_uses):
                context = f"job {job_name}" if kind == "workflow" and job_name else "composite action"
                line_no = i + 1
                if BLOCK_HEADER.match(rest):
                    val = skip_block(block_indent)
                else:
                    val = strip_comment_and_quotes(rest)
                    i += 1
                found.append((context, line_no, val))
                continue
            if BLOCK_HEADER.match(rest):
                skip_block(block_indent)
                continue

        i += 1

    return found


def check_uses_ref(where, uses_val, repo_root=None, local_actions=None):
    """Validates one `uses:` value and returns a problem message or None."""
    if not uses_val:
        return f"{where}: empty uses value"
    if uses_val.startswith("./") or uses_val.startswith("../"):
        if uses_val.startswith("../"):
            return f"{where}: local action escapes repository: {uses_val!r}"
        if "@" in uses_val:
            return f"{where}: local action must not carry '@ref': {uses_val!r}"
        rel = uses_val[2:].rstrip("/")
        parts = PurePosixPath(rel).parts
        if not rel or ".." in parts:
            return f"{where}: local action uses invalid traversal path: {uses_val!r}"
        norm = "/".join(parts)
        if not norm.startswith(".github/actions/"):
            return f"{where}: local action must live under .github/actions/: {uses_val!r}"
        if local_actions is not None:
            if norm not in local_actions:
                return f"{where}: local action not found: {uses_val!r}"
        elif repo_root is not None:
            root_resolved = repo_root.resolve()
            target = (repo_root / norm).resolve()
            if not target.is_relative_to(root_resolved):
                return f"{where}: local action escapes repository: {uses_val!r}"
            if not (target.is_dir() and any((target / name).is_file() for name in ("action.yml", "action.yaml", "Dockerfile"))):
                return f"{where}: local action has no action.yml/action.yaml/Dockerfile: {uses_val!r}"
        return None
    if uses_val.startswith("docker://"):
        if not DOCKER_SHA256.match(uses_val):
            return f"{where}: docker action is not pinned to @sha256:<64-hex>: {uses_val!r}"
        return None
    if "@" not in uses_val:
        return f"{where}: action reference has no @<40-hex-sha>: {uses_val!r}"
    target, ref = uses_val.rsplit("@", 1)
    if not target:
        return f"{where}: missing action name before '@': {uses_val!r}"
    if not SHA_REF.match(ref):
        return f"{where}: action is not pinned to a 40-char commit SHA: {uses_val!r}"
    return None


def check_files(workflows, actions, *, repo_root=None, local_actions=None):
    """Returns a list of pinning problems across {path: text} workflows and {path: text} composite actions."""
    problems = []
    pins_by_target = {}
    display_names = {}
    entries = [(path, text, "workflow") for path, text in sorted(workflows.items())] + [
        (path, text, "action") for path, text in sorted(actions.items())
    ]
    for path, text, kind in entries:
        for context, line_no, uses_val in extract_uses(text, kind):
            where = f"{path}:{line_no} ({context})"
            err = check_uses_ref(where, uses_val, repo_root=repo_root, local_actions=local_actions)
            if err:
                problems.append(err)
            elif not (uses_val.startswith("./") or uses_val.startswith("../")):
                target, ref = uses_val.rsplit("@", 1)
                key = target.lower()
                display_names.setdefault(key, target)
                pins_by_target.setdefault(key, {}).setdefault(ref, []).append(f"{path}:{line_no}")
    for key, refs in sorted(pins_by_target.items()):
        if len(refs) > 1:
            details = ", ".join(f"{ref} at {', '.join(locs)}" for ref, locs in sorted(refs.items()))
            problems.append(f"{display_names[key]!r} has {len(refs)} different pins: {details}")
    return problems


def check_android_wiring(android_text):
    """Ensures .github/workflows/android.yml runs this script as an active command in its `build` job."""
    jobs_match = re.search(r"(?m)^jobs:[ \t]*(?:#.*)?\n", android_text)
    if not jobs_match:
        return ["android.yml: no jobs: section found"]
    jobs_section = android_text[jobs_match.end() :]
    end = re.search(r"(?m)^[^\s#]", jobs_section)
    if end:
        jobs_section = jobs_section[: end.start()]
    first_job = re.search(r"(?m)^([ \t]+)[A-Za-z0-9_-]+:[ \t]*(?:#.*)?$", jobs_section)
    if not first_job:
        return ["android.yml: no jobs found under jobs:"]
    job_indent = re.escape(first_job.group(1))
    parts = re.split(rf"(?m)^{job_indent}([A-Za-z0-9_-]+):[ \t]*(?:#.*)?$", jobs_section)
    job_blocks = dict(zip(parts[1::2], parts[2::2]))
    build = job_blocks.get("build", "")
    if not build:
        return ["android.yml: no build job found"]

    steps_match = re.search(r"(?m)^([ \t]*)steps:[ \t]*(?:#.*)?\n", build)
    if not steps_match:
        return ["android.yml job build: no steps: section found"]
    steps_body = build[steps_match.end() :]
    first_step = re.search(r"(?m)^([ \t]*)- ", steps_body)
    if not first_step:
        return ["android.yml job build: no steps found"]
    step_list = re.split(rf"(?m)^{re.escape(first_step.group(1))}- ", steps_body)[1:]

    cmd_re = re.compile(r"^[ \t]*python3[ \t]+-I[ \t]+scripts/ci/action-pins-check\.py(?:[ \t]*(?:#.*)?)?$")
    if_false_re = re.compile(r"(?m)^[ \t]*if:[ \t]*['\"]?false['\"]?[ \t]*(?:#.*)?$")
    for step in step_list:
        if if_false_re.search(step):
            continue
        if any(cmd_re.match(line) for line in step.splitlines()):
            return []
    return ["android.yml job build: does not run `python3 -I scripts/ci/action-pins-check.py`"]


def self_check():
    """Tests tag/branch/short-SHA/docker/local-action rejection, pin drift across files, block scalars, heredocs, and android.yml wiring."""
    bad_workflow = """name: bad
on: push
jobs:
  call:
    uses: org/repo/.github/workflows/ci.yml@v1
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v5
      - uses: dtolnay/rust-toolchain@stable
      - name: cache
        uses: Swatinem/rust-cache@3d3c42e
      - uses: actions/upload-artifact@3D3C42E5AAC5BA805825DA76410C181273BA90B1
      - uses: actions/cache@main
      - uses: actions/checkout
      - uses: docker://postgres:18
      - uses: ./.github/actions/missing
      - uses: ../outside/action
      - uses: ./../../outside/action
      - uses: ./other/action
      - if: |
          true
        uses: actions/checkout@v5
      - uses: >-
          actions/setup-java@v4
        with:
          distribution: temurin
"""
    bad_action = """name: local
runs:
  using: composite
  steps:
    - uses: Swatinem/rust-cache@v2
"""
    found = check_files(
        {".github/workflows/bad.yml": bad_workflow},
        {".github/actions/bad/action.yml": bad_action},
        local_actions={".github/actions/rust-android"},
    )
    expected_snippets = (
        ":5 (job call): action is not pinned to a 40-char commit SHA: 'org/repo/.github/workflows/ci.yml@v1'",
        ":9 (job build): action is not pinned to a 40-char commit SHA: 'actions/checkout@v5'",
        ":10 (job build): action is not pinned to a 40-char commit SHA: 'dtolnay/rust-toolchain@stable'",
        ":12 (job build): action is not pinned to a 40-char commit SHA: 'Swatinem/rust-cache@3d3c42e'",
        ":13 (job build): action is not pinned to a 40-char commit SHA: 'actions/upload-artifact@3D3C42E5AAC5BA805825DA76410C181273BA90B1'",
        ":14 (job build): action is not pinned to a 40-char commit SHA: 'actions/cache@main'",
        ":15 (job build): action reference has no @<40-hex-sha>: 'actions/checkout'",
        ":16 (job build): docker action is not pinned to @sha256:<64-hex>: 'docker://postgres:18'",
        ":17 (job build): local action not found: './.github/actions/missing'",
        ":18 (job build): local action escapes repository: '../outside/action'",
        ":19 (job build): local action uses invalid traversal path: './../../outside/action'",
        ":20 (job build): local action must live under .github/actions/: './other/action'",
        ":23 (job build): action is not pinned to a 40-char commit SHA: 'actions/checkout@v5'",
        ":24 (job build): action is not pinned to a 40-char commit SHA: 'actions/setup-java@v4'",
        ".github/actions/bad/action.yml:5 (composite action): action is not pinned to a 40-char commit SHA: 'Swatinem/rust-cache@v2'",
    )
    failures = []
    for snippet in expected_snippets:
        if not any(snippet in problem for problem in found):
            failures.append(f"self-check: expected problem {snippet!r}, got {found}")
    if len(found) != len(expected_snippets):
        failures.append(f"self-check: expected {len(expected_snippets)} problems, got {len(found)}: {found}")

    good_workflow = """name: good
on: push
jobs:
  call:
    uses: org/repo/.github/workflows/ci.yml@3d3c42e5aac5ba805825da76410c181273ba90b1
  build:
    runs-on: ubuntu-latest
    steps:
      # - uses: actions/checkout@v5
      - uses: "actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1" # v7.0.1
      - uses: >-
          actions/setup-java@d1374f8ac74474200d16ef8ecee22c7ae7a51880
        with:
          java-version: "21"
      - uses: './.github/actions/rust-android'
      - uses: docker://alpine@sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
      - name: embedded yaml in run script
        run: |
          cat <<'YAML'
          steps:
            - uses: actions/checkout@v5
          YAML
      - run: |
          echo "      - uses: actions/checkout@v5"
      - name: nested input called uses
        uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9
        with:
          uses: ignored@v1
"""
    good_action = """name: rust
runs:
  using: composite
  steps:
    - uses: dtolnay/rust-toolchain@39008827e6b4319a349e9a42dfc90579dd25f1ca # stable
"""
    wrong = check_files(
        {
            ".github/workflows/good.yml": good_workflow,
            ".github/workflows/other.yml": (
                "name: other\non: push\njobs:\n  b:\n    steps:\n"
                "      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1\n"
                "      - uses: dtolnay/rust-toolchain@39008827e6b4319a349e9a42dfc90579dd25f1ca\n"
            ),
        },
        {".github/actions/rust-android/action.yml": good_action},
        local_actions={".github/actions/rust-android"},
    )
    if wrong:
        failures.append(f"self-check: valid workflow/action refused: {wrong}")

    drift = check_files(
        {
            ".github/workflows/a.yml": (
                "name: a\non: push\njobs:\n  j:\n    steps:\n"
                "      - uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9\n"
                "      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1\n"
                "      - uses: docker://alpine@sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\n"
            ),
            ".github/workflows/b.yml": (
                "name: b\non: push\njobs:\n  j:\n    steps:\n"
                "      - uses: actions/upload-artifact@043fb46d1a93c77aae656e7ea1c646434b22de86\n"
                "      - uses: docker://alpine@sha256:fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210\n"
            ),
        },
        {
            ".github/actions/x/action.yml": (
                "name: x\nruns:\n  using: composite\n  steps:\n"
                "    - uses: Actions/checkout@aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\n"
            ),
        },
    )
    for expected_drift in (
        "'actions/upload-artifact' has 2 different pins: "
        "043fb46d1a93c77aae656e7ea1c646434b22de86 at .github/workflows/b.yml:6, "
        "cf430e030ddbb5b0abf93d22962f4752f3646cd9 at .github/workflows/a.yml:6",
        "'actions/checkout' has 2 different pins: "
        "3d3c42e5aac5ba805825da76410c181273ba90b1 at .github/workflows/a.yml:7, "
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa at .github/actions/x/action.yml:5",
        "'docker://alpine' has 2 different pins: "
        "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef at .github/workflows/a.yml:8, "
        "sha256:fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210 at .github/workflows/b.yml:7",
    ):
        if expected_drift not in drift:
            failures.append(f"self-check: expected drift {expected_drift!r}, got {drift}")
    if len(drift) != 3:
        failures.append(f"self-check: expected 3 drift problems, got {len(drift)}: {drift}")

    for bad_wiring in (
        "jobs: # top of file\n  build:\n    steps:\n      - run: echo ok\n",
        "jobs:\n  build:\n    steps:\n      - run: echo python3 -I scripts/ci/action-pins-check.py\n",
        "jobs:\n  build:\n    steps:\n      - if: false\n        run: python3 -I scripts/ci/action-pins-check.py\n",
    ):
        if not check_android_wiring(bad_wiring):
            failures.append(f"self-check: bad android.yml wiring passed: {bad_wiring!r}")
    wired = "jobs: # top of file\n  build:\n    steps:\n      - run: |\n          python3 -I scripts/ci/action-pins-check.py\n"
    if check_android_wiring(wired):
        failures.append("self-check: wired android.yml failed wiring check")

    return failures


def main(args):
    failures = self_check()
    if args:
        workflows = {}
        actions = {}
        for raw in args:
            p = Path(raw)
            resolved = p.resolve()
            try:
                rel = str(resolved.relative_to(ROOT))
            except ValueError:
                rel = raw
            if p.name in ("action.yml", "action.yaml"):
                actions[rel] = p.read_text(encoding="utf-8")
            else:
                workflows[rel] = p.read_text(encoding="utf-8")
        failures += check_files(workflows, actions, repo_root=ROOT)
    else:
        workflows = {
            str(p.relative_to(ROOT)): p.read_text(encoding="utf-8")
            for pattern in WORKFLOW_GLOBS
            for p in sorted(ROOT.glob(pattern))
        }
        actions = {
            str(p.relative_to(ROOT)): p.read_text(encoding="utf-8")
            for pattern in ACTION_GLOBS
            for p in sorted(ROOT.glob(pattern))
        }
        if not workflows:
            failures.append("no workflow files found under .github/workflows")
        android = ROOT / ".github/workflows/android.yml"
        failures += check_files(workflows, actions, repo_root=ROOT)
        failures += check_android_wiring(android.read_text(encoding="utf-8"))

    for f in failures:
        print(f"::error::action-pins-check: {f}")
    if failures:
        return 1
    print(f"action pins: ok ({len(workflows)} workflows, {len(actions)} composite actions)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
