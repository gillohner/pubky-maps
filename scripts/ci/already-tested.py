#!/usr/bin/env python3
"""Decides whether a push to main or nightly schedule run can skip CI because its tree passed.

A push to `refs/heads/main` reuses a green `android.yml` run from the 100 newest successful runs
when ALL of these hold:
- its event is `push` or `workflow_dispatch`, and its branch is not `main`;
- its `head_commit.tree_id` equals `HEAD^{tree}` (the tree pushed to `main`);
- the pushed commit's first parent (`HEAD^1`) is contained in the run's head
  (`/compare/<parent>...<run head>` has `behind_by == 0`). Why: `merge-main.py` merges `main` into
  a branch that `main` moved under before running tests, so the tree that CI actually tested was
  the merged tree, not `head_commit.tree_id`;
- in the run's latest attempt (`/actions/runs/<id>/jobs?filter=latest`), `changes`, `build`, `apk`,
  and every `emulator-smoke` matrix part concluded `success`, and no job concluded anything other
  than `success` or `skipped`.

A `schedule` run reuses a full run on `main` when a successful run on `main` (`schedule` or
`workflow_dispatch`) has `head_commit.tree_id == HEAD^{tree}` and every job of android.yml, with
every matrix part, concluded `success` (because a skipped nightly run also reports
`status=success`).

A branch that changes android.yml or these scripts is reused like any other: its run and main's
take both from the same tree, so main's run would answer the same.

All other events (branch pushes, pull requests, manual `workflow_dispatch`) return `tested=false`
without making any API call. Any doubt, HTTP error, timeout, unexpected JSON, or missing field
returns `tested=false` with exit 0 and writes the reason in a single `::notice::` line.

CI: .github/workflows/android.yml (`changes` job).
Usage: already-tested.py
"""
import http.client
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

API_BASE = "https://api.github.com"
DEFAULT_TIMEOUT_S = 15.0
MAX_RESPONSE_BYTES = 10 * 1024 * 1024
MAX_RUNS = 100
MAX_JOB_PAGES = 5
SHA_RE = re.compile(r"^[0-9a-fA-F]{40}$")
REPO_RE = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
WORKFLOW_PATH = Path(__file__).resolve().parents[2] / ".github/workflows/android.yml"


class AlreadyTestedError(Exception):
    """Any failure, timeout, HTTP error, or unexpected payload that must fail safe to tested=false."""


class _SameApiHostRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Refuses redirects off https://api.github.com so GITHUB_TOKEN never reaches another host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        parsed = urllib.parse.urlsplit(newurl)
        if parsed.scheme != "https" or parsed.hostname != "api.github.com" or parsed.port not in (None, 443):
            raise urllib.error.URLError(f"refusing redirect to {parsed.netloc or newurl}")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _is_github_api_url(url: str) -> bool:
    parsed = urllib.parse.urlsplit(url)
    return parsed.scheme == "https" and parsed.hostname == "api.github.com" and parsed.port in (None, 443)


def _redact(text: str, token: str) -> str:
    cleaned = " ".join(str(text).splitlines())
    if token:
        cleaned = cleaned.replace(token, "[redacted]")
    return cleaned


def fetch_json(
    url: str,
    token: str = "",
    timeout: float = DEFAULT_TIMEOUT_S,
    opener_factory=urllib.request.build_opener,
):
    """Fetches JSON from GitHub REST API with a timeout, never sending GITHUB_TOKEN to another host."""
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "pubky-maps-ci",
    }
    if token and _is_github_api_url(url):
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    opener = opener_factory(_SameApiHostRedirectHandler())
    try:
        with opener.open(req, timeout=timeout) as resp:
            raw = resp.read(MAX_RESPONSE_BYTES + 1)
    except urllib.error.HTTPError as e:
        raise AlreadyTestedError(f"GitHub API HTTP {e.code}") from None
    except (urllib.error.URLError, TimeoutError, http.client.HTTPException, OSError) as e:
        raise AlreadyTestedError(f"GitHub API request failed: {_redact(type(e).__name__ + ': ' + str(e), token)}") from None
    if len(raw) > MAX_RESPONSE_BYTES:
        raise AlreadyTestedError("GitHub API response exceeded size limit")
    try:
        return json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as e:
        raise AlreadyTestedError(f"GitHub API returned invalid JSON: {e}") from None


def read_matrix_parts(workflow_text: str, job_name: str) -> list[str]:
    """Reads `strategy.matrix.part` values for `job_name` from android.yml."""
    m = re.search(rf"(?m)^  {re.escape(job_name)}:\s*(?:#.*)?$", workflow_text)
    if not m:
        raise AlreadyTestedError(f"job {job_name!r} not found in android.yml")
    rest = workflow_text[m.end():]
    next_job = re.search(r"(?m)^  [A-Za-z0-9_-]+:\s*(?:#.*)?$", rest)
    job_body = rest[: next_job.start()] if next_job else rest
    clean_body = re.sub(r"(?m)#[^\n]*", "", job_body)
    part_match = re.search(r"(?m)^\s*part:\s*\[([^\]]+)\]", clean_body)
    if not part_match:
        raise AlreadyTestedError(f"job {job_name!r} has no matrix part list in android.yml")
    parts = [p.strip().strip("'\"") for p in part_match.group(1).split(",") if p.strip()]
    if not parts:
        raise AlreadyTestedError(f"job {job_name!r} has an empty matrix part list in android.yml")
    return parts


def all_job_names(workflow_text: str) -> set[str]:
    """Every job of android.yml as the API names it, one entry per matrix part."""
    _, sep, jobs_text = workflow_text.partition("\njobs:\n")
    names: set[str] = set()
    parts = re.split(r"(?m)^  ([A-Za-z0-9_-]+):\s*(?:#.*)?$", jobs_text)
    for name, body in zip(parts[1::2], parts[2::2]):
        if re.search(r"(?m)^    strategy:", body):
            names.update(f"{name} ({part})" for part in read_matrix_parts(workflow_text, name))
        else:
            names.add(name)
    if not sep or not names:
        raise AlreadyTestedError("no jobs found in android.yml")
    return names


def _git_sha(cwd: Path | None, rev: str) -> str:
    try:
        proc = subprocess.run(
            ["git", "rev-parse", "--verify", "-q", rev],
            cwd=cwd,
            capture_output=True,
            text=True,
            timeout=15,
        )
    except (OSError, subprocess.SubprocessError) as e:
        raise AlreadyTestedError(f"git rev-parse {rev} failed: {e}") from None
    sha = proc.stdout.strip()
    if proc.returncode != 0 or not SHA_RE.fullmatch(sha):
        raise AlreadyTestedError(f"git could not resolve {rev}")
    return sha.lower()


def _require_dict(obj, what: str) -> dict:
    if not isinstance(obj, dict):
        raise AlreadyTestedError(f"unexpected JSON for {what}: expected object")
    return obj


def _require_list(obj, what: str) -> list:
    if not isinstance(obj, list):
        raise AlreadyTestedError(f"unexpected JSON for {what}: expected list")
    return obj


def _require_sha(obj, what: str) -> str:
    if not isinstance(obj, str) or not SHA_RE.fullmatch(obj):
        raise AlreadyTestedError(f"missing or invalid SHA for {what}")
    return obj.lower()


def _require_int(obj, what: str) -> int:
    if not isinstance(obj, int) or isinstance(obj, bool):
        raise AlreadyTestedError(f"missing or invalid integer for {what}")
    return obj


def _fetch_jobs(fetch, api_base: str, repo: str, run_id: int) -> list[dict]:
    jobs: list[dict] = []
    total_count = 0
    for page in range(1, MAX_JOB_PAGES + 1):
        url = f"{api_base}/repos/{repo}/actions/runs/{run_id}/jobs?filter=latest&per_page=100&page={page}"
        payload = _require_dict(fetch(url), f"run {run_id} jobs")
        total_count = _require_int(payload.get("total_count"), f"run {run_id} jobs.total_count")
        if total_count < 0:
            raise AlreadyTestedError(f"negative jobs.total_count for run {run_id}")
        batch = _require_list(payload.get("jobs"), f"run {run_id} jobs.jobs")
        for item in batch:
            jobs.append(_require_dict(item, f"run {run_id} job entry"))
        if not batch or len(jobs) >= total_count:
            break
    if len(jobs) < total_count:
        raise AlreadyTestedError(f"incomplete job list for run {run_id} ({len(jobs)}/{total_count})")
    return jobs


def _check_jobs(jobs: list[dict], required_success: set[str], run_id: int) -> str | None:
    """Returns None if all jobs satisfy the rule, or a human-readable rejection reason."""
    conclusions: dict[str, list[str]] = {}
    for job in jobs:
        name = job.get("name")
        if not isinstance(name, str) or not name:
            raise AlreadyTestedError(f"missing job name in run {run_id}")
        status = job.get("status")
        if not isinstance(status, str):
            raise AlreadyTestedError(f"missing job status for {name!r} in run {run_id}")
        if status != "completed":
            return f"run {run_id} job {name!r} has status {status!r}"
        conclusion = job.get("conclusion")
        if not isinstance(conclusion, str):
            raise AlreadyTestedError(f"missing conclusion for {name!r} in run {run_id}")
        if conclusion not in ("success", "skipped"):
            return f"run {run_id} job {name!r} concluded {conclusion!r}"
        conclusions.setdefault(name, []).append(conclusion)

    for req in sorted(required_success):
        seen = conclusions.get(req)
        if not seen:
            return f"run {run_id} is missing required job {req!r}"
        bad_conc = next((c for c in seen if c != "success"), None)
        if bad_conc is not None:
            return f"run {run_id} job {req!r} concluded {bad_conc!r}"
    return None


def _run_matches_repo(run: dict, repo: str) -> bool:
    head_repo = run.get("head_repository")
    return isinstance(head_repo, dict) and head_repo.get("full_name") == repo


def _decide_main_push(
    repo: str,
    workflow_text: str,
    fetch,
    api_base: str,
    cwd: Path | None,
) -> tuple[bool, str]:
    smoke_parts = read_matrix_parts(workflow_text, "emulator-smoke")
    required_jobs = {"changes", "build", "apk", *(f"emulator-smoke ({part})" for part in smoke_parts)}
    head_tree = _git_sha(cwd, "HEAD^{tree}")
    parent = _git_sha(cwd, "HEAD^1")

    runs_url = f"{api_base}/repos/{repo}/actions/workflows/android.yml/runs?status=success&per_page={MAX_RUNS}"
    payload = _require_dict(fetch(runs_url), "workflow runs")
    runs = _require_list(payload.get("workflow_runs"), "workflow_runs")[:MAX_RUNS]

    reject_reason: str | None = None
    for entry in runs:
        run = _require_dict(entry, "workflow run")
        status = run.get("status")
        conclusion = run.get("conclusion")
        event = run.get("event")
        head_branch = run.get("head_branch")
        if not isinstance(status, str) or not isinstance(event, str):
            raise AlreadyTestedError("missing status or event on workflow run")
        if status != "completed" or conclusion != "success":
            continue
        if event not in ("push", "workflow_dispatch"):
            continue
        if not isinstance(head_branch, str) or not head_branch or head_branch == "main":
            continue
        if not _run_matches_repo(run, repo):
            continue

        run_id = _require_int(run.get("id"), "workflow run id")
        if run_id <= 0:
            raise AlreadyTestedError(f"invalid workflow run id: {run_id}")
        head_sha = _require_sha(run.get("head_sha"), f"run {run_id} head_sha")
        head_commit = _require_dict(run.get("head_commit"), f"run {run_id} head_commit")
        tree_id = _require_sha(head_commit.get("tree_id"), f"run {run_id} head_commit.tree_id")
        if tree_id != head_tree:
            continue

        compare_url = f"{api_base}/repos/{repo}/compare/{parent}...{head_sha}"
        compare = _require_dict(fetch(compare_url), f"compare {parent[:7]}...{head_sha[:7]}")
        behind_by = _require_int(compare.get("behind_by"), "compare.behind_by")
        if behind_by != 0:
            reject_reason = (
                f"run {run_id} matched tree {head_tree[:7]} but head {head_sha[:7]} is behind "
                f"parent {parent[:7]} by {behind_by}"
            )
            continue

        jobs = _fetch_jobs(fetch, api_base, repo, run_id)
        job_err = _check_jobs(jobs, required_jobs, run_id)
        if job_err is not None:
            reject_reason = job_err
            continue

        return True, (
            f"::notice::already tested: reusing android.yml run {run_id} "
            f"({event} on {head_branch} @ {head_sha[:7]}, tree {head_tree[:7]})"
        )

    why = reject_reason or f"no matching successful branch run in latest {MAX_RUNS} runs for tree {head_tree[:7]}"
    return False, f"::notice::running full CI: {why}"


def _decide_schedule(
    repo: str,
    workflow_text: str,
    fetch,
    api_base: str,
    cwd: Path | None,
) -> tuple[bool, str]:
    required_jobs = all_job_names(workflow_text)
    head_tree = _git_sha(cwd, "HEAD^{tree}")

    runs_url = (
        f"{api_base}/repos/{repo}/actions/workflows/android.yml/runs"
        f"?status=success&branch=main&per_page={MAX_RUNS}"
    )
    payload = _require_dict(fetch(runs_url), "workflow runs")
    runs = _require_list(payload.get("workflow_runs"), "workflow_runs")[:MAX_RUNS]

    reject_reason: str | None = None
    for entry in runs:
        run = _require_dict(entry, "workflow run")
        status = run.get("status")
        conclusion = run.get("conclusion")
        event = run.get("event")
        head_branch = run.get("head_branch")
        if not isinstance(status, str) or not isinstance(event, str):
            raise AlreadyTestedError("missing status or event on workflow run")
        if status != "completed" or conclusion != "success":
            continue
        if event not in ("schedule", "workflow_dispatch") or head_branch != "main":
            continue
        if not _run_matches_repo(run, repo):
            continue

        run_id = _require_int(run.get("id"), "workflow run id")
        if run_id <= 0:
            raise AlreadyTestedError(f"invalid workflow run id: {run_id}")
        head_sha = _require_sha(run.get("head_sha"), f"run {run_id} head_sha")
        head_commit = _require_dict(run.get("head_commit"), f"run {run_id} head_commit")
        tree_id = _require_sha(head_commit.get("tree_id"), f"run {run_id} head_commit.tree_id")
        if tree_id != head_tree:
            continue

        jobs = _fetch_jobs(fetch, api_base, repo, run_id)
        job_err = _check_jobs(jobs, required_jobs, run_id)
        if job_err is not None:
            reject_reason = job_err
            continue

        return True, (
            f"::notice::already tested: reusing full run {run_id} "
            f"({event} on main @ {head_sha[:7]}, tree {head_tree[:7]})"
        )

    why = reject_reason or f"no full green run on main for tree {head_tree[:7]}"
    return False, f"::notice::running full nightly CI: {why}"


def evaluate(
    env: dict[str, str],
    *,
    fetch=None,
    api_base: str = API_BASE,
    cwd: Path | None = None,
    workflow_path: Path = WORKFLOW_PATH,
    timeout: float = DEFAULT_TIMEOUT_S,
) -> tuple[bool, str]:
    """Evaluates whether the current run can skip CI. Never raises; falls back to (False, notice)."""
    event = env.get("GITHUB_EVENT_NAME", "")
    ref = env.get("GITHUB_REF", "")
    token = env.get("GITHUB_TOKEN", "")

    if not ((event == "push" and ref == "refs/heads/main") or (event == "schedule" and ref in ("", "refs/heads/main"))):
        label = event or "unknown"
        detail = f"{label} on {ref}" if ref else label
        return False, f"::notice::running full CI: {detail} is not a main push or nightly schedule"

    repo = env.get("GITHUB_REPOSITORY", "")
    if not REPO_RE.fullmatch(repo):
        return False, f"::notice::running full CI: invalid or missing GITHUB_REPOSITORY ({repo!r})"

    if fetch is None:
        fetch = lambda url: fetch_json(url, token=token, timeout=timeout)

    try:
        workflow_text = workflow_path.read_text(encoding="utf-8")
        if event == "push":
            return _decide_main_push(repo, workflow_text, fetch, api_base, cwd)
        return _decide_schedule(repo, workflow_text, fetch, api_base, cwd)
    except AlreadyTestedError as e:
        return False, f"::notice::running full CI: {_redact(str(e), token)}"
    except OSError as e:
        return False, f"::notice::running full CI: {_redact(str(e), token)}"
    except Exception as e:  # noqa: BLE001 (any unexpected error must fail safe to tested=false)
        return False, f"::notice::running full CI: unexpected {type(e).__name__}: {_redact(str(e), token)}"


def main(argv: list[str] | None = None, env: dict[str, str] | None = None) -> int:
    environ = dict(os.environ if env is None else env)
    tested, notice = evaluate(environ)
    print(notice)
    output_path = environ.get("GITHUB_OUTPUT", "")
    if output_path:
        with open(output_path, "a", encoding="utf-8") as f:
            f.write(f"tested={'true' if tested else 'false'}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
