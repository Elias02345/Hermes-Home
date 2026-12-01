"""Home Assistant: one WebSocket with a token of its own. Sends every display and its state, takes commands.

The token opens only what is listed here: no settings, no updates, no pairing, no screen contents, no notifications.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import secrets
import time
from pathlib import Path

from aiohttp import WSMsgType, web

import access

log = logging.getLogger("homeassistant")
ACTIONS = frozenset({"announce", "volume_set", "brightness_set", "screen_show", "screen_draw", "screen_clear", "screen_off", "home", "media_play", "media_pause",
                     "media_next", "media_previous", "media_seek", "media_search", "media_browse", "media_play_id", "play_url", "play_stop", "timer_set", "timer_cancel", "dnd_set", "torch_set",
                     "bluetooth_set", "app_open", "url_open", "reboot"})
MAX_CLIENTS = 8
# What a state carries; everything else of a status stays here.
FIELDS = ("battery", "battery_temp", "plugged", "charging", "volume", "brightness", "lux", "screen", "app", "media", "torch", "dnd", "bluetooth", "phase", "ringing",
          "timers", "next_timer", "mic", "voice_server", "app_version", "uptime", "model", "android", "root")


class HomeAssistant:
    def __init__(self, data: Path, plugin, limit, version: str):
        self.file, self.plugin, self.limit, self.version = data / "secrets" / "homeassistant.json", plugin, limit, version
        self.clients: set[web.WebSocketResponse] = set()
        self.known: dict[str, dict] = {}
        self.poll = None
        try:
            self.saved = json.loads(self.file.read_text())
        except (OSError, ValueError):
            self.saved = {}

    # ---- web UI ----

    async def info(self, request):
        return web.json_response({"token": bool(self.saved.get("hash")), "created": self.saved.get("created"), "clients": len(self.clients)})

    async def manage(self, request):
        """Creates a token (the old one ends) or removes it. Shown once, stored as a hash."""
        m = await request.json()
        out = {"ok": True}
        if m.get("remove"):
            self.saved = {}
        else:
            token = "hh_" + secrets.token_urlsafe(32)
            self.saved = {"hash": hashlib.sha256(token.encode()).hexdigest(), "created": int(time.time())}
            out["token"] = token
        access.write_private(self.file, json.dumps(self.saved))
        for ws in list(self.clients):
            await ws.close(code=4003, message=b"token changed")
        log.info("web: Home Assistant access %s", "removed" if m.get("remove") else "created")
        return web.json_response(out)

    # ---- connection ----

    def _allowed(self, request) -> bool:
        token = request.headers.get("Authorization", "").removeprefix("Bearer ").strip()
        return bool(token and self.saved.get("hash")) and access.same(hashlib.sha256(token.encode()).hexdigest(), self.saved["hash"])

    async def socket(self, request):
        ip = f"ha {request.remote}"
        if self.limit.blocked(ip):
            return web.Response(status=429)
        if not self._allowed(request):
            self.limit.fail(ip)
            log.warning("a Home Assistant without a valid token was refused (%s)", request.remote)
            return web.Response(status=401)
        if request.headers.get("Upgrade", "").lower() != "websocket":
            return web.json_response({"version": self.version, "hermes": self.plugin.online()})
        if len(self.clients) >= MAX_CLIENTS:
            return web.Response(status=503)
        ws = web.WebSocketResponse(heartbeat=20, max_msg_size=1 << 20)
        await ws.prepare(request)
        self.clients.add(ws)
        log.info("Home Assistant connected")
        jobs: set[asyncio.Task] = set()
        try:
            await ws.send_str(json.dumps({"type": "hello", "version": self.version, "devices": [self._view(i) for i in self.known]}))
            async for raw in ws:
                if raw.type is not WSMsgType.TEXT:
                    continue
                try:
                    m = json.loads(raw.data)
                    if m.get("type") == "call" and len(jobs) < 32:
                        t = asyncio.create_task(self._call(ws, m))
                        jobs.add(t)
                        t.add_done_callback(jobs.discard)
                except (ValueError, AttributeError):
                    pass
        finally:
            self.clients.discard(ws)
            for t in jobs:
                t.cancel()
            log.info("Home Assistant disconnected")
        return ws

    async def _call(self, ws, m: dict) -> None:
        did, action = str(m.get("device")), str(m.get("action"))
        if action not in ACTIONS:
            r = {"error": "action not allowed"}
        elif did not in self.known:
            r = {"error": "unknown display"}
        else:
            try:
                r = await self.plugin.ask("call", device=did, action=action, args=m.get("args") or {})
            except web.HTTPException:
                r = {"error": "Hermes is not connected"}
        if not isinstance(r, dict):
            r = {"error": "no answer"}
        r.pop("jpeg", None)
        try:
            await ws.send_str(json.dumps({"type": "result", "id": m.get("id"), "result": r}))
        except (ConnectionError, RuntimeError):
            return
        if "error" not in r and self.poll:
            await asyncio.sleep(0.4)
            await self.poll(did)

    # ---- states ----

    def _view(self, did: str) -> dict:
        d = self.known[did]
        s = self.plugin.status.get(did) or {}
        return {"id": did, "name": d.get("name") or "", "room": d.get("room") or "", "online": bool(d.get("online")) and self.plugin.online() and bool(s),
                "screen": (d.get("caps") or {}).get("screen"), "state": {k: s[k] for k in FIELDS if k in s}}

    async def _send(self, m: dict) -> None:
        text = json.dumps(m, ensure_ascii=False)
        for ws in list(self.clients):
            try:
                await asyncio.wait_for(ws.send_str(text), 5)
            except (ConnectionError, RuntimeError, asyncio.TimeoutError):
                self.clients.discard(ws)

    async def devices(self, found: list[dict]) -> None:
        """The present list; tells Home Assistant about new, renamed, removed and lost displays."""
        new = {d["id"]: {k: d.get(k) for k in ("id", "name", "room", "online", "caps")} for d in found}
        old, self.known = self.known, new
        if not self.clients:
            return
        for did in old.keys() - new.keys():
            await self._send({"type": "removed", "id": did})
        for did, d in new.items():
            if {k: v for k, v in d.items() if k != "caps"} != {k: v for k, v in old.get(did, {}).items() if k != "caps"}:
                await self._send({"type": "device", "device": self._view(did)})

    async def changed(self, did: str) -> None:
        if self.clients and did in self.known:
            await self._send({"type": "device", "device": self._view(did)})

    async def offline(self) -> None:
        """Hermes is gone: no display can be reached."""
        for did in self.known:
            await self.changed(did)
