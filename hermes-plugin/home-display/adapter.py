"""WebSocket gateway adapter. Protocol: see PROTOCOL.md."""

from __future__ import annotations

import asyncio
import json
import logging
import re
import secrets
import uuid
from http import HTTPStatus

from gateway.config import Platform
from gateway.platforms._shared import extra_or_secret
from gateway.platforms.base import BasePlatformAdapter, SendResult
from gateway.platforms.event import MessageEvent, MessageType

from . import auth, commands, controls, hub, mcp_http, policy, sessions, tools, tunnel, voice
from .store import Store

logger = logging.getLogger(__name__)
AUTH_TIMEOUT = 10
CALL_TIMEOUT = 20
_SYSTEM = re.compile(r"^\s*[ℹ←-➿⤀-⯿🌀-🫿]")


def _screen(caps: dict) -> str:
    """What the agent needs to know to draw on this display."""
    s = caps.get("screen")
    try:
        w, h, dw, dh = (int(s[k]) for k in ("width", "height", "draw_width", "draw_height"))
    except (TypeError, KeyError, ValueError):
        return ""
    return f" Screen: {w}x{h} CSS pixels, {'landscape' if w > h else 'portrait'}; a full-size drawing has {dw}x{dh}."


class _Device:
    def __init__(self, ws, info: dict):
        self.ws, self.info = ws, info
        self.actions: list[str] = []
        self.caps: dict = {}
        self.greeted = False
        self.via_server = isinstance(ws, tunnel.TunnelSocket)
        self.names: dict[str, str] = {}
        self.calls: dict[str, asyncio.Future] = {}

    async def push(self, **msg) -> None:
        await self.ws.send(json.dumps(msg, ensure_ascii=False))


class HomeDisplayAdapter(BasePlatformAdapter):
    MAX_MESSAGE_LENGTH = 8000

    def __init__(self, config):
        super().__init__(config, Platform(policy.PLATFORM))
        self.host = extra_or_secret(config.extra, "host", "HOMEDISPLAY_HOST") or "127.0.0.1"
        self.port = int(extra_or_secret(config.extra, "port", "HOMEDISPLAY_PORT") or 8655)
        self.mcp_port = int(extra_or_secret(config.extra, "mcp_port", "HOMEDISPLAY_MCP_PORT") or 8656)
        self.voice_url = extra_or_secret(config.extra, "voice_url", "HOMEDISPLAY_VOICE_URL") or ""
        self.voice_secret = extra_or_secret(config.extra, "voice_secret", "HOMEDISPLAY_VOICE_SECRET") or ""
        self._hub = hub.HubLink(self) if self.voice_url and self.voice_secret else None
        self._server = None
        self._mcp = None
        self._loop = None
        self._devices: dict[str, _Device] = {}
        self._store: Store | None = None
        # device id -> open approval message; survives a reconnect of the device
        self._approvals: dict[str, dict] = {}
        # chat id -> commands that run when the spoken answer is complete
        self._after: dict[str, list[str]] = {}
        # chats whose next status line is the result of such a command and is read aloud
        self._aloud: dict[str, float] = {}
        self._patched = False
        # what the sliders and buttons of the open drawings may do
        self.controls = controls.Controls(self)
        self._touches: set[asyncio.Task] = set()

    @property
    def authorization_is_upstream(self) -> bool:
        """Every connection is authenticated with a paired device key before any message is accepted;
        what a speaker may do is enforced per tool call in policy.py."""
        return True

    # ---- lifecycle ----

    async def connect(self, *, is_reconnect: bool = False) -> bool:
        from websockets.asyncio.server import serve
        self._loop = asyncio.get_running_loop()
        self._store = Store.open()
        if self.host != "off":
            self._server = await serve(self._client, self.host, self.port, process_request=self._health, max_size=4 << 20)
        tools.set_adapter(self)
        if self.mcp_port and self._mcp is None:
            try:
                self._mcp = mcp_http.start("127.0.0.1", self.mcp_port)
            except OSError as e:
                logger.warning("home_display MCP not started: %s", e)
        self._set_home()
        if self._hub:
            self._hub.start()
        self._mark_connected()
        logger.info("home_display listening on %s:%s", self.host, self.port)
        self._quick_streaming()
        return True

    def _quick_streaming(self) -> None:
        """Speech wants every few words, chats want calm edits. The interval belongs to the whole profile, so only
        this platform's copy is changed. Without it answers just arrive in larger pieces."""
        runner = getattr(self, "gateway_runner", None)
        build = getattr(runner, "_build_stream_consumer_config", None)
        if build is None or self._patched or getattr(build, "_home_display", False):
            return

        def quick(*a, **k):
            out = build(*a, **k)
            try:
                source = k.get("source") or next((x for x in a if hasattr(x, "platform") and hasattr(x, "chat_id")), None)
                if source is not None and source.platform.value == policy.PLATFORM:
                    cfg = out[0] if isinstance(out, tuple) else out
                    cfg.edit_interval, cfg.buffer_threshold, cfg.cursor = 0.15, 1, ""
            except (AttributeError, TypeError):
                pass
            return out
        quick._home_display = True
        runner._build_stream_consumer_config = quick
        self._patched = True

    def _set_home(self) -> None:
        """Reminders need a default device; without one Hermes would read a setup notice aloud."""
        if getattr(self.config, "home_channel", None):
            return
        first = next((d for d in self._store.devices() if not d["revoked"]), None)
        if first:
            from gateway.config import HomeChannel
            self.config.home_channel = HomeChannel(self.platform, f"{first['id']}:home", first["name"] or first["id"])

    async def disconnect(self) -> None:
        tools.set_adapter(None)
        if self._hub:
            await self._hub.stop()
        if self._mcp:
            self._mcp.shutdown()
            self._mcp.server_close()
            self._mcp = None
        if self._server:
            self._server.close()
            await self._server.wait_closed()
            self._server = None
        self._mark_disconnected()

    @staticmethod
    def _health(connection, request):
        return connection.respond(HTTPStatus.OK, "ok\n") if request.path == "/health" else None

    async def get_chat_info(self, chat_id):
        dev = self._devices.get(chat_id.split(":")[0])
        return {"name": dev.info["name"] if dev else chat_id, "type": "dm"}

    # ---- device connection ----

    async def _client(self, ws) -> None:
        from websockets.exceptions import ConnectionClosed
        dev = None
        try:
            info = await self._authenticate(ws)
            if not info:
                return
            dev = _Device(ws, info)
            old = self._devices.get(info["id"])
            self._devices[info["id"]] = dev
            if old:
                await old.ws.close(4001, "replaced")
            await dev.push(type="welcome", device=info["id"], name=info["name"], room=info["room"])
            if info["id"] in self._approvals:
                await dev.push(**self._approvals[info["id"]])
            async for raw in ws:
                if not self._store.device(info["id"]):  # revoked while connected
                    await ws.close(4003, "revoked")
                    return
                try:
                    await self._on_message(dev, json.loads(raw))
                except (ValueError, KeyError, TypeError, AttributeError) as e:
                    await dev.push(type="error", error=f"bad message: {e}")
        except (ConnectionClosed, tunnel.Closed, asyncio.TimeoutError):
            pass
        finally:
            if dev:
                for f in dev.calls.values():
                    if not f.done():
                        f.set_result({"error": "device disconnected"})
                if self._devices.get(dev.info["id"]) is dev:
                    del self._devices[dev.info["id"]]
                    self.controls.closed(dev.info["id"])  # no drawing is left to watch for

    async def _authenticate(self, ws) -> dict | None:
        nonce = secrets.token_urlsafe(32)
        await ws.send(json.dumps({"type": "challenge", "nonce": nonce, "v": 1}))
        raw = await asyncio.wait_for(ws.recv(), AUTH_TIMEOUT)

        async def deny(reason: str):
            await ws.send(json.dumps({"type": "denied", "reason": reason}))
            await ws.close(4003, reason)

        try:
            msg = json.loads(raw)
            if msg.get("type") == "pair":
                key = str(msg.get("key", ""))
                if not auth.verify(key, nonce, str(msg.get("sig", ""))):
                    return await deny("bad signature")
                if not self._store.redeem(str(msg.get("code", ""))):
                    return await deny("bad code")
                did = auth.device_id(key)
                self._store.add_device(did, str(msg.get("name", ""))[:60], str(msg.get("room", ""))[:60], key)
                self._set_home()
                return self._store.device(did)
            known = self._store.device(str(msg.get("device", "")))
            if not known or not auth.verify(known["public_key"], nonce, str(msg.get("sig", ""))):
                return await deny("unknown device or bad signature")
            return known
        except (ValueError, AttributeError):
            return await deny("bad message")

    async def _on_message(self, dev: _Device, msg: dict) -> None:
        kind = msg["type"]
        if kind == "hello":
            dev.actions = [str(a) for a in msg.get("actions", [])][:200]
            dev.caps = msg["caps"] if isinstance(msg.get("caps"), dict) and len(json.dumps(msg["caps"])) < 4000 else {}
            for p in (msg.get("people") or [])[:20]:
                self._store.seen(f"p-{str(p['id'])[:40]}", str(p.get("name") or p["id"])[:60])
            if not dev.greeted:
                dev.greeted = True
                await self._voice(dev)
        elif kind == "ticket":
            await self._voice(dev)
        elif kind == "utterance":
            # Speech is never a gateway command: "slash restart" must not restart anything.
            await self._turn(dev, msg, str(msg["text"]).strip().lstrip("/").strip())
        elif kind == "stop":
            await self._turn(dev, msg, "/stop", control=True)
        elif kind == "approval":
            # Answered by touch on the paired device (with fingerprint or PIN if it has one), never by voice.
            open_ = self._approvals.pop(dev.info["id"], None)
            if open_:
                await self._control(dev, open_["chat"], "/approve" if msg.get("choice") == "once" else "/deny")
        elif kind == "control":
            t = asyncio.create_task(self._control_touched(dev, msg))
            self._touches.add(t)
            t.add_done_callback(self._touches.discard)
        elif kind == "drawing_closed":
            self.controls.closed(dev.info["id"])
        elif kind == "result":
            f = dev.calls.pop(str(msg["id"]), None)
            if f and not f.done():
                f.set_result(msg.get("result"))

    async def _control_touched(self, dev: _Device, msg: dict) -> None:
        try:
            r = await self.controls.set(dev, str(msg.get("name"))[:40], msg.get("value"))
        except Exception as e:
            logger.warning("home_display control: %s", e)
            r = {"error": "failed"}
        try:
            await dev.push(type="control_result", id=msg.get("id"), result=r)
        except Exception:
            pass

    async def touched(self, dev: _Device, text: str) -> None:
        """A button of a drawing that asks the agent something. Nobody knows whose finger it was."""
        await self._turn(dev, {"text": text, "speaker": {}}, text.lstrip("/").strip())

    async def _voice(self, dev: _Device) -> None:
        """Tells the device where its voice server is. Without one the device does everything itself."""
        if not self.voice_url or not self.voice_secret or (self._hub and self._hub.voice is False):
            return
        known = self._store.device(dev.info["id"])
        if known:
            try:
                await dev.push(type="voice", url="" if dev.via_server else self.voice_url, ticket=voice.ticket(self.voice_secret, known["public_key"]))
            except ValueError as e:
                logger.warning("home_display voice server: %s", e)

    async def _turn(self, dev: _Device, msg: dict, text: str, control: bool = False) -> None:
        if not text:
            return
        sp = msg.get("speaker") or {}
        level = sp.get("level") if sp.get("level") in ("sure", "likely") and sp.get("id") else "unknown"
        # Only a certain voice gets a personal identity; everything else runs with guest rights.
        sure = level == "sure"
        user = f"p-{str(sp['id'])[:40]}" if sure else policy.GUEST
        name = str(sp.get("name") or sp["id"])[:60] if sure else "Guest"
        dev.names[user] = name
        person = None
        if sure:
            self._store.seen(user, name)
            person = self._store.person(user)
        link = (person or {}).get("link") or ""
        source = self.build_source(chat_id=f"{dev.info['id']}:{user}{sessions.LINKED if link else ''}", chat_name=dev.info["name"] or dev.info["id"],
                                   chat_type="dm", user_id=user, user_name=name)
        if link and not control:
            await sessions.follow(self, source, link)
        who = str(sp.get("name") or "")[:60]
        score = f", {float(sp['score']):.2f}" if isinstance(sp.get("score"), (int, float)) and sp["score"] > 0 else ""
        if sure:
            hint = (f"Speaker: {name} (recognized by voice{score}). Use what you know about {name}: their memories, "
                    f"preferences and earlier conversations. Remember new facts about them under their name, e.g. \"{name}: likes tea\", "
                    f"so they are not mixed up with other people of the house.")
        elif level == "likely":
            hint = f"Speaker: probably {who} (recognition: likely)."
        else:
            hint = "Speaker: unknown voice (a guest or not learned yet)."
        hint += f" Room: {dev.info['room'] or 'unknown'}. This message was spoken to a voice display."
        hint += _screen(dev.caps)
        if msg.get("lang"):
            hint += f" Answer in this language: {str(msg['lang'])[:5]}."
        if link:
            hint += " This is the same conversation as their chat; earlier messages may have been typed there."
        if level == "likely":
            hint += f" Probably {str(sp.get('name'))[:60]}; ask for confirmation before anything personal."
        event = MessageEvent(
            text=text, message_type=MessageType.COMMAND if control else MessageType.TEXT, source=source,
            message_id=str(msg.get("id") or uuid.uuid4()), user_id=user, user_name=name,
            channel_prompt=hint, allow_gateway_control=control)
        await self.handle_message(event)

    async def _recover(self, chat_id: str) -> None:
        """Hermes was killed in the middle of a turn and waits for /discard. Nobody can type that on a wall
        display, so drop the dead turn. Hermes then answers the question that is waiting; nothing is re-run."""
        dev = self._devices.get(chat_id.split(":")[0])
        if not dev:
            return
        logger.info("home_display: discarding the interrupted turn of %s", chat_id)
        await self._control(dev, chat_id, "/discard")

    def may_command(self, user: str) -> bool:
        """Voice commands for Hermes: people linked to their chat (they can do it there anyway) or allowed in the web UI."""
        p = self._store.person(user) if user and user != policy.GUEST else None
        return bool(p) and bool(p["admin"] if p["admin"] is not None else p["link"])

    def after_turn(self, chat_id: str, command: str) -> None:
        self._after.setdefault(chat_id, []).append(command)

    async def read_command(self, chat_id: str, handler: str, args: str) -> str:
        f = getattr(self.gateway_runner, handler, None)
        if f is None:
            return "not available in this Hermes version"
        dev = self._devices.get(chat_id.split(":")[0])
        user = chat_id.split(":", 1)[1].removesuffix(sessions.LINKED)
        source = self.build_source(chat_id=chat_id, chat_name=dev.info["name"] if dev else chat_id, chat_type="dm", user_id=user, user_name=user)
        out = await f(MessageEvent(text=f"/x {args}".strip(), message_type=MessageType.COMMAND, source=source,
                                   message_id=str(uuid.uuid4()), user_id=user, allow_gateway_control=True))
        return str(getattr(out, "text", out) or "")

    async def _run_after(self, chat_id: str) -> None:
        """The turn has ended a moment ago; Hermes then takes commands again."""
        for command in self._after.pop(chat_id, []):
            await asyncio.sleep(0.6)
            dev = self._devices.get(chat_id.split(":")[0])
            if not dev:
                return
            logger.info("home_display: voice command %s", command.split()[0])
            self._aloud[chat_id] = asyncio.get_running_loop().time() + 60
            await self._control(dev, chat_id, command)

    async def _control(self, dev: _Device, chat_id: str, command: str) -> None:
        user = chat_id.split(":", 1)[1].removesuffix(sessions.LINKED)
        source = self.build_source(chat_id=chat_id, chat_name=dev.info["name"] or dev.info["id"], chat_type="dm",
                                   user_id=user, user_name=dev.names.get(user, user))
        await self.handle_message(MessageEvent(text=command, message_type=MessageType.COMMAND, source=source,
                                               message_id=str(uuid.uuid4()), user_id=user, allow_gateway_control=True))

    async def _send_exec_approval_prompt(self, prompt) -> SendResult:
        dev = self._devices.get(prompt.chat_id.split(":")[0])
        if not dev:
            return SendResult(success=False, error="device not connected")
        msg = {"type": "approval", "id": str(prompt.request_id or uuid.uuid4()), "text": prompt.description or "",
               "command": prompt.command[:2000]}
        self._approvals[dev.info["id"]] = {"chat": prompt.chat_id, **msg}
        return await self._push(prompt.chat_id, **msg)

    # ---- answers ----

    async def _push(self, chat_id: str, **msg) -> SendResult:
        dev = self._devices.get(chat_id.split(":")[0])
        if not dev:
            return SendResult(success=False, error="device not connected")
        try:
            await dev.push(chat=chat_id, **msg)
        except Exception as e:
            return SendResult(success=False, error=str(e))
        return SendResult(success=True, message_id=str(msg.get("id") or uuid.uuid4()))

    def supports_draft_streaming(self, chat_type=None, metadata=None, chat_id=None) -> bool:
        return True

    async def send_draft(self, chat_id, draft_id, content, metadata=None):
        # The typing cursor is meant for chats.
        return await self._push(chat_id, type="delta", turn=str(draft_id), text=content.removesuffix(" ▉"))

    async def send(self, chat_id, content, reply_to=None, metadata=None):
        # Gateway status lines start with a symbol; they are logged on the device, never read aloud.
        kind = "notice" if _SYSTEM.match(content or "") or "/discard" in (content or "") else "final"
        if self._aloud.pop(chat_id, 0) > asyncio.get_running_loop().time():
            text = commands.speakable(content)
            if text:
                return await self._push(chat_id, type="final", id=str(uuid.uuid4()), text=text, reply_to=reply_to)
        if kind == "notice" and "/discard" in content:
            asyncio.get_running_loop().create_task(self._recover(chat_id))
        return await self._push(chat_id, type=kind, id=str(uuid.uuid4()), text=content, reply_to=reply_to)

    async def on_processing_start(self, event) -> None:
        await self._push(event.source.chat_id, type="state", state="thinking")

    async def on_processing_complete(self, event, outcome) -> None:
        self._approvals.pop(event.source.chat_id.split(":")[0], None)
        await self._push(event.source.chat_id, type="state", state="idle", outcome=outcome.value)
        if self._after.get(event.source.chat_id):
            asyncio.get_running_loop().create_task(self._run_after(event.source.chat_id))

    def step(self, chat_id: str, text: str) -> None:
        """Called from tool threads; only decoration, so failures do not matter."""
        dev = self._devices.get(chat_id.split(":")[0])
        if dev and self._loop:
            asyncio.run_coroutine_threadsafe(self._push(chat_id, type="step", text=text), self._loop)

    # ---- tools ----

    def connected(self) -> list[dict]:
        return [{"id": d.info["id"], "name": d.info["name"], "room": d.info["room"],
                 "actions": [x for x in d.actions if not x.startswith(hub.PEOPLE_ONLY)], "screen": d.caps.get("screen")}
                for d in list(self._devices.values())]

    async def rename(self, device_id: str, name: str, room: str) -> dict:
        if not self._store.update(device_id, name, room):
            return {"error": "no such device"}
        dev = self._devices.get(device_id)
        if dev:
            dev.info.update(name=name, room=room)
            await dev.push(type="renamed", name=name, room=room)
        return {"ok": True}

    async def revoke(self, device_id: str) -> dict:
        ok = self._store.revoke(device_id)
        dev = self._devices.get(device_id)
        if dev:
            await dev.ws.close(4003, "revoked")
        return {"ok": True} if ok else {"error": "no such device"}

    def call_device(self, target: str, action: str, args: dict) -> dict:
        """Blocking; called from tool worker threads, never from the gateway loop."""
        if action.startswith(hub.PEOPLE_ONLY):
            return {"error": "Settings and updates are for people, not for the agent."}
        return asyncio.run_coroutine_threadsafe(self.call_async(target, action, args), self._loop).result(CALL_TIMEOUT + 5)

    async def call_async(self, target: str, action: str, args: dict) -> dict:
        dev = self._devices.get(target) or next(
            (d for d in list(self._devices.values()) if d.info["room"] and d.info["room"].lower() == target.lower()), None)
        if not dev:
            return {"error": f"no connected device '{target}'"}
        if action not in dev.actions:
            return {"error": f"unknown action '{action}'", "actions": dev.actions}
        if action == "screen_draw":
            try:
                self.controls.declare(dev.info["id"], args := dict(args))
            except ValueError as e:
                return {"error": str(e)}
        elif action == "screen_clear":
            self.controls.closed(dev.info["id"])

        cid = uuid.uuid4().hex
        fut = dev.calls[cid] = asyncio.get_running_loop().create_future()
        try:
            await dev.push(type="call", id=cid, action=action, args=args)
            r = await asyncio.wait_for(fut, CALL_TIMEOUT)
            if action == "screen_draw":
                self.controls.start(dev.info["id"])
            return r
        except asyncio.TimeoutError:
            return {"error": "device did not answer in time"}
        except Exception as e:
            return {"error": f"device connection failed: {e}"}
        finally:
            dev.calls.pop(cid, None)
