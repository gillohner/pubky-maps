#!/usr/bin/env python3
"""The Rust crates linked into libpubky_maps_core.so, with their licences, as an AboutLibraries
JSON document (the format of the app's generated aboutlibraries.json), so the app's open-source
licence screen lists them next to the Gradle libraries.

The crates are what `cargo tree -p pubky-maps-core -e normal,no-proc-macro --target <t>` lists for
the Android targets the app ships: the core's own features, normal dependencies only, and no
proc-macros or what only they use (they run in the compiler and are not linked). Every crate gets
its licence expression and the text of its own licence files (LICENSE*, COPYING*, NOTICE*), which
carry its copyright lines; the standard Apache-2.0 text is long and the same in every crate, so it
is stored once and shared. A crate linked in two versions is listed once per version.

Usage: rust-licences.py <out file>     (run from anywhere; needs cargo and Cargo.lock)
"""
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TARGETS = ["aarch64-linux-android", "x86_64-linux-android"]
CORE = "pubky-maps-core"
LICENCE_FILE = re.compile(r"^(LICEN[CS]E|COPYING|NOTICE|UNLICENSE)", re.I)
APACHE_KEY = "Apache-2.0"


def metadata():
    out = subprocess.run(
        ["cargo", "metadata", "--format-version", "1", "--locked"],
        cwd=ROOT, check=True, capture_output=True, text=True,
    ).stdout
    return json.loads(out)


def linked(target):
    """(name, version) of every crate linked into the core for `target`, the core itself left out."""
    out = subprocess.run(
        ["cargo", "tree", "-p", CORE, "-e", "normal,no-proc-macro", "--target", target,
         "--prefix", "none", "--locked", "--format", "{p}"],
        cwd=ROOT, check=True, capture_output=True, text=True,
    ).stdout
    crates = set()
    for line in out.splitlines():
        m = re.match(r"^(\S+) v(\S+)", line.strip())
        if m and m.group(1) != CORE:
            crates.add((m.group(1), m.group(2)))
    return crates


def normalised(text):
    return re.sub(r"\s+", " ", text).strip()


def holds_apache_terms(text):
    """Whether `text` holds the Apache-2.0 terms (the standard text or one with its own lines)."""
    t = normalised(text)
    # Some crates' copies drop the comma after "2.0" (crc).
    return re.search(r"Apache License Version 2\.0,? January 2004", t) is not None and "END OF TERMS AND CONDITIONS" in t


def is_standard_apache(text):
    """The Apache-2.0 licence text alone, naming no copyright holder (a file that appends other
    licences or notices after the terms keeps its own text)."""
    if not holds_apache_terms(text):
        return False
    tail = normalised(text).split("END OF TERMS AND CONDITIONS", 1)[1]
    tail = tail.replace("Copyright [yyyy] [name of copyright owner]", "").replace("Copyright {yyyy} {name of copyright owner}", "")
    # An exception after the terms (Apache-2.0 WITH LLVM-exception) makes the file the crate's own.
    return len(tail) < 2500 and "Copyright" not in tail and not re.search(r"exception", tail, re.I)


def choices(expression):
    """The licences `expression` lets one choose from ("MIT OR Apache-2.0", "MIT/Apache-2.0"), or
    None when it is not a plain choice (AND, parentheses)."""
    if "(" in expression or re.search(r"\bAND\b", expression):
        return None
    return [c.strip() for c in re.split(r"\s+OR\s+|/", expression) if c.strip()]


def crate_licences(expression, files, licences, shared):
    """The keys of the licences of a crate under `expression` whose licence files are `files`
    ((file name, text) pairs), adding new ones to `licences`; `shared` collects the standard
    Apache-2.0 text, kept once for every crate.

    The crate's own files (they carry its copyright lines) are one licence, named after what they
    hold: a choice that includes Apache-2.0 loses it when the Apache-2.0 text has a button of its
    own, so "MIT OR Apache-2.0" shows "MIT" and "Apache License 2.0", not "MIT OR Apache-2.0" for
    the MIT text alone. A crate without licence files gets each licence it offers, with a link to
    its SPDX page."""
    keys = []
    texts = []
    for _, text in files:
        if is_standard_apache(text):
            shared.setdefault("text", text)
            if APACHE_KEY not in keys:
                keys.append(APACHE_KEY)
        else:
            texts.append(text.strip())
    # A file of the crate's own that holds Apache-2.0's terms (with its copyright lines filled in)
    # already shows them: a second Apache-2.0 button would open the same terms again.
    if "Apache-2.0" in expression and APACHE_KEY not in keys and not any(holds_apache_terms(t) for t in texts):
        keys.append(APACHE_KEY)
    options = choices(expression)
    rest = options
    # Own files that speak of Apache-2.0 (its terms, or a notice pointing to them) keep the whole
    # expression in their name, as they hold more than the other licences.
    if options and APACHE_KEY in keys and not any("Apache License" in t for t in texts):
        rest = [c for c in options if c != "Apache-2.0"]
    name = " OR ".join(rest) if rest else expression
    if texts:
        content = "\n\n".join(texts)
        key = "rust-" + hashlib.sha256((name + "\n" + content).encode()).hexdigest()[:16]
        licences.setdefault(key, {"name": name, "url": "", "hash": key, "content": content})
        keys.insert(0, key)
    else:
        # No licence file of its own: each licence it offers (or its whole expression when that is
        # not a plain choice) links its SPDX text.
        spdx = []
        for licence in rest if options is not None else [expression]:
            first = re.findall(r"[A-Za-z0-9.+-]+", licence)
            url = f"https://spdx.org/licenses/{first[0]}.html" if first else "https://spdx.org/licenses/"
            key = "rust-spdx-" + hashlib.sha256(licence.encode()).hexdigest()[:12]
            licences.setdefault(key, {"name": licence, "url": url, "hash": key})
            spdx.append(key)
        keys = spdx + keys
    return keys


def main():
    out = Path(sys.argv[1])
    packages = {(p["name"], p["version"]): p for p in metadata()["packages"]}
    crates = {}
    for target in TARGETS:
        for key in linked(target):
            crates[key] = packages[key]

    licences = {APACHE_KEY: {"name": "Apache License 2.0", "url": "https://www.apache.org/licenses/LICENSE-2.0",
                             "spdxId": "Apache-2.0", "hash": APACHE_KEY}}
    shared = {}
    libraries = []
    for (name, version), package in sorted(crates.items()):
        expression = package.get("license") or "see the crate's licence files"
        files = [
            (f.name, f.read_text(errors="replace"))
            for f in sorted(Path(package["manifest_path"]).parent.iterdir())
            if f.is_file() and LICENCE_FILE.match(f.name)
        ]
        keys = crate_licences(expression, files, licences, shared)
        website = package.get("homepage") or package.get("repository") or f"https://crates.io/crates/{name}"
        authors = [re.sub(r"\s*<[^>]*>", "", a).strip() for a in package.get("authors") or []]
        libraries.append({
            "uniqueId": f"crates.io:{name}@{version}",
            "artifactVersion": version,
            "name": name,
            "description": (package.get("description") or "").strip(),
            "website": website,
            "scm": {"url": package.get("repository") or website},
            "developers": [{"name": a} for a in authors if a],
            "licenses": keys,
        })
    if "text" in shared:
        licences[APACHE_KEY]["content"] = shared["text"]
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({"libraries": libraries, "licenses": licences}, ensure_ascii=False, separators=(",", ":")))
    print(f"{len(libraries)} Rust crates, {len(licences)} licence texts, {out.stat().st_size} bytes -> {out}")


if __name__ == "__main__":
    main()
