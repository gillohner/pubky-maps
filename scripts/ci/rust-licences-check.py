#!/usr/bin/env python3
"""Checks how scripts/rust-licences.py names a crate's licences, on made-up licence files: a choice
with Apache-2.0 whose standard text is shared names the crate's own files after the other licences
("MIT", not "MIT OR Apache-2.0" for the MIT text alone); own files that hold or point to Apache-2.0,
an Apache-2.0 text with an exception after its terms, and expressions with AND, keep the whole
expression; a crate without licence files gets each licence it offers. CI: android.yml, build job.

Usage: rust-licences-check.py
"""
import importlib.util
import sys
from pathlib import Path

spec = importlib.util.spec_from_file_location("rust_licences", Path(__file__).resolve().parent.parent / "rust-licences.py")
rust_licences = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rust_licences)
failures = []

APACHE_TERMS = "Apache License\nVersion 2.0, January 2004\n\nTERMS AND CONDITIONS ...\n\nEND OF TERMS AND CONDITIONS\n"
STANDARD_APACHE = APACHE_TERMS + "APPENDIX: How to apply ...\n   Copyright [yyyy] [name of copyright owner]\n"
OWN_APACHE = APACHE_TERMS + "   Copyright 2017 Ferris Crab\n"
APACHE_NOTICE = "Licensed under the Apache License, Version 2.0; see http://www.apache.org/licenses/LICENSE-2.0\n"
MIT = "Copyright (c) 2020 Ferris Crab\n\nPermission is hereby granted, free of charge, ...\n"
ISC = "Copyright 2015 Ferris Crab\n\nPermission to use, copy, modify, and/or distribute ...\n"


def expect(cond, what):
    if not cond:
        failures.append(what)


def run(expression, files):
    """(names of the crate's licences in order, the licences by key, the shared Apache-2.0 text)."""
    licences = {rust_licences.APACHE_KEY: {"name": "Apache License 2.0"}}
    shared = {}
    keys = rust_licences.crate_licences(expression, files, licences, shared)
    return [licences[k]["name"] for k in keys], [licences[k] for k in keys], shared.get("text")


names, entries, shared = run("MIT OR Apache-2.0", [("LICENSE-APACHE", STANDARD_APACHE), ("LICENSE-MIT", MIT)])
expect(names == ["MIT", "Apache License 2.0"], f"MIT OR Apache-2.0 with the standard Apache text: {names}")
expect(entries[0].get("content") == MIT.strip(), "the MIT button opens the crate's MIT text")
expect(shared == STANDARD_APACHE, "the standard Apache text is shared")

names, _, _ = run("Apache-2.0 OR MIT", [("LICENSE-MIT", MIT)])
expect(names == ["MIT", "Apache License 2.0"], f"Apache-2.0 OR MIT with only an MIT file: {names}")

names, _, _ = run("Apache-2.0 OR ISC OR MIT", [("LICENSE-APACHE", STANDARD_APACHE), ("LICENSE-ISC", ISC), ("LICENSE-MIT", MIT)])
expect(names == ["ISC OR MIT", "Apache License 2.0"], f"three choices: {names}")

names, entries, _ = run("MIT OR Apache-2.0", [("LICENSE-APACHE", OWN_APACHE), ("LICENSE-MIT", MIT)])
expect(names == ["MIT OR Apache-2.0"], f"own Apache terms with a copyright line: {names}")
expect("Ferris Crab" in entries[0].get("content", "") and "END OF TERMS" in entries[0].get("content", ""), "own Apache terms are shown")

names, _, _ = run("MIT/Apache-2.0", [("LICENSE-APACHE", APACHE_NOTICE), ("LICENSE-MIT", MIT)])
expect(names == ["MIT OR Apache-2.0", "Apache License 2.0"], f"an Apache notice of its own: {names}")

names, entries, _ = run("MIT OR Apache-2.0", [])
expect(names == ["MIT", "Apache License 2.0"], f"no licence files: {names}")
expect(entries[0].get("url") == "https://spdx.org/licenses/MIT.html", f"no licence files, MIT links its SPDX page: {entries[0]}")

names, entries, _ = run("ISC OR MIT", [])
expect(names == ["ISC", "MIT"], f"a choice without licence files: {names}")
expect([e.get("url") for e in entries] == ["https://spdx.org/licenses/ISC.html", "https://spdx.org/licenses/MIT.html"], "each links its page")

names, _, _ = run("MIT AND Apache-2.0", [])
expect(names == ["MIT AND Apache-2.0", "Apache License 2.0"], f"AND without licence files keeps MIT: {names}")

LLVM = APACHE_TERMS + "\n--- LLVM Exceptions to the Apache 2.0 License ----\nAs an exception, ...\n"
names, entries, shared = run(
    "Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT",
    [("LICENSE-APACHE", STANDARD_APACHE), ("LICENSE-Apache-2.0_WITH_LLVM-exception", LLVM), ("LICENSE-MIT", MIT)],
)
expect(names == ["Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT", "Apache License 2.0"], f"LLVM exception: {names}")
expect("LLVM Exceptions" in entries[0].get("content", ""), "the LLVM exception is the crate's own text")
expect(shared == STANDARD_APACHE, "the plain Apache text is still shared")

# crc's copy of the standard text has no comma after "2.0": still the standard text, shared.
NO_COMMA = STANDARD_APACHE.replace("Version 2.0, January", "Version 2.0 January")
names, _, shared = run("MIT OR Apache-2.0", [("LICENSE-APACHE", NO_COMMA), ("LICENSE-MIT", MIT)])
expect(names == ["MIT", "Apache License 2.0"], f"the standard Apache text without its comma: {names}")
expect(shared == NO_COMMA, "the standard Apache text without its comma is shared")

names, _, _ = run("Apache-2.0", [])
expect(names == ["Apache License 2.0"], f"Apache-2.0 without files: {names}")

names, _, _ = run("MIT", [("LICENSE", MIT)])
expect(names == ["MIT"], f"one licence: {names}")

names, _, _ = run("ISC AND (Apache-2.0 OR ISC)", [("LICENSE", ISC)])
expect(names == ["ISC AND (Apache-2.0 OR ISC)", "Apache License 2.0"], f"an expression with AND: {names}")

names, _, _ = run("Unlicense OR MIT", [("UNLICENSE", "This is free and unencumbered software ...\n"), ("LICENSE-MIT", MIT)])
expect(names == ["Unlicense OR MIT"], f"a choice without Apache-2.0: {names}")

# Two crates with the same files share one licence entry; another name gets its own.
licences = {rust_licences.APACHE_KEY: {"name": "Apache License 2.0"}}
first = rust_licences.crate_licences("MIT OR Apache-2.0", [("LICENSE-MIT", MIT)], licences, {})
second = rust_licences.crate_licences("Apache-2.0 OR MIT", [("LICENSE-MIT", MIT)], licences, {})
third = rust_licences.crate_licences("MIT", [("LICENSE-MIT", MIT)], licences, {})
expect(first == second, f"same files and name share an entry: {first} {second}")
expect(len(licences) == 2, f"MIT text kept once: {sorted(licences)}")
expect(third[0] == first[0], f"MIT under 'MIT' alone has the same name and text: {third} {first}")

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("rust-licences: licence names ok")
