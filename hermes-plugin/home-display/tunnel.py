"""A display that reaches the plugin through the Hermes Home server looks like any other WebSocket."""

from __future__ import annotations

import asyncio

QUEUE = 256


class Closed(Exception):
    """Same meaning as a closed WebSocket."""


class TunnelSocket:
    def __init__(self, send):
        self._send = send                      # async (type, **fields)
        self._in: asyncio.Queue = asyncio.Queue(QUEUE)
        self.closed = False

    def feed(self, text: str) -> None:
        try:
            self._in.put_nowait(text)
        except asyncio.QueueFull:
            self.end()                         # a display that floods is cut off

    def end(self) -> None:
        self.closed = True
        try:
            self._in.put_nowait(None)
        except asyncio.QueueFull:
            self._in.get_nowait()
            self._in.put_nowait(None)

    async def recv(self) -> str:
        item = await self._in.get()
        if item is None:
            self.closed = True
            raise Closed
        return item

    async def send(self, text: str) -> None:
        if self.closed:
            raise Closed
        await self._send("data", d=text)

    async def close(self, code: int = 1000, reason: str = "") -> None:
        if not self.closed:
            self.end()
            try:
                await self._send("shut", code=code, reason=reason)
            except Exception:
                pass

    def __aiter__(self):
        return self

    async def __anext__(self) -> str:
        try:
            return await self.recv()
        except Closed:
            raise StopAsyncIteration from None
