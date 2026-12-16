#!/usr/bin/env python3
"""Checks what `./gradlew downloadDependencies` (gradle/download-dependencies.gradle.kts) asks the
repository for and what it says when the repository refuses. CI: android.yml, build job.

The script writes a small Gradle build into a temporary folder that applies the same
download-dependencies.gradle.kts as the app's build, and serves its libraries from a repository on
127.0.0.1 (no network). Then:
1. The repository answers 429 for the first library's POM. Gradle stops asking the repository after
   that error, so the next libraries, which the repository would serve, fail too. The task must fail
   with the request and the server's answer ("Could not GET '<url>'. Received status code 429"), name
   every library under it, and say that Gradle asked the repository nothing more: Gradle's own
   message ("Could not resolve <library>") hid that cause, so CI's runs listed some 40 libraries
   that each seemed missing on their own (android.yml run 49495475727).
   Gradle must ask that request as many times as `max.tentatives` says, the property CI's GRADLE_OPTS
   sets in every workflow (which may set no other repository property Gradle does not read).
2. The repository answers 429 for a jar: the failure names that request and the answer.
3. Nothing refused: a `*TestedApks` configuration is resolved as a graph only (its POM is fetched,
   its jar is not, as the emulator tests take only the app's APK from it), a `*Classpath`
   configuration downloads its jar, and an iOS configuration is left out.

Usage: download-dependencies-check.py
"""
import http.server
import os
import re
import subprocess
import sys
import tempfile
import threading
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "gradle" / "download-dependencies.gradle.kts"
GROUP = "fixture"
TENTATIVES = 2
# The repository properties Gradle 9 reads (ErrorHandlingModuleComponentRepository): how many times
# a request is asked, and the first pause, which doubles each time. A misspelt one is ignored
# without a word, as `max.retries` was: CI asked each request 3 times over about 6 s.
READ_BY_GRADLE = {"max.tentatives", "initial.backoff"}

SETTINGS = """rootProject.name = "download-dependencies-check"
dependencyResolutionManagement {
    repositories {
        maven {
            url = uri(providers.gradleProperty("fixtureRepo").get())
            isAllowInsecureProtocol = true
        }
    }
}
"""

# Configuration names sort by name: Gradle's container is ordered so, and the task resolves them in
# that order, so aClasspath meets the 429 before bClasspath asks for its library.
BUILD = f"""for ((name, library) in listOf(
    "aClasspath" to "refused",
    "bClasspath" to "served",
    "benchmarkTestedApks" to "graph-only",
    "iosMainClasspath" to "ios",
)) {{
    configurations.create(name)
    dependencies.add(name, "{GROUP}:$library:1.0")
}}
apply(from = file("{SCRIPT.as_posix()}"))
"""


def pom(name):
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<project xmlns="http://maven.apache.org/POM/4.0.0">\n'
        "  <modelVersion>4.0.0</modelVersion>\n"
        f"  <groupId>{GROUP}</groupId><artifactId>{name}</artifactId><version>1.0</version>\n"
        "</project>\n"
    ).encode()


class Repository:
    """A Maven repository of the fixture libraries; `refuse` holds paths answered with 429."""

    def __init__(self):
        self.files = {}
        for name in ("refused", "served", "graph-only", "ios"):
            base = f"/{GROUP}/{name}/1.0/{name}-1.0"
            self.files[f"{base}.pom"] = pom(name)
            self.files[f"{base}.jar"] = b"PK\x05\x06" + bytes(18)  # an empty zip
        self.refuse = set()
        self.requests = []
        repository = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def answer(self, body_too):
                repository.requests.append(self.path)
                if self.path in repository.refuse:
                    self.send_response(429)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                body = repository.files.get(self.path)
                if body is None:
                    self.send_response(404)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                if body_too:
                    self.wfile.write(body)

            def do_GET(self):
                self.answer(True)

            def do_HEAD(self):
                self.answer(False)

            def log_message(self, *args):
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}/"

    def path(self, name, kind):
        return f"/{GROUP}/{name}/1.0/{name}-1.0.{kind}"


def gradle(build, repository):
    """Runs downloadDependencies in the fixture build; returns (ok, output)."""
    env = dict(os.environ)
    # CI's GRADLE_OPTS asks a refused request 6 times over about a minute; TENTATIVES with short
    # pauses here, and the check counts them.
    env.pop("GRADLE_OPTS", None)
    result = subprocess.run(
        [
            str(ROOT / "gradlew"),
            "--project-dir",
            str(build),
            "--no-daemon",
            "--console=plain",
            "--refresh-dependencies",
            f"-Dorg.gradle.internal.repository.max.tentatives={TENTATIVES}",
            "-Dorg.gradle.internal.repository.initial.backoff=10",
            f"-PfixtureRepo={repository.url}",
            "downloadDependencies",
        ],
        env=env,
        capture_output=True,
        text=True,
        timeout=300,
    )
    return result.returncode == 0, result.stdout + result.stderr


def check_refused(build, repository):
    problems = []
    refused_pom = repository.path("refused", "pom")
    repository.refuse = {refused_pom}
    ok, output = gradle(build, repository)
    if ok:
        return ["the task passed although the repository answered 429"], output
    url = repository.url.rstrip("/") + refused_pom
    # GET, or HEAD when the Gradle cache holds the file from another repository (this check's
    # earlier runs on another port), to compare checksums.
    # One group: the refused request once, then every library that failed on it. Gradle indents the
    # message's lines in its failure output, so indents are left out before matching.
    group = (
        rf"Could not resolve 3 libraries\.\n\n"
        rf"Could not (GET|HEAD) '{re.escape(url)}'\. Received status code 429 from server: Too Many Requests\n"
        rf"aClasspath: {GROUP}:refused:1\.0\n"
        rf"bClasspath: {GROUP}:served:1\.0\n"
        rf"benchmarkTestedApks: {GROUP}:graph-only:1\.0\n\n"
        r"After that error Gradle asked the repository nothing more in this build"
    )
    if not re.search(group, re.sub(r"(?m)^[ \t>]+", "", output)):
        problems.append(f"the failure does not name the request for {url} with its 429 once, "
                        "then the 3 libraries that failed on it, then that Gradle stopped asking")
    tries = repository.requests.count(refused_pom)
    if tries != TENTATIVES:
        problems.append(f"Gradle asked the refused request {tries} times, not max.tentatives={TENTATIVES}: "
                        "the property CI sets in GRADLE_OPTS is not the one Gradle reads")
    if repository.path("served", "pom") in repository.requests:
        problems.append("Gradle asked for bClasspath's library after the 429, so this tests nothing")
    return problems, output


def check_refused_jar(build, repository):
    """A 429 on a jar: Gradle's own exception, which names the request and the answer."""
    refused_jar = repository.path("served", "jar")
    repository.refuse = {refused_jar}
    ok, output = gradle(build, repository)
    if ok:
        return ["the task passed although the repository answered 429 for a jar"], output
    url = repository.url.rstrip("/") + refused_jar
    if not re.search(rf"Could not (GET|HEAD) '{re.escape(url)}'", output) or "Received status code 429" not in output:
        return [f"the failure does not name the request for {url} and its 429"], output
    return [], output


def check_served(build, repository):
    problems = []
    repository.refuse = set()
    repository.requests.clear()
    ok, output = gradle(build, repository)
    if not ok:
        return ["the task failed with nothing refused"], output
    asked = set(repository.requests)
    if repository.path("served", "jar") not in asked:
        problems.append("a *Classpath configuration's jar was not downloaded")
    if repository.path("graph-only", "pom") not in asked:
        problems.append("a *TestedApks configuration's graph was not resolved")
    if repository.path("graph-only", "jar") in asked:
        problems.append("a *TestedApks configuration's jar was downloaded; only its graph is used")
    if any(f"/{GROUP}/ios/" in path for path in asked):
        problems.append("an iOS configuration was resolved")
    return problems, output


def workflow_properties():
    """Gradle's repository properties the workflows set that Gradle does not read."""
    problems = []
    for workflow in sorted((ROOT / ".github" / "workflows").glob("*.yml")):
        for name in re.findall(r"-Dorg\.gradle\.internal\.repository\.([\w.]+)=", workflow.read_text()):
            if name not in READ_BY_GRADLE:
                problems.append(f"{workflow.name} sets org.gradle.internal.repository.{name}, which Gradle "
                                f"does not read (it reads {', '.join(sorted(READ_BY_GRADLE))})")
    return problems


def main():
    repository = Repository()
    with tempfile.TemporaryDirectory(prefix="download-dependencies-check-") as temp:
        build = Path(temp)
        (build / "settings.gradle.kts").write_text(SETTINGS)
        (build / "build.gradle.kts").write_text(BUILD)
        failed = False
        for check in (check_refused, check_refused_jar, check_served):
            problems, output = check(build, repository)
            if problems:
                failed = True
                print(output[-6000:], file=sys.stderr)
                for problem in problems:
                    print(f"download-dependencies-check: {check.__name__}: {problem}", file=sys.stderr)
    repository.server.shutdown()
    for problem in workflow_properties():
        failed = True
        print(f"download-dependencies-check: {problem}", file=sys.stderr)
    if failed:
        sys.exit(1)
    print("download-dependencies-check: a refused request is named with its answer and asked "
          f"max.tentatives={TENTATIVES} times; *TestedApks resolve their graph only")


if __name__ == "__main__":
    main()
