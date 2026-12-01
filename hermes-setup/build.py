"""Builds the setup package: python hermes-setup/build.py OUT.zip [ha-mcp version]"""
import hashlib
import json
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
out = Path(sys.argv[1])
ha = sys.argv[2] if len(sys.argv) > 2 else json.load(urllib.request.urlopen("https://pypi.org/pypi/ha-mcp/json", timeout=20))["info"]["version"]

files: dict[str, bytes] = {}
for src, dst in (("hermes-setup/skills", "skills"), ("hermes-plugin/home-display", "plugin/home-display"), ("server", "server")):
    for p in sorted((ROOT / src).rglob("*")):
        if p.is_file() and "__pycache__" not in p.parts and p.name != ".env" and not p.name.startswith("test_") and "data" not in p.relative_to(ROOT / src).parts[:1]:
            files[f"{dst}/{p.relative_to(ROOT / src).as_posix()}"] = p.read_bytes()
for name in ("setup.py", "START-HERE.md"):
    files[name] = (ROOT / "hermes-setup" / name).read_bytes()
# Text files with Unix line ends, whatever the build machine does.
files = {n: b.replace(b"\r\n", b"\n") for n, b in files.items()}
tag = next(l.split("=")[1] for l in (ROOT / "server" / ".env.example").read_text(encoding="utf-8").splitlines() if l.startswith("TAG="))
files["setup.py"] = files["setup.py"].replace(b"@HA_MCP_VERSION@", ha.encode()).replace(b"@TAG@", tag.encode())
files["SHA256SUMS"] = "".join(f"{hashlib.sha256(b).hexdigest()}  {n}\n" for n, b in sorted(files.items())).encode()
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for n, b in sorted(files.items()):
        i = zipfile.ZipInfo(f"hermes-home-setup/{n}", (2026, 1, 1, 0, 0, 0))
        i.external_attr, i.compress_type = 0o644 << 16, zipfile.ZIP_DEFLATED
        z.writestr(i, b)
print(f"{out} {len(files)} files, {out.stat().st_size // 1024} KB, ha-mcp {ha}")
