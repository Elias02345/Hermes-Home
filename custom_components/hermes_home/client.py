"""Connection to the Hermes Home server: one WebSocket, reconnects forever."""

from __future__ import annotations

import asyncio
import json
import logging
from collections.abc import Callable
from itertools import count

import aiohttp

_LOGGER = logging.getLogger(__name__)


class CannotConnect(Exception):
    """The server does not answer."""


class InvalidAuth(Exception):
    """The token is wrong."""


def base_url(text: str) -> str:
    s = text.strip().rstrip("/")
    if "://" not in s:
        s = "http://" + s
    host = s.split("://", 1)[1]
    if s.startswith("http://") and ":" not in host.rsplit("]", 1)[-1]:
        s += ":8657"
    return s


async def check(session: aiohttp.ClientSession, url: str, token: str) -> dict:
    try:
        async with session.get(url + "/ha", headers={"Authorization": f"Bearer {token}"}, timeout=aiohttp.ClientTimeout(total=10)) as r:
            if r.status in (401, 403):
                raise InvalidAuth
            if r.status != 200:
                raise CannotConnect(f"HTTP {r.status}")
            return await r.json()
    except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as e:
        raise CannotConnect(str(e)) from e


class HermesHomeClient:
    def __init__(self, session: aiohttp.ClientSession, url: str, token: str) -> None:
        self._session, self._url, self._token = session, url, token
        self._ws: aiohttp.ClientWebSocketResponse | None = None
        self._ids = count(1)
        self._calls: dict[int, asyncio.Future] = {}
        self._stopped = False
        self.connected = False
        self.displays: dict[str, dict] = {}
        self.on_new: Callable[[str], None] | None = None
        self.on_removed: Callable[[str], None] | None = None
        self.on_auth_failed: Callable[[], None] | None = None
        self._listeners: dict[str, set[Callable[[], None]]] = {}

    def listen(self, device: str, update: Callable[[], None]) -> Callable[[], None]:
        self._listeners.setdefault(device, set()).add(update)
        return lambda: self._listeners.get(device, set()).discard(update)

    def _notify(self, device: str) -> None:
        for f in list(self._listeners.get(device, ())):
            f()

    async def run(self) -> None:
        wait = 1
        while not self._stopped:
            try:
                async with self._session.ws_connect(self._url + "/ha", headers={"Authorization": f"Bearer {self._token}"}, heartbeat=25, max_msg_size=4 << 20) as ws:
                    self._ws, self.connected, wait = ws, True, 1
                    async for raw in ws:
                        if raw.type is aiohttp.WSMsgType.TEXT:
                            try:
                                self._message(json.loads(raw.data))
                            except (ValueError, KeyError, TypeError):
                                _LOGGER.exception("Unexpected message")
                    if ws.close_code == 4003 and self.on_auth_failed:
                        self.on_auth_failed()
                        return
            except aiohttp.WSServerHandshakeError as e:
                if e.status == 401 and self.on_auth_failed:
                    self.on_auth_failed()
                    return
                _LOGGER.debug("Connection refused: %s", e)
            except (aiohttp.ClientError, asyncio.TimeoutError, OSError) as e:
                _LOGGER.debug("Connection lost: %s", e)
            finally:
                self._ws = None
                if self.connected:
                    self.connected = False
                    for d in list(self.displays):
                        self._notify(d)
                for f in self._calls.values():
                    if not f.done():
                        f.set_result({"error": "connection lost"})
            await asyncio.sleep(wait)
            wait = min(wait * 2, 60)

    async def stop(self) -> None:
        self._stopped = True
        if self._ws:
            await self._ws.close()

    def _message(self, m: dict) -> None:
        kind = m.get("type")
        if kind == "hello":
            for d in m["devices"]:
                self._device(d)
        elif kind == "device":
            self._device(m["device"])
        elif kind == "removed":
            self.displays.pop(m["id"], None)
            self._notify(m["id"])
            if self.on_removed:
                self.on_removed(m["id"])
        elif kind == "result":
            f = self._calls.pop(m.get("id"), None)
            if f and not f.done():
                f.set_result(m.get("result") or {})

    def _device(self, d: dict) -> None:
        old = self.displays.get(d["id"])
        # A display that is away keeps what was known about it.
        if old and not d.get("state"):
            d = {**d, "state": old["state"]}
        # The first state tells the model; without one it is not worth a device yet.
        fresh = bool(d.get("state")) and not (old and old.get("state"))
        self.displays[d["id"]] = d
        if fresh and self.on_new:
            self.on_new(d["id"])
        self._notify(d["id"])

    async def call(self, device: str, action: str, **args) -> dict:
        if not self._ws:
            return {"error": "not connected to the Hermes Home server"}
        i = next(self._ids)
        f = self._calls[i] = asyncio.get_running_loop().create_future()
        try:
            await self._ws.send_str(json.dumps({"type": "call", "id": i, "device": device, "action": action, "args": args}))
            return await asyncio.wait_for(f, 30)
        except (asyncio.TimeoutError, ConnectionError, aiohttp.ClientError):
            return {"error": "no answer"}
        finally:
            self._calls.pop(i, None)
