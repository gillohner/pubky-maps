#!/usr/bin/env python3
"""Checks scripts/ci/already-tested.py and its wiring in .github/workflows/android.yml.

Exercises a local fixture HTTP server and real temporary git repositories for:
- main push reuse: same tree tested as head (behind_by=0), parent not contained (behind_by=1),
  other tree, skipped emulator-smoke part, run on main, pull_request run, >100 runs, HTTP 500,
  socket timeout, broken JSON, missing fields;
- nightly schedule reuse: full green same tree -> true, green but skipped jobs -> false (unless an
  earlier full run in the window matches), older tree -> false, last night red -> false;
- branches, fork PRs, manual workflow_dispatch -> false without any API call;
- GITHUB_TOKEN never sent off api.github.com and never printed on errors or notices;
- android.yml wiring (cron schedule, changes permissions, tested output, downstream skip, nightly
  full run, narrow branch frames filter excluding *Test/, cache comment, check step in build).

CI: android.yml, build job.
Usage: already-tested-check.py
"""
import contextlib
import http.server
import importlib.util
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SCRIPT = HERE / "already-tested.py"
WORKFLOW = ROOT / ".github/workflows/android.yml"

spec = importlib.util.spec_from_file_location("already_tested", SCRIPT)
already_tested = importlib.util.module_from_spec(spec)
spec.loader.exec_module(already_tested)

failures: list[str] = []
SECRET_TOKEN = "ghp_super_secret_check_token_value_12345"
GIT_ENV = {
    **os.environ,
    "GIT_CONFIG_GLOBAL": os.devnull,
    "GIT_CONFIG_NOSYSTEM": "1",
    "GIT_AUTHOR_NAME": "t",
    "GIT_AUTHOR_EMAIL": "t@invalid",
    "GIT_COMMITTER_NAME": "t",
    "GIT_COMMITTER_EMAIL": "t@invalid",
}


def expect(cond: bool, what: str) -> None:
    if not cond:
        failures.append(what)


def git(cwd: Path, *args: str) -> str:
    return subprocess.run(
        ["git", *args], cwd=cwd, capture_output=True, text=True, check=True, env=GIT_ENV
    ).stdout.strip()


def commit(repo: Path, files: dict[str, str], msg: str) -> str:
    for rel, content in files.items():
        path = repo / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", msg)
    return git(repo, "rev-parse", "HEAD")


class FixtureGitHub:
    """Local HTTP server mimicking GitHub's workflow runs, compare, and jobs endpoints."""

    def __init__(self) -> None:
        self.runs: list[dict] = []
        self.compares: dict[tuple[str, str], dict] = {}
        self.jobs: dict[int, dict] = {}
        self.http_500_prefixes: tuple[str, ...] = ()
        self.timeout_prefixes: tuple[str, ...] = ()
        self.bad_json_prefixes: tuple[str, ...] = ()
        self.sleep_s: float = 0.25
        self.requests: list[tuple[str, dict[str, str]]] = []
        fixture = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):  # noqa: N802
                fixture.requests.append((self.path, {k.lower(): v for k, v in self.headers.items()}))
                if any(self.path.startswith(p) for p in fixture.timeout_prefixes):
                    time.sleep(fixture.sleep_s)
                    return
                if any(self.path.startswith(p) for p in fixture.http_500_prefixes):
                    self.send_response(500)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                if any(self.path.startswith(p) for p in fixture.bad_json_prefixes):
                    body = b"{broken json"
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                    return
                path_only = self.path.split("?", 1)[0]
                if path_only == "/repos/o/r/actions/workflows/android.yml/runs":
                    self.send_json({"total_count": len(fixture.runs), "workflow_runs": fixture.runs})
                elif path_only.startswith("/repos/o/r/compare/"):
                    spec_part = path_only.rsplit("/", 1)[1]
                    base, head = spec_part.split("...", 1)
                    payload = fixture.compares.get((base, head))
                    if payload is None:
                        self.send_response(404)
                        self.end_headers()
                        return
                    self.send_json(payload)
                elif path_only.startswith("/repos/o/r/actions/runs/") and path_only.endswith("/jobs"):
                    run_id = int(path_only.split("/")[-2])
                    payload = fixture.jobs.get(run_id)
                    if payload is None:
                        self.send_response(404)
                        self.end_headers()
                        return
                    self.send_json(payload)
                else:
                    self.send_response(404)
                    self.end_headers()

            def send_json(self, obj: dict) -> None:
                body = json.dumps(obj).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args) -> None:
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base_url = f"http://127.0.0.1:{self.server.server_address[1]}"

    def reset(self) -> None:
        self.runs = []
        self.compares = {}
        self.jobs = {}
        self.http_500_prefixes = ()
        self.timeout_prefixes = ()
        self.bad_json_prefixes = ()
        self.requests.clear()

    def shutdown(self) -> None:
        self.server.shutdown()
        self.server.server_close()


def make_run(
    run_id: int,
    *,
    event: str = "push",
    branch: str = "loop/feat",
    head_sha: str,
    tree_id: str,
    status: str = "completed",
    conclusion: str = "success",
    repo: str = "o/r",
) -> dict:
    return {
        "id": run_id,
        "event": event,
        "head_branch": branch,
        "head_sha": head_sha,
        "status": status,
        "conclusion": conclusion,
        "head_commit": {"id": head_sha, "tree_id": tree_id},
        "head_repository": {"full_name": repo},
    }


def make_jobs(*pairs: tuple[str, str], status: str = "completed") -> dict:
    jobs = [{"name": name, "status": status, "conclusion": conc} for name, conc in pairs]
    return {"total_count": len(jobs), "jobs": jobs}


FULL_BRANCH_JOBS = make_jobs(
    ("changes", "success"),
    ("build", "success"),
    ("apk", "success"),
    ("emulator-smoke (smoke-offline)", "success"),
    ("emulator-smoke (search-place)", "success"),
    ("emulator-smoke (sign-in-pois)", "success"),
    ("synonym-blocked", "skipped"),
    ("region-pack", "skipped"),
    ("frame-timing (baselined)", "skipped"),
    ("frame-timing (reported)", "skipped"),
    ("update-apks", "skipped"),
    ("update-probe", "skipped"),
)

FULL_NIGHTLY_JOBS = make_jobs(
    ("changes", "success"),
    ("build", "success"),
    ("apk", "success"),
    ("emulator-smoke (smoke-offline)", "success"),
    ("emulator-smoke (search-place)", "success"),
    ("emulator-smoke (sign-in-pois)", "success"),
    ("synonym-blocked", "success"),
    ("region-pack", "success"),
    ("frame-timing (baselined)", "success"),
    ("frame-timing (reported)", "success"),
    ("update-apks", "success"),
    ("update-probe", "success"),
)


def eval_repo(
    repo_dir: Path,
    api_base: str,
    *,
    event: str = "push",
    ref: str = "refs/heads/main",
    timeout: float = 2.0,
) -> tuple[bool, str]:
    return already_tested.evaluate(
        {
            "GITHUB_EVENT_NAME": event,
            "GITHUB_REF": ref,
            "GITHUB_REPOSITORY": "o/r",
            "GITHUB_TOKEN": SECRET_TOKEN,
        },
        api_base=api_base,
        cwd=repo_dir,
        workflow_path=WORKFLOW,
        timeout=timeout,
    )


fixture = FixtureGitHub()
try:
    with tempfile.TemporaryDirectory() as tmp:
        repo_dir = Path(tmp) / "repo"
        repo_dir.mkdir()
        git(repo_dir, "init", "-q", "-b", "main")
        base_sha = commit(repo_dir, {"a.txt": "base\n"}, "base")
        parent_sha = commit(repo_dir, {"main.txt": "m1\n"}, "main moved")
        # A branch containing parent, whose tree will match the squash merge onto main.
        git(repo_dir, "switch", "-q", "-c", "feat", parent_sha)
        feat_sha = commit(repo_dir, {"feat.txt": "feat\n"}, "feature")
        feat_tree = git(repo_dir, "rev-parse", f"{feat_sha}^{{tree}}")
        # A stale branch NOT containing parent, whose tree happens to equal feat_tree.
        git(repo_dir, "switch", "-q", "-c", "stale", base_sha)
        stale_sha = commit(repo_dir, {"main.txt": "m1\n", "feat.txt": "feat\n"}, "stale matching tree")
        expect(
            git(repo_dir, "rev-parse", f"{stale_sha}^{{tree}}") == feat_tree,
            "fixture setup: stale tree did not match feat_tree",
        )
        # Another commit with a different tree.
        other_sha = commit(repo_dir, {"other.txt": "other\n"}, "other")
        other_tree = git(repo_dir, "rev-parse", f"{other_sha}^{{tree}}")
        # Squash-merge feat onto main (parent is parent_sha, tree is feat_tree).
        git(repo_dir, "switch", "-q", "main")
        main_sha = commit(repo_dir, {"feat.txt": "feat\n"}, "squash feat (#1)")
        expect(git(repo_dir, "rev-parse", "HEAD^{tree}") == feat_tree, "fixture setup: main tree != feat_tree")
        expect(git(repo_dir, "rev-parse", "HEAD^1") == parent_sha, "fixture setup: main parent != parent_sha")

        # 1. Same tree and tested as it was (behind_by=0, all smoke parts green) -> true.
        fixture.reset()
        fixture.runs = [make_run(101, event="push", branch="loop/feat", head_sha=feat_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0, "status": "ahead"}
        fixture.jobs[101] = FULL_BRANCH_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is True and "101" in notice and notice.startswith("::notice::"), f"same tree push: {tested} {notice}")
        expect(SECRET_TOKEN not in notice, "GITHUB_TOKEN leaked into notice")
        expect(
            all("authorization" not in hdrs for _, hdrs in fixture.requests),
            f"GITHUB_TOKEN was sent to non-api.github.com fixture host: {fixture.requests}",
        )

        # workflow_dispatch on a branch also qualifies for 1a.
        fixture.reset()
        fixture.runs = [make_run(102, event="workflow_dispatch", branch="loop/feat", head_sha=feat_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
        fixture.jobs[102] = FULL_BRANCH_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is True and "102" in notice, f"workflow_dispatch branch run: {tested} {notice}")

        # 2. Same tree, but parent is NOT contained in the run's head (behind_by=1) -> false.
        fixture.reset()
        fixture.runs = [make_run(103, event="push", branch="stale", head_sha=stale_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, stale_sha)] = {"behind_by": 1, "status": "diverged"}
        fixture.jobs[103] = FULL_BRANCH_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False and "behind" in notice, f"parent not contained: {tested} {notice}")

        # 3. Other tree -> false (and makes no compare/jobs requests).
        fixture.reset()
        fixture.runs = [make_run(104, event="push", branch="other", head_sha=other_sha, tree_id=other_tree)]
        fixture.compares[(parent_sha, other_sha)] = {"behind_by": 0}
        fixture.jobs[104] = FULL_BRANCH_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False and len(fixture.requests) == 1, f"other tree: {tested} {notice} reqs={len(fixture.requests)}")

        # 4. Green run whose emulator-smoke part was skipped (or build/apk/changes skipped/missing/failed, or any job failed) -> false.
        for bad_name, bad_jobs in (
            ("skipped smoke part", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("apk", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "skipped"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("missing smoke part", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("apk", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
            )),
            ("skipped build", make_jobs(
                ("changes", "success"),
                ("build", "skipped"),
                ("apk", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("skipped apk", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("apk", "skipped"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("missing apk", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("failed apk", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("apk", "failure"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("skipped changes", make_jobs(
                ("changes", "skipped"),
                ("build", "success"),
                ("apk", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("failed optional job", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("apk", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
                ("frame-timing (baselined)", "failure"),
            )),
        ):
            fixture.reset()
            fixture.runs = [make_run(105, event="push", branch="loop/feat", head_sha=feat_sha, tree_id=feat_tree)]
            fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
            fixture.jobs[105] = bad_jobs
            tested, notice = eval_repo(repo_dir, fixture.base_url)
            expect(tested is False, f"{bad_name} returned True: {notice}")

        # 5. A run on main -> false.
        fixture.reset()
        fixture.runs = [make_run(106, event="push", branch="main", head_sha=feat_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
        fixture.jobs[106] = FULL_BRANCH_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False and len(fixture.requests) == 1, f"run on main: {tested} {notice}")

        # 6. A pull_request run -> false.
        fixture.reset()
        fixture.runs = [make_run(107, event="pull_request", branch="fork-branch", head_sha=feat_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
        fixture.jobs[107] = FULL_BRANCH_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False and len(fixture.requests) == 1, f"pull_request run: {tested} {notice}")

        # Only the 100 newest runs are checked: run #101 in the list does not count.
        fixture.reset()
        filler = [make_run(2000 + i, head_sha=other_sha, tree_id=other_tree) for i in range(100)]
        fixture.runs = filler + [make_run(108, head_sha=feat_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
        fixture.jobs[108] = FULL_BRANCH_JOBS
        tested, _ = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False, "run beyond 100th entry should not be reused")

        # 7. HTTP 500 (on runs, compare, and jobs) -> false, exit 0, reason in notice.
        for bad_prefix in ("/repos/o/r/actions/workflows/", "/repos/o/r/compare/", "/repos/o/r/actions/runs/"):
            fixture.reset()
            fixture.runs = [make_run(109, head_sha=feat_sha, tree_id=feat_tree)]
            fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
            fixture.jobs[109] = FULL_BRANCH_JOBS
            fixture.http_500_prefixes = (bad_prefix,)
            tested, notice = eval_repo(repo_dir, fixture.base_url)
            expect(tested is False and "500" in notice and SECRET_TOKEN not in notice,
                   f"HTTP 500 on {bad_prefix}: {tested} {notice}")

        # 8. Socket timeout -> false, reason in notice.
        for bad_prefix in ("/repos/o/r/actions/workflows/", "/repos/o/r/compare/", "/repos/o/r/actions/runs/"):
            fixture.reset()
            fixture.runs = [make_run(110, head_sha=feat_sha, tree_id=feat_tree)]
            fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
            fixture.jobs[110] = FULL_BRANCH_JOBS
            fixture.timeout_prefixes = (bad_prefix,)
            tested, notice = eval_repo(repo_dir, fixture.base_url, timeout=0.05)
            expect(tested is False and notice.startswith("::notice::") and SECRET_TOKEN not in notice,
                   f"timeout on {bad_prefix}: {tested} {notice}")

        # 9. Broken JSON & missing fields -> false, reason in notice.
        for bad_prefix in ("/repos/o/r/actions/workflows/", "/repos/o/r/compare/", "/repos/o/r/actions/runs/"):
            fixture.reset()
            fixture.runs = [make_run(111, head_sha=feat_sha, tree_id=feat_tree)]
            fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
            fixture.jobs[111] = FULL_BRANCH_JOBS
            fixture.bad_json_prefixes = (bad_prefix,)
            tested, notice = eval_repo(repo_dir, fixture.base_url)
            expect(tested is False and "invalid JSON" in notice, f"broken JSON on {bad_prefix}: {tested} {notice}")

        fixture.reset()
        fixture.runs = [{"id": 112, "event": "push", "head_branch": "b", "status": "completed", "conclusion": "success",
                         "head_sha": feat_sha, "head_commit": {}, "head_repository": {"full_name": "o/r"}}]
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False and "missing or invalid SHA" in notice, f"missing tree_id: {tested} {notice}")

        fixture.reset()
        fixture.runs = [make_run(113, head_sha=feat_sha, tree_id=feat_tree)]
        fixture.compares[(parent_sha, feat_sha)] = {}
        tested, notice = eval_repo(repo_dir, fixture.base_url)
        expect(tested is False and "behind_by" in notice, f"missing behind_by: {tested} {notice}")

        # A run that does not say which repository it is from, or how many jobs it had -> false.
        good = make_run(114, head_sha=feat_sha, tree_id=feat_tree)
        for what, run, jobs in (
            ("head_repository", {k: v for k, v in good.items() if k != "head_repository"}, FULL_BRANCH_JOBS),
            ("total_count", good, {"jobs": FULL_BRANCH_JOBS["jobs"]}),
            ("valid total_count", good, {"total_count": -1, "jobs": FULL_BRANCH_JOBS["jobs"]}),
        ):
            fixture.reset()
            fixture.runs = [run]
            fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
            fixture.jobs[114] = jobs
            tested, notice = eval_repo(repo_dir, fixture.base_url)
            expect(tested is False, f"missing {what}: {tested} {notice}")

        # 10. Nightly schedule cases:
        # 10a. Full green same tree (schedule or workflow_dispatch on main) -> true.
        for nightly_ev in ("schedule", "workflow_dispatch"):
            fixture.reset()
            fixture.runs = [make_run(201, event=nightly_ev, branch="main", head_sha=main_sha, tree_id=feat_tree)]
            fixture.jobs[201] = FULL_NIGHTLY_JOBS
            tested, notice = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
            expect(tested is True and "201" in notice, f"nightly {nightly_ev} full green: {tested} {notice}")

        # 10b. Green run, but skipped jobs (e.g. skipped nightly run or skipped frame-timing) -> false.
        skipped_nightly = make_jobs(
            ("changes", "success"),
            ("build", "skipped"),
            ("frame-timing (baselined)", "skipped"),
            ("frame-timing (reported)", "skipped"),
        )
        fixture.reset()
        fixture.runs = [make_run(202, event="schedule", branch="main", head_sha=main_sha, tree_id=feat_tree)]
        fixture.jobs[202] = skipped_nightly
        tested, notice = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
        expect(tested is False, f"nightly green with skipped jobs: {tested} {notice}")

        # One frame-timing part skipped -> false; push event on main -> false.
        one_ft_skipped = make_jobs(
            ("changes", "success"),
            ("build", "success"),
            ("frame-timing (baselined)", "success"),
            ("frame-timing (reported)", "skipped"),
        )
        fixture.reset()
        fixture.runs = [make_run(203, event="schedule", branch="main", head_sha=main_sha, tree_id=feat_tree)]
        fixture.jobs[203] = one_ft_skipped
        tested, _ = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
        expect(tested is False, "nightly with one frame-timing part skipped should be False")

        # Any one job skipped or missing -> false.
        for i, job in enumerate(FULL_NIGHTLY_JOBS["jobs"]):
            others = FULL_NIGHTLY_JOBS["jobs"][:i] + FULL_NIGHTLY_JOBS["jobs"][i + 1:]
            for what, jobs in (("skipped", others + [{**job, "conclusion": "skipped"}]), ("missing", others)):
                fixture.jobs[203] = {"total_count": len(jobs), "jobs": jobs}
                tested, _ = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
                expect(tested is False, f"nightly with {job['name']} {what} should be False")

        # Main push guard self-check: a broken copy of already-tested.py without "apk" in required_jobs
        # would wrongly accept a run with missing or skipped apk.
        broken_script = SCRIPT.read_text(encoding="utf-8").replace('"apk", ', "")
        assert broken_script != SCRIPT.read_text(encoding="utf-8"), "self-check could not mutate required_jobs"
        broken_ns = {"__file__": str(SCRIPT), "__name__": "already_tested_broken"}
        exec(compile(broken_script, str(SCRIPT), "exec"), broken_ns)
        for bad_name, bad_jobs in (
            ("missing apk", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
            ("skipped apk", make_jobs(
                ("changes", "success"),
                ("build", "success"),
                ("apk", "skipped"),
                ("emulator-smoke (smoke-offline)", "success"),
                ("emulator-smoke (search-place)", "success"),
                ("emulator-smoke (sign-in-pois)", "success"),
            )),
        ):
            fixture.reset()
            fixture.runs = [make_run(115, event="push", branch="loop/feat", head_sha=feat_sha, tree_id=feat_tree)]
            fixture.compares[(parent_sha, feat_sha)] = {"behind_by": 0}
            fixture.jobs[115] = bad_jobs
            broken_tested, _ = broken_ns["evaluate"](
                {
                    "GITHUB_EVENT_NAME": "push",
                    "GITHUB_REF": "refs/heads/main",
                    "GITHUB_REPOSITORY": "o/r",
                    "GITHUB_TOKEN": SECRET_TOKEN,
                },
                api_base=fixture.base_url,
                cwd=repo_dir,
                workflow_path=WORKFLOW,
                timeout=2.0,
            )
            expect(broken_tested is True, f"broken already-tested guard unexpectedly rejected {bad_name}")

        # An earlier full nightly run behind a skipped nightly run still reuses the full run.
        fixture.reset()
        fixture.runs = [
            make_run(204, event="schedule", branch="main", head_sha=main_sha, tree_id=feat_tree),
            make_run(200, event="schedule", branch="main", head_sha=main_sha, tree_id=feat_tree),
        ]
        fixture.jobs[204] = skipped_nightly
        fixture.jobs[200] = FULL_NIGHTLY_JOBS
        tested, notice = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
        expect(tested is True and "200" in notice, f"nightly falling back to earlier full run: {tested} {notice}")

        # 10c. Older tree -> false.
        fixture.reset()
        fixture.runs = [make_run(205, event="schedule", branch="main", head_sha=other_sha, tree_id=other_tree)]
        fixture.jobs[205] = FULL_NIGHTLY_JOBS
        tested, _ = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
        expect(tested is False, "nightly with older tree should be False")

        # 10d. Last night red -> false.
        fixture.reset()
        fixture.runs = [make_run(206, event="schedule", branch="main", head_sha=main_sha, tree_id=feat_tree, conclusion="failure")]
        fixture.jobs[206] = FULL_NIGHTLY_JOBS
        tested, _ = eval_repo(repo_dir, fixture.base_url, event="schedule", ref="refs/heads/main")
        expect(tested is False, "nightly when last night failed should be False")

        # 11. Manual run (workflow_dispatch), branch push, and pull_request make NO API call.
        for ev, ref in (
            ("workflow_dispatch", "refs/heads/main"),
            ("workflow_dispatch", "refs/heads/loop/feat"),
            ("push", "refs/heads/loop/feat"),
            ("pull_request", "refs/pull/10/merge"),
        ):
            fixture.reset()
            tested, notice = eval_repo(repo_dir, fixture.base_url, event=ev, ref=ref)
            expect(tested is False and fixture.requests == [] and notice.startswith("::notice::"),
                   f"{ev} {ref} made API calls or returned True: {tested} {fixture.requests} {notice}")

        # CLI end-to-end check on a manual run: exit 0, one ::notice:: line, writes tested=false to GITHUB_OUTPUT.
        out_file = Path(tmp) / "gh_output.txt"
        out_file.write_text("", encoding="utf-8")
        cli = subprocess.run(
            [sys.executable, "-I", str(SCRIPT)],
            cwd=repo_dir,
            env={
                **GIT_ENV,
                "GITHUB_EVENT_NAME": "workflow_dispatch",
                "GITHUB_REF": "refs/heads/main",
                "GITHUB_REPOSITORY": "o/r",
                "GITHUB_TOKEN": SECRET_TOKEN,
                "GITHUB_OUTPUT": str(out_file),
            },
            capture_output=True,
            text=True,
            timeout=10,
        )
        lines = cli.stdout.strip().splitlines()
        expect(
            cli.returncode == 0
            and len(lines) == 1
            and lines[0].startswith("::notice::")
            and out_file.read_text(encoding="utf-8") == "tested=false\n"
            and SECRET_TOKEN not in cli.stdout + cli.stderr,
            f"CLI manual run failed: rc={cli.returncode} out={cli.stdout!r} gh_out={out_file.read_text()!r}",
        )

    # Host-guard and redirect tests for fetch_json.
    sent_headers: list[dict[str, str]] = []

    class FakeResp:
        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

        def read(self, n=-1):
            return b'{"ok": true}'

    class FakeOpener:
        def open(self, req, timeout=0):
            sent_headers.append({k.lower(): v for k, v in req.header_items()})
            return FakeResp()

    res = already_tested.fetch_json(
        "https://api.github.com/repos/o/r/actions/runs",
        token=SECRET_TOKEN,
        opener_factory=lambda *a: FakeOpener(),
    )
    expect(res == {"ok": True} and sent_headers and sent_headers[0].get("authorization") == f"Bearer {SECRET_TOKEN}",
           f"Authorization header not sent to api.github.com: {sent_headers}")

    sent_headers.clear()
    already_tested.fetch_json(
        "https://evil.example/repos/o/r/actions/runs",
        token=SECRET_TOKEN,
        opener_factory=lambda *a: FakeOpener(),
    )
    expect("authorization" not in sent_headers[0], f"GITHUB_TOKEN leaked to non-GitHub host: {sent_headers}")

    redirect_handler = already_tested._SameApiHostRedirectHandler()
    req = already_tested.urllib.request.Request("https://api.github.com/x", headers={"Authorization": f"Bearer {SECRET_TOKEN}"})
    redirect_blocked = False
    try:
        redirect_handler.redirect_request(req, None, 302, "Found", {}, "https://evil.example/steal")
    except urllib.error.URLError:
        redirect_blocked = True
    expect(redirect_blocked, "cross-host redirect was not refused")
finally:
    fixture.shutdown()


# Workflow wiring checks for android.yml (points 3 to 5).
yml_text = WORKFLOW.read_text(encoding="utf-8")
expect(
    already_tested.read_matrix_parts(yml_text, "emulator-smoke") == ["smoke-offline", "search-place", "sign-in-pois"],
    "emulator-smoke matrix parts mismatch in android.yml",
)
expect(
    already_tested.read_matrix_parts(yml_text, "frame-timing") == ["baselined", "reported"],
    "frame-timing matrix parts mismatch in android.yml",
)

head_section, jobs_section = yml_text.split("\njobs:\n", 1)
expect(re.search(r'(?m)^  schedule:\s*\n(?:\s*#.*\n)*\s*- cron:\s*["\']30 1 \* \* \*["\']', head_section) is not None,
       "android.yml missing schedule cron '30 1 * * *'")

job_parts = re.split(r"(?m)^  ([a-z0-9-]+):\s*$", jobs_section)
job_blocks = dict(zip(job_parts[1::2], job_parts[2::2]))

# Only changes gets job-level permissions (contents: read, actions: read); no other job gets new rights.
changes_job = job_blocks.get("changes", "")
expect(
    re.search(r"(?m)^    permissions:\s*\n      contents: read\s*\n      actions: read\s*$", changes_job) is not None,
    "changes job missing job-level permissions contents: read and actions: read",
)
for jname, jbody in job_blocks.items():
    if jname != "changes":
        expect("permissions:" not in jbody and "actions: read" not in jbody, f"job {jname} has unexpected permissions")

expect("tested: ${{ steps.already.outputs.tested }}" in changes_job, "changes job missing tested output")
expect(
    "GITHUB_TOKEN: ${{ github.token }}" in changes_job and "python3 -I scripts/ci/already-tested.py" in changes_job,
    "changes job does not invoke already-tested.py with GITHUB_TOKEN via env",
)

# build and apk skip when tested == 'true', build runs already-tested-check.py and keeps cache save comments.
build_job = job_blocks.get("build", "")
expect("needs.changes.outputs.tested != 'true'" in build_job, "build job does not skip when tested == 'true'")
expect("python3 -I scripts/ci/already-tested-check.py" in build_job,
       "build job does not run scripts/ci/already-tested-check.py in release and CI tools")
expect("at night" in build_job, "build job cache comment does not mention nightly cache refresh")
apk_job = job_blocks.get("apk", "")
expect(bool(apk_job), "missing job apk")
expect("needs.changes.outputs.tested != 'true'" in apk_job, "apk job does not skip when tested == 'true'")
expect(":androidApp:assembleDirectDebug" in apk_job, "apk job does not build :androidApp:assembleDirectDebug")
expect(
    any(
        re.search(r"(?m)^\s*if:\s*failure\(\)\s*$", step)
        and "uses: actions/upload-artifact@" in step
        and re.search(r"(?m)^\s*name:\s*apk-reports\s*$", step)
        and "**/build/reports/" in step
        for step in apk_job.split("\n      - ")
    ),
    "apk job missing failure() upload-artifact step for apk-reports",
)
expect(
    re.search(r"(?m)^    timeout-minutes:\s*(\d+)\s*$", changes_job) is not None
    and int(re.search(r"(?m)^    timeout-minutes:\s*(\d+)\s*$", changes_job).group(1)) >= 10,
    "changes job timeout-minutes must be at least 10 for full-history checkout",
)

# Downstream jobs skip cleanly when apk/update-apks are skipped and update/app/regions/frames are false.
for jname in ("emulator-smoke", "synonym-blocked", "region-pack", "frame-timing", "update-apks", "update-probe"):
    jbody = job_blocks.get(jname, "")
    expect(bool(jbody), f"missing job {jname}")
    header = jbody.split("\n    steps:\n", 1)[0]
    expect(not re.search(r"\b(always|failure|cancelled)\s*\(", header), f"job {jname} condition overrides success()")
    if jname == "emulator-smoke":
        expect("apk" in header, "emulator-smoke must need apk so it skips when tested=true")
    elif jname == "update-probe":
        expect("update-apks" in header, "update-probe must need update-apks so it skips when tested=true")
    elif jname == "synonym-blocked":
        expect("needs.changes.outputs.app == 'true'" in header and "apk" in header, "synonym-blocked wiring mismatch")
    elif jname == "region-pack":
        expect("needs.changes.outputs.regions == 'true'" in header and "apk" in header, "region-pack wiring mismatch")
    elif jname == "frame-timing":
        expect("needs.changes.outputs.frames == 'true'" in header, "frame-timing wiring mismatch")
    elif jname == "update-apks":
        expect("needs.changes.outputs.update == 'true'" in header, "update-apks wiring mismatch")


# Exercise the actual bash logic of changes.steps.pick against synthetic file diffs and events.
pick_step = changes_job.split("      - id: pick\n", 1)[1]
run_match = re.search(r"(?ms)^        run: \|\n((?:          .*\n|\n)+)", pick_step)
expect(run_match is not None, "could not extract pick step run script")
if run_match:
    pick_script = "\n".join(line[10:] if len(line) >= 10 else "" for line in run_match.group(1).splitlines())

    def run_pick(
        *,
        tested: str = "false",
        event: str = "push",
        ref: str = "refs/heads/loop/x",
        pr_base: str = "",
        changed_files: list[str] = (),
        main_changed_files: list[str] = (),
    ) -> dict[str, str]:
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            fake_bin = tmp / "bin"
            fake_bin.mkdir()
            (tmp / "diff_pr").write_text("\n".join(changed_files) + ("\n" if changed_files else ""), encoding="utf-8")
            (tmp / "diff_main").write_text(
                "\n".join(main_changed_files) + ("\n" if main_changed_files else ""), encoding="utf-8"
            )
            fake_git = fake_bin / "git"
            fake_git.write_text(
                "#!/usr/bin/env bash\n"
                'case "$1" in\n'
                '  merge-base) echo "base111" ;;\n'
                '  cat-file) exit 0 ;;\n'
                '  diff) if [ "$3" = "base111" ] || [ "$3" = "prbase111" ]; then cat "$FAKE_TMP/diff_pr"; else cat "$FAKE_TMP/diff_main"; fi ;;\n'
                '  rev-parse) if [ "$2" = "origin/main" ]; then echo "mainsha"; else echo "parentsha"; fi ;;\n'
                'esac\n'
            )
            fake_git.chmod(0o755)
            out_file = tmp / "out.txt"
            out_file.write_text("", encoding="utf-8")
            env = {
                **os.environ,
                "PATH": f"{fake_bin}:{os.environ['PATH']}",
                "FAKE_TMP": str(tmp),
                "TESTED": tested,
                "EVENT": event,
                "REF": ref,
                "PR_BASE": pr_base,
                "BEFORE": "before111",
                "GITHUB_SHA": "head111",
                "GITHUB_OUTPUT": str(out_file),
            }
            done = subprocess.run(["bash", "-euo", "pipefail", "-c", pick_script], env=env, capture_output=True, text=True)
            expect(done.returncode == 0, f"pick script exited {done.returncode}: {done.stderr}")
            return dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines() if "=" in line)

    expect(
        run_pick(tested="true", event="push", ref="refs/heads/main")
        == {"update": "false", "app": "false", "regions": "false", "frames": "false", "main": ""},
        "tested=true did not turn all outputs false",
    )
    expect(
        run_pick(tested="false", event="schedule", ref="refs/heads/main")
        == {"update": "true", "app": "true", "regions": "true", "frames": "true", "main": ""},
        "schedule (not skipped) did not turn all outputs true",
    )
    main_unreused = run_pick(tested="false", event="push", ref="refs/heads/main", main_changed_files=["docs/README.md"])
    expect(
        main_unreused == {"update": "true", "app": "true", "regions": "false", "frames": "true", "main": ""},
        f"main push (not reused) changed behaviour: {main_unreused}",
    )
    for region_file in (
        "shared/src/commonMain/kotlin/to/pubky/maps/offline/regions/RegionPack.kt",
        "scripts/ci/region_search_timing.py",
    ):
        main_regions = run_pick(
            tested="false",
            event="push",
            ref="refs/heads/main",
            main_changed_files=[region_file],
        )
        expect(
            main_regions == {"update": "true", "app": "true", "regions": "true", "frames": "true", "main": ""},
            f"main push touching region_paths ({region_file}) should run region-pack: {main_regions}",
        )
    pr_res = run_pick(
        tested="false",
        event="pull_request",
        ref="refs/pull/10/merge",
        pr_base="prbase111",
        changed_files=["shared/src/commonMain/kotlin/to/pubky/maps/ui/AppIcons.kt"],
    )
    expect(
        pr_res == {"update": "false", "app": "true", "regions": "false", "frames": "false", "main": ""},
        f"fork PR non-frame change mismatch: {pr_res}",
    )

    for should_run in (
        "shared/src/commonMain/kotlin/to/pubky/maps/map/MapScreen.kt",
        "shared/src/androidMain/kotlin/to/pubky/maps/map/AndroidLastMapView.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/Theme.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/Tokens.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/MapColors.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/Motion.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/MapSheet.kt",
        "baselineprofile/src/main/kotlin/to/pubky/maps/baselineprofile/FrameTimingBenchmark.kt",
        "scripts/ci/frame-timing.sh",
        "scripts/ci/frame-timing-baseline.json",
        "scripts/ci/frame_timing.py",
        "scripts/ci/frame_timing_gps.py",
        "scripts/ci/anr-lib.sh",
        "scripts/ci/app_log.py",
        "scripts/ci/offline_fixture_server.py",
        "scripts/ci/search_fixture_server.py",
        "scripts/ci/place_fixture_server.py",
        *(f"shared/src/commonTest/fixtures/{d}/x.json" for d in ("search", "place", "panoramax", "transport", "overpass")),
        "androidApp/src/benchmarkRelease/kotlin/to/pubky/maps/android/BenchmarkHooks.kt",
        "gradle/libs.versions.toml",
        "gradle.properties",
        "build.gradle.kts",
        "shared/build.gradle.kts",
        "androidApp/build.gradle.kts",
        "androidApp/proguard-rules.pro",
        ".github/workflows/android.yml",
        ".github/actions/rust-android/action.yml",
    ):
        res = run_pick(changed_files=[should_run])
        expect(res.get("frames") == "true", f"branch change to {should_run!r} should set frames=true, got {res}")

    for should_skip in (
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/AppIcons.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/ui/ThemeExtra.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/search/SearchController.kt",
        "shared/src/commonTest/kotlin/to/pubky/maps/map/MapDrawnTest.kt",
        "shared/src/androidHostTest/kotlin/to/pubky/maps/ui/ThemeLiteralsTest.kt",
        "shared/src/commonTest/kotlin/to/pubky/maps/ui/ThemeContrastTest.kt",
        "shared/src/commonTest/fixtures/btcmap/x.json",
        "androidApp/src/main/kotlin/to/pubky/maps/android/MainActivity.kt",
        "scripts/ci/emulator-smoke.sh",
        "core/src/lib.rs",
        "docs/development.md",
    ):
        res = run_pick(changed_files=[should_skip])
        expect(res.get("frames") == "false", f"branch change to {should_skip!r} should set frames=false, got {res}")

    mixed = run_pick(changed_files=[
        "shared/src/commonTest/kotlin/to/pubky/maps/map/MapDrawnTest.kt",
        "shared/src/commonMain/kotlin/to/pubky/maps/search/SearchController.kt",
    ])
    expect(mixed.get("frames") == "false", f"test-only + non-frame file should set frames=false, got {mixed}")

if failures:
    print("already-tested-check: FAILED", *failures, sep="\n  ")
    sys.exit(1)
print("already-tested-check: ok")
