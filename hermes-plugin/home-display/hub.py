"""Connection to the Hermes Home server, whose web UI manages the displays.

The plugin dials out and both sides prove that they know the shared secret. What the server may ask for is decided here.
"""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import ipaddress
import json
import logging
import secrets
import socket
from urllib.parse import urlsplit

from .store import CODE_TTL

logger = logging.getLogger(__name__)
VERSION = "0.3.0"
# No screen contents, no notifications, no operating of apps: the web UI manages devices, it does not watch people.
ACTIONS = frozenset({"status", "announce", "volume_set", "brightness_set", "screen_off", "screen_clear", "home", "media_play", "media_pause", "media_next",
                     "media_previous", "play_stop", "timer_list", "timer_cancel", "dnd_set", "reboot", "settings_get", "settings_set"})


def lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 9))  # no packet is sent
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


def device_url(host: str, port: int) -> str:
    """Where displays reach this plugin, unless the user names another address (reverse proxy)."""
    return f"ws://{host if host not in ('0.0.0.0', '::', '127.0.0.1', 'localhost') else lan_ip()}:{port}"


def server_url(voice_url: str, host: str) -> str:
    """":8657" means: on this machine, on the address the plugin itself listens on."""
    if voice_url.startswith(":"):
        return f"ws://{host if host not in ('0.0.0.0', '::', '') else '127.0.0.1'}{voice_url}"
    return voice_url.rstrip("/")


async def private(url: str) -> bool:
    """Without TLS only inside the own network."""
    u = urlsplit(url)
    if u.scheme == "wss":
        return True
    try:
        found = await asyncio.get_running_loop().getaddrinfo(u.hostname, u.port or 80, type=socket.SOCK_STREAM)
    except OSError:
        return False
    shared = ipaddress.ip_network("100.64.0.0/10")  # CGNAT range, e.g. Tailscale
    ips = [ipaddress.ip_address(x[4][0].split("%")[0]) for x in found]
    return bool(ips) and all(i.is_private or i.is_loopback or i.is_link_local or (i.version == 4 and i in shared) for i in ips)


def mac(key: str, context: str, *parts: str) -> str:
    return hmac.new(key.encode(), "|".join((context, *parts)).encode(), hashlib.sha256).hexdigest()


class HubLink:
    def __init__(self, adapter):
        self.a = adapter
        self.task: asyncio.Task | None = None
        # None: unknown yet; False: connected server without speech
        self.voice: bool | None = None

    def start(self) -> None:
        self.task = asyncio.create_task(self._run())

    async def stop(self) -> None:
        if self.task:
            self.task.cancel()
            await asyncio.gather(self.task, return_exceptions=True)
            self.task = None

    async def _run(self) -> None:
        wait, told = 2, ""
        while True:
            try:
                await self._session()
                wait, told = 2, ""
            except asyncio.CancelledError:
                raise
            except Exception as e:
                # Once per reason; the server may simply be off.
                if str(e) != told:
                    told = str(e)
                    logger.warning("home_display server link: %s", e or type(e).__name__)
            await asyncio.sleep(wait)
            wait = min(60, wait * 2)

    async def _session(self) -> None:
        from websockets.asyncio.client import connect
        key, url = self.a.voice_secret, server_url(self.a.voice_url, self.a.host)
        if len(key) < 32:
            raise RuntimeError("HOMEDISPLAY_VOICE_SECRET is missing or too short")
        if not await private(url):
            raise RuntimeError("address is unencrypted outside the home network, or does not resolve")
        async with connect(url + "/plugin", max_size=1 << 20, open_timeout=8) as ws:
            nonce = json.loads(await asyncio.wait_for(ws.recv(), 10))["nonce"]
            mine = secrets.token_urlsafe(32)
            await ws.send(json.dumps({"nonce": mine, "mac": mac(key, "home-hub-plugin-v1", nonce, mine),
                                      "info": {"version": VERSION, "url": device_url(self.a.host, self.a.port)}}))
            ready = json.loads(await asyncio.wait_for(ws.recv(), 10))
            # A foreign server must not be able to give orders.
            if not hmac.compare_digest(str(ready.get("mac", "")), mac(key, "home-hub-server-v1", mine, nonce)):
                raise RuntimeError("server does not know the shared secret")
            self.voice = bool(ready.get("voice"))
            logger.info("home_display: connected to the Hermes Home server")
            jobs: set[asyncio.Task] = set()
            try:
                async for raw in ws:
                    m = json.loads(raw)
                    if m.get("type") == "ask":
                        t = asyncio.create_task(self._answer(ws, m))
                        jobs.add(t)
                        t.add_done_callback(jobs.discard)
            finally:
                self.voice = None
                for t in jobs:
                    t.cancel()

    async def _answer(self, ws, m: dict) -> None:
        try:
            result = await self.handle(str(m.get("op")), m.get("args") or {})
        except (ValueError, KeyError, TypeError, AttributeError) as e:
            result = {"error": f"bad request: {e}"}
        await ws.send(json.dumps({"type": "answer", "id": m.get("id"), "result": result}, ensure_ascii=False))

    async def handle(self, op: str, args: dict) -> dict:
        store, online = self.a._store, self.a._devices
        if op == "devices":
            return {"devices": [{**d, "online": d["id"] in online} for d in store.devices() if not d["revoked"]]}
        if op == "pair":
            return {"code": store.new_code(), "ttl": CODE_TTL, "url": str(args.get("url") or device_url(self.a.host, self.a.port))}
        did = str(args["device"])
        if op == "update":
            return await self.a.rename(did, str(args["name"])[:60], str(args["room"])[:60])
        if op == "revoke":
            return await self.a.revoke(did)
        if op == "call":
            action = str(args["action"])
            if action not in ACTIONS:
                return {"error": "action not allowed"}
            return await self.a.call_async(did, action, args.get("args") or {})
        return {"error": "unknown operation"}
