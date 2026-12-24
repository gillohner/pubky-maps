#!/usr/bin/env python3
"""List the methods of an APK that use registers above v255.

R8 (AGP 9.5.3) compiled a null check on a parameter in v256 as a check on another register, so the app crashed at
start (2026-12-24, PR #409, MapRoute). Usage: python3 -I dex-registers.py <apk> <dexdump> [limit, default 256]
Exit 0 = no method over the limit, 1 = at least one (printed), 2 = nothing could be read.
"""
import os, re, subprocess, sys, tempfile, zipfile

apk, dexdump = sys.argv[1], sys.argv[2]
limit = int(sys.argv[3]) if len(sys.argv) > 3 else 256
regs, seen, over = 0, 0, []
with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(apk) as z:
    for name in z.namelist():
        if not re.fullmatch(r"classes\d*\.dex", name):
            continue
        path = os.path.join(tmp, name)
        with open(path, "wb") as f:
            f.write(z.read(name))
        out = subprocess.Popen([dexdump, "-d", path], stdout=subprocess.PIPE, text=True, errors="replace")
        for line in out.stdout:
            if line.startswith("      registers     : "):
                regs = int(line.split(":")[1])
                seen += 1
            elif regs > limit and "|[" in line:
                over.append((regs, line.split("] ", 1)[1].strip()[:120]))
                regs = 0
        if out.wait() != 0:
            sys.exit(f"dexdump failed on {name}")
if not seen:
    print("no methods read")
    sys.exit(2)
for r, m in sorted(over, reverse=True):
    print(f"{r} registers: {m}")
print(f"{seen} methods, {len(over)} over {limit} registers")
sys.exit(1 if over else 0)
