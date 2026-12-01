"""App updates for the displays: finds releases on GitHub (or takes an uploaded APK) and offers them in the home network.

The display checks SHA-256, package name and signing certificate itself and refuses anything not signed like the
installed app. A hijacked server can therefore not install foreign software.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import os
import re
import time
import urllib.error
import urllib.request
from datetime import datetime
from pathlib import Path

log = logging.getLogger("updates")
REPO = os.environ.get("UPDATE_REPO") or "Elias02345/Hermes-Home"
CHECK_EVERY = 6 * 3600
RETRY_DEVICE = 6 * 3600
MAX_APK = 250 << 20
KEEP = 3


def number(version: str) -> tuple[int, ...]:
    return tuple(int(x) for x in re.findall(r"\d+", version)[:3]) or (0,)


class Updates:
    def __init__(self, data: Path, settings: dict):
        self.dir, self.settings = data / "apk", settings
        self.state_file = self.dir / "state.json"
        try:
            self.state = json.loads(self.state_file.read_text())
        except (OSError, ValueError):
            self.state = {}
        self.checked, self.error, self.server_latest = 0.0, "", self.state.get("server_latest", "")
        self.tried: dict[str, tuple[str, float]] = {}

    def current(self) -> dict | None:
        c = self.state.get("apk")
        return c if c and (self.dir / c["file"]).exists() else None

    def info(self) -> dict:
        return {"apk": self.current(), "error": self.error, "checked": int(self.checked), "server_latest": self.server_latest, "repo": REPO,
                "auto": self.settings.get("auto_update", True), "from": self.settings.get("update_from", 3), "to": self.settings.get("update_to", 5)}

    def save(self) -> None:
        self.dir.mkdir(parents=True, exist_ok=True)
        tmp = self.state_file.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.state))
        tmp.replace(self.state_file)
        keep = sorted(self.dir.glob("*.apk"), key=lambda p: p.stat().st_mtime, reverse=True)
        for old in keep[KEEP:]:
            if old.name != (self.state.get("apk") or {}).get("file"):
                old.unlink(missing_ok=True)

    def accept(self, tmp: Path, version: str, source: str) -> dict:
        """Takes a complete file into the store."""
        with tmp.open("rb") as h:
            magic = h.read(4)
            h.seek(0)
            digest = hashlib.file_digest(h, "sha256").hexdigest()
        if magic != b"PK\x03\x04":
            tmp.unlink()
            raise ValueError("not an APK")
        name = digest + ".apk"
        size = tmp.stat().st_size
        tmp.replace(self.dir / name)
        self.state["apk"] = {"file": name, "sha256": digest, "size": size, "version": version, "source": source, "at": int(time.time())}
        self.tried.clear()
        self.save()
        log.info("app %s is available for the displays (%s)", version, source)
        return self.state["apk"]

    # ---- GitHub ----

    def _get(self, url: str):
        return urllib.request.urlopen(urllib.request.Request(url, headers={"Accept": "application/vnd.github+json", "User-Agent": "hermes-home"}), timeout=60)

    def check(self) -> None:
        """Blocking; runs in a thread."""
        self.checked = time.time()
        try:
            with self._get(f"https://api.github.com/repos/{REPO}/releases/latest") as r:
                rel = json.load(r)
            self.server_latest = self.state["server_latest"] = rel["tag_name"]
            version = rel["tag_name"].lstrip("v")
            assets = {a["name"]: a for a in rel.get("assets", [])}
            apk = next((a for n, a in assets.items() if n.lower().endswith(".apk") and "debug" not in n.lower()), None)
            have = self.current()
            self.error = ""
            if not apk:
                self.error = f"release {rel['tag_name']} has no APK"
            elif not have or number(version) > number(have["version"]):
                want = None
                if "SHA256SUMS" in assets:
                    with self._get(assets["SHA256SUMS"]["browser_download_url"]) as r:
                        for line in r.read(65536).decode().splitlines():
                            m = re.match(r"([0-9a-f]{64})\s+\*?(?:\./)?(.+)$", line.strip())
                            if m and m[2] == apk["name"]:
                                want = m[1]
                if not want:
                    raise ValueError("SHA256SUMS does not list the APK")
                self.dir.mkdir(parents=True, exist_ok=True)
                tmp = self.dir / "download.part"
                h, size = hashlib.sha256(), 0
                with self._get(apk["browser_download_url"]) as r, tmp.open("wb") as out:
                    while chunk := r.read(1 << 18):
                        size += len(chunk)
                        if size > MAX_APK:
                            raise ValueError("APK too large")
                        h.update(chunk)
                        out.write(chunk)
                if h.hexdigest() != want:
                    tmp.unlink()
                    raise ValueError("checksum mismatch")
                self.accept(tmp, version, "github")
            self.save()
        except (OSError, ValueError, KeyError, urllib.error.URLError) as e:
            self.error = f"{type(e).__name__}: {e}"[:200]
            log.warning("update check: %s", self.error)

    # ---- displays ----

    def offer(self, apk: dict) -> dict:
        return {"path": f"/apk/{apk['sha256']}.apk", "sha256": apk["sha256"], "size": apk["size"], "version": apk["version"]}

    def in_window(self) -> bool:
        a, b, h = int(self.settings.get("update_from", 3)), int(self.settings.get("update_to", 5)), datetime.now().hour
        return a <= h < b if a <= b else h >= a or h < b

    def due(self, device: str, status: dict) -> dict | None:
        """The update a display should get now by itself."""
        apk = self.current()
        if not apk or not self.settings.get("auto_update", True) or not self.in_window():
            return None
        if number(status.get("app_version") or "0") >= number(apk["version"]) or status.get("busy"):
            return None
        version, at = self.tried.get(device, ("", 0.0))
        if version == apk["version"] and time.time() - at < RETRY_DEVICE:
            return None
        self.tried[device] = (apk["version"], time.time())
        return self.offer(apk)

    async def run(self) -> None:
        await asyncio.sleep(30)
        while True:
            if self.settings.get("check_updates", True):
                await asyncio.get_running_loop().run_in_executor(None, self.check)
            await asyncio.sleep(CHECK_EVERY)
