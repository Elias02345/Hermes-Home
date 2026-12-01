"""Hermes Home server: the center between displays and Hermes. One port for everything.

  /            web UI; with a WebSocket upgrade: voice connection of a display
  /display     a display talks to Hermes through this server (the plugin authenticates it end to end)
  /apk/…       app updates for the displays
  /plugin      WebSocket of the Hermes plugin (it dials out to us, so Hermes needs no extra port)
  /api/…       web UI backend
  /health
"""

from __future__ import annotations

import asyncio
import collections
import io
import json
import logging
import os
import secrets
import signal
import sys
import time
import urllib.request
import wave
from pathlib import Path
from urllib.parse import quote, urlsplit

from aiohttp import WSMsgType, web

import access
from homeassistant import HomeAssistant
from updates import MAX_APK, Updates, number
from voice import LANGUAGES, MAX_TEXT, Engine, Session, probe

VERSION = os.environ.get("APP_VERSION") or "dev"
DATA = Path(os.environ.get("DATA_DIR", "/data"))
PORT = int(os.environ.get("PORT") or 8657)
STATIC = Path(__file__).with_name("static")
MAX_DISPLAYS = 16
AUTH_TIMEOUT = 10
COOKIE = "hermes_home"
# The plugin has the same list; it decides.
ACTIONS = {"status", "announce", "volume_set", "brightness_set", "screen_off", "screen_clear", "home", "media_play", "media_pause", "media_next",
           "media_previous", "play_stop", "timer_list", "timer_cancel", "dnd_set", "reboot", "settings_get", "settings_set", "app_update"}
MAX_TUNNEL = 4 << 20
log = logging.getLogger("server")


class Events(logging.Handler):
    """The last log lines for the web UI. Nothing anyone said is ever logged."""

    def __init__(self):
        super().__init__(logging.INFO)
        self.lines: collections.deque = collections.deque(maxlen=300)

    def emit(self, r: logging.LogRecord):
        self.lines.append({"t": int(r.created), "level": r.levelname.lower(), "text": r.getMessage()[:300]})


class Plugin:
    """The connected Hermes plugin. The newest connection wins."""

    def __init__(self):
        self.ws: web.WebSocketResponse | None = None
        self.info: dict = {}
        self.calls: dict[int, asyncio.Future] = {}
        self.next = 1
        self.status: dict[str, dict] = {}
        self.lines: dict[int, web.WebSocketResponse] = {}

    def online(self) -> bool:
        return self.ws is not None and not self.ws.closed

    async def ask(self, op: str, timeout: float = 25, **args):
        if not self.online():
            raise web.HTTPServiceUnavailable(text=json.dumps({"error": "hermes offline"}), content_type="application/json")
        rid, self.next = self.next, self.next + 1
        fut = self.calls[rid] = asyncio.get_running_loop().create_future()
        try:
            await self.ws.send_str(json.dumps({"type": "ask", "id": rid, "op": op, "args": args}))
            return await asyncio.wait_for(fut, timeout)
        except (asyncio.TimeoutError, ConnectionError):
            return {"error": "no answer from Hermes"}
        finally:
            self.calls.pop(rid, None)

    async def push(self, **m) -> bool:
        if not self.online():
            return False
        try:
            await self.ws.send_str(json.dumps(m, ensure_ascii=False))
            return True
        except (ConnectionError, RuntimeError):
            return False

    async def from_plugin(self, m: dict) -> None:
        kind = m.get("type")
        if kind == "answer":
            return self.answer(m)
        line = self.lines.get(int(m.get("c", 0)))
        if line is None or line.closed:
            return
        try:
            if kind == "data":
                await line.send_str(m["d"])
            elif kind == "shut":
                await line.close(code=int(m.get("code") or 1000), message=str(m.get("reason") or "").encode()[:100])
        except (ConnectionError, RuntimeError):
            pass

    def answer(self, m: dict) -> None:
        f = self.calls.get(int(m.get("id", 0)))
        if f and not f.done():
            f.set_result(m.get("result"))


class App:
    def __init__(self, events: Events):
        self.events = events
        self.key = access.shared_secret(DATA)
        self.admin = access.Admin(DATA)
        self.limit = access.Limiter()
        self.hashing = asyncio.Semaphore(2)
        self.settings_file = DATA / "settings.json"
        try:
            self.settings = json.loads(self.settings_file.read_text())
        except (OSError, ValueError):
            self.settings = {}
        steps = self.settings.get("tts_steps", int(os.environ.get("TTS_STEPS") or 0))
        self.engine = Engine(DATA, (os.environ.get("VOICE") or "on").lower() not in ("off", "0", "false"), steps, (os.environ.get("GPU") or "auto").lower())
        self.updates = Updates(DATA, self.settings)
        self.plugin = Plugin()
        self.ha = HomeAssistant(DATA, self.plugin, self.limit, VERSION)
        self.started = time.time()
        self.viewed = 0.0
        self.displays = 0
        self.ha.poll = self.poll

    # ---- web UI ----

    @web.middleware
    async def guard(self, request: web.Request, handler):
        path = request.path
        if path.startswith("/api/"):
            if request.method != "GET":
                # A foreign page can neither set this header nor pass the origin check.
                origin = request.headers.get("Origin")
                if request.headers.get("X-Hermes-Home") != "1" or (origin and urlsplit(origin).netloc != request.host):
                    return web.json_response({"error": "forbidden"}, status=403)
            if path not in ("/api/me", "/api/login", "/api/setup") and not self.admin.valid(request.cookies.get(COOKIE, "")):
                return web.json_response({"error": "login required"}, status=401)
        try:
            r = await handler(request)
        except web.HTTPException as e:
            r = e
        except (ValueError, KeyError, TypeError, AttributeError) as e:
            r = web.json_response({"error": f"bad request: {e}"}, status=400)
        if not isinstance(r, web.WebSocketResponse):
            r.headers.update({
                "Content-Security-Policy": "default-src 'self'; img-src 'self' data:; media-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
                "X-Content-Type-Options": "nosniff", "X-Frame-Options": "DENY", "Referrer-Policy": "no-referrer",
                "Permissions-Policy": "camera=(), microphone=(), geolocation=()", "Cache-Control": "no-store" if path.startswith("/api/") else "no-cache"})
        return r

    async def root(self, request: web.Request):
        if request.headers.get("Upgrade", "").lower() == "websocket":
            return await self.display(request)
        return web.FileResponse(STATIC / "index.html")

    async def health(self, request):
        if self.engine.enabled and not self.engine.models:
            return web.Response(status=503, text=(self.engine.error or "loading") + "\n")
        return web.Response(text="ok\n")

    async def hermes_health(self, request):
        return web.Response(text="ok\n") if self.plugin.online() else web.Response(status=503, text="hermes offline\n")

    def session_cookie(self, request, response):
        https = request.headers.get("X-Forwarded-Proto", request.scheme) == "https"
        response.set_cookie(COOKIE, self.admin.login(), httponly=True, samesite="Strict", secure=https, path="/", max_age=access.ABSOLUTE)
        return response

    async def me(self, request):
        return web.json_response({"setup": not self.admin.configured(), "auth": self.admin.valid(request.cookies.get(COOKIE, "")), "version": VERSION})

    async def hashed(self, f, *a):
        async with self.hashing:
            return await asyncio.get_running_loop().run_in_executor(None, f, *a)

    async def setup(self, request):
        ip = request.remote or "?"
        if self.admin.configured():
            return web.json_response({"error": "already set up"}, status=409)
        if self.limit.blocked(ip):
            return web.json_response({"error": "too many attempts"}, status=429)
        m = await request.json()
        if not self.admin.check_code(str(m["code"])):
            self.limit.fail(ip)
            log.warning("web: wrong setup code from %s", ip)
            return web.json_response({"error": "wrong code"}, status=403)
        if len(str(m["password"])) < access.MIN_PASSWORD:
            return web.json_response({"error": "password too short"}, status=400)
        await self.hashed(self.admin.set_password, str(m["password"])[:200])
        log.info("web: password set")
        return self.session_cookie(request, web.json_response({"ok": True}))

    async def login(self, request):
        ip = request.remote or "?"
        if self.limit.blocked(ip):
            return web.json_response({"error": "too many attempts"}, status=429)
        m = await request.json()
        # Counted before the slow check, so parallel guesses do not slip through.
        self.limit.fail(ip)
        if not await self.hashed(self.admin.check_password, str(m["password"])[:200]):
            log.warning("web: wrong password from %s", ip)
            return web.json_response({"error": "wrong password"}, status=403)
        self.limit.fails = [x for x in self.limit.fails if x[1] != ip]
        log.info("web: login from %s", ip)
        return self.session_cookie(request, web.json_response({"ok": True}))

    async def logout(self, request):
        m = await request.json()
        self.admin.logout(request.cookies.get(COOKIE, ""), bool(m.get("everywhere")))
        r = web.json_response({"ok": True})
        r.del_cookie(COOKIE, path="/")
        return r

    async def password(self, request):
        ip = request.remote or "?"
        if self.limit.blocked(ip):
            return web.json_response({"error": "too many attempts"}, status=429)
        m = await request.json()
        if not await self.hashed(self.admin.check_password, str(m["old"])[:200]):
            self.limit.fail(ip)
            return web.json_response({"error": "wrong password"}, status=403)
        if len(str(m["new"])) < access.MIN_PASSWORD:
            return web.json_response({"error": "password too short"}, status=400)
        await self.hashed(self.admin.set_password, str(m["new"])[:200])
        log.info("web: password changed")
        return self.session_cookie(request, web.json_response({"ok": True}))

    async def overview(self, request):
        self.viewed = time.time()
        devices, error = [], ""
        if self.plugin.online():
            r = await self.plugin.ask("devices", 8)
            if isinstance(r, dict) and "devices" in r:
                devices = r["devices"]
            else:
                error = (r or {}).get("error", "unknown")
        for d in devices:
            d["status"] = self.plugin.status.get(d["id"]) if d.get("online") else None
            d["voice"] = self.engine.clients.get(d["id"], 0) > 0
        return web.json_response({
            "version": VERSION, "uptime": int(time.time() - self.started), "voice": await self.engine.state(), "memory": memory(), "updates": self.updates.info(),
            "hermes": {"online": self.plugin.online(), "error": error, **self.plugin.info}, "devices": devices,
            "newer_server": number(self.updates.server_latest) > number(VERSION) if number(VERSION) != (0,) else False})

    async def pair(self, request):
        m = await request.json()
        r = await self.plugin.ask("pair", 10, url=str(m.get("url") or "")[:200])
        if "code" in r:
            import segno
            link = f"hermeshome://pair?url={quote(r['url'], safe='')}&code={r['code']}"
            svg = io.BytesIO()
            segno.make(link, error="m").save(svg, kind="svg", scale=6, border=2, dark="#000", light="#fff", xmldecl=False)
            r.update(link=link, qr="data:image/svg+xml," + quote(svg.getvalue().decode()))
            log.info("web: pairing code created")
        return web.json_response(r, status=200 if "code" in r else 502)

    async def call(self, request):
        m = await request.json()
        action, did = str(m["action"]), request.match_info["id"]
        if action not in ACTIONS:
            return web.json_response({"error": "action not allowed"}, status=403)
        r = await self.plugin.ask("call", device=did, action=action, args=m.get("args") or {})
        if action not in ("status", "settings_get"):
            log.info("web: %s on %s", action, did[:8])
        if action in ("volume_set", "brightness_set", "media_play", "media_pause"):
            asyncio.create_task(self.poll(did))
        return web.json_response(r if isinstance(r, dict) else {"error": "no answer"})

    async def change(self, request):
        m = await request.json()
        return web.json_response(await self.plugin.ask("update", device=request.match_info["id"], name=str(m["name"])[:60], room=str(m["room"])[:60]))

    async def revoke(self, request):
        did = request.match_info["id"]
        r = await self.plugin.ask("revoke", device=did)
        log.info("web: revoked %s", did[:8])
        return web.json_response(r)

    async def announce(self, request):
        m = await request.json()
        text = str(m["text"]).strip()[:500]
        if not text:
            raise ValueError("empty text")
        ids = [str(x) for x in m.get("devices") or []][:MAX_DISPLAYS]
        out = await asyncio.gather(*(self.plugin.ask("call", device=i, action="announce", args={"text": text}) for i in ids))
        log.info("web: announcement on %d display(s)", len(ids))
        return web.json_response({"results": out})

    async def server_settings(self, request):
        m = await request.json()
        new = {}
        for k, v in m.items():
            if k == "tts_steps" and (v == 0 or 2 <= int(v) <= 12):
                new[k] = int(v)
            elif k in ("auto_update", "check_updates") and isinstance(v, bool):
                new[k] = v
            elif k in ("update_from", "update_to") and 0 <= int(v) <= 24:
                new[k] = int(v)
            else:
                raise ValueError(k)
        self.settings.update(new)
        access.write_private(self.settings_file, json.dumps(self.settings))
        if "tts_steps" in new:
            self.engine.set_steps(new["tts_steps"])
        return web.json_response({"ok": True})

    async def relay(self, request):
        """People, chats and links live in Hermes; the plugin checks and stores them."""
        m = await request.json() if request.method != "GET" else {}
        op = {"GET": "people", "POST": "person"}[request.method]
        r = await self.plugin.ask(op, 12, **({"person": m} if m else {}))
        if request.method == "POST":
            log.info("web: person changed")
        return web.json_response(r if isinstance(r, dict) else {"error": "no answer"})

    async def update_now(self, request):
        m = await request.json()
        if m.get("check"):
            await asyncio.get_running_loop().run_in_executor(None, self.updates.check)
            return web.json_response(self.updates.info())
        apk = self.updates.current()
        if not apk:
            return web.json_response({"error": "no app version available"}, status=409)
        r = await self.plugin.ask("call", device=str(m["device"]), action="app_update", args=self.updates.offer(apk))
        log.info("web: app update on %s", str(m["device"])[:8])
        return web.json_response(r if isinstance(r, dict) else {"error": "no answer"})

    async def upload(self, request):
        """An APK from the administrator, for own builds."""
        version = request.query.get("version", "")
        if not number(version)[0] and len(number(version)) < 2:
            raise ValueError("version")
        self.updates.dir.mkdir(parents=True, exist_ok=True)
        tmp, size = self.updates.dir / "upload.part", 0
        with tmp.open("wb") as out:
            async for chunk in request.content.iter_chunked(1 << 18):
                size += len(chunk)
                if size > MAX_APK:
                    raise ValueError("too large")
                out.write(chunk)
        apk = await asyncio.get_running_loop().run_in_executor(None, self.updates.accept, tmp, version[:20], "upload")
        return web.json_response(apk)

    async def apk(self, request):
        c = self.updates.current()
        if not c or request.match_info["sha"] != c["sha256"]:
            return web.Response(status=404)
        return web.FileResponse(self.updates.dir / c["file"], headers={"Content-Type": "application/vnd.android.package-archive"})

    async def tts(self, request):
        m = await request.json()
        models = self.engine.models
        if not models:
            return web.json_response({"error": "voice not ready"}, status=503)
        pcm = await self.engine.work(models.speak, str(m["text"])[:MAX_TEXT // 4], int(m.get("voice") or 0), 1.0, models.steps, str(m.get("lang") or "de")[:5] if str(m.get("lang") or "de")[:5] in LANGUAGES else "en")
        out = io.BytesIO()
        with wave.open(out, "wb") as w:
            w.setnchannels(1), w.setsampwidth(2), w.setframerate(models.rate), w.writeframes(pcm)
        return web.Response(body=out.getvalue(), content_type="audio/wav")

    async def log_lines(self, request):
        return web.json_response({"lines": list(self.events.lines)})

    # ---- WebSockets ----

    async def display(self, request):
        ws = web.WebSocketResponse(heartbeat=20, max_msg_size=1 << 18)
        if not self.engine.models or self.displays >= MAX_DISPLAYS:
            return web.Response(status=503, text="not ready\n")
        await ws.prepare(request)
        self.displays += 1
        device = None
        try:
            nonce = secrets.token_urlsafe(32)
            await ws.send_str(json.dumps({"type": "challenge", "nonce": nonce, "v": 1}))
            try:
                m = json.loads(await ws.receive_str(timeout=AUTH_TIMEOUT))
                device = access.check_ticket(self.key, str(m["ticket"]), nonce, str(m["sig"]))
            except (ValueError, KeyError, TypeError, AttributeError, asyncio.TimeoutError):
                pass
            if not device:
                await asyncio.sleep(1)
                await ws.send_str(json.dumps({"type": "denied"}))
                await ws.close(code=4003, message=b"denied")
                return ws
            models = self.engine.models
            self.engine.clients[device] = self.engine.clients.get(device, 0) + 1
            log.info("display %s uses the voice server", device[:8])
            await ws.send_str(json.dumps({"type": "ready", "rate": models.rate, "voices": models.voices, "speed": round(models.speed, 3)}))
            await Session(self.engine, ws).run()
        except (ConnectionError, RuntimeError):
            pass
        finally:
            self.displays -= 1
            if device:
                self.engine.clients[device] -= 1
        return ws

    async def line(self, request):
        """Carries a display's conversation with the plugin. Nothing is read or kept here."""
        if request.headers.get("Upgrade", "").lower() != "websocket":
            return web.Response(status=400)
        if not self.plugin.online():
            return web.Response(status=503, text="hermes offline\n")
        if len(self.plugin.lines) >= 2 * MAX_DISPLAYS:
            return web.Response(status=503, text="too many displays\n")
        ws = web.WebSocketResponse(heartbeat=20, max_msg_size=MAX_TUNNEL)
        await ws.prepare(request)
        cid, self.plugin.next = self.plugin.next, self.plugin.next + 1
        link = self.plugin.ws
        self.plugin.lines[cid] = ws
        try:
            await self.plugin.push(type="open", c=cid)
            async for raw in ws:
                if raw.type is WSMsgType.TEXT and not await self.plugin.push(type="data", c=cid, d=raw.data):
                    break
        except (ConnectionError, RuntimeError):
            pass
        finally:
            self.plugin.lines.pop(cid, None)
            if self.plugin.ws is link:
                await self.plugin.push(type="shut", c=cid)
        if not ws.closed:
            await ws.close(code=1012, message=b"hermes offline")
        return ws

    async def plugin_socket(self, request):
        ws = web.WebSocketResponse(heartbeat=20, max_msg_size=2 * MAX_TUNNEL)
        who = f"plugin {request.remote}"
        if self.limit.blocked(who):
            return web.Response(status=429)
        await ws.prepare(request)
        try:
            nonce = secrets.token_urlsafe(32)
            await ws.send_str(json.dumps({"type": "challenge", "nonce": nonce, "v": 1}))
            try:
                m = json.loads(await ws.receive_str(timeout=AUTH_TIMEOUT))
                theirs = str(m["nonce"])
                ok = len(theirs) >= 16 and access.same(access.mac(self.key, "home-hub-plugin-v1", nonce, theirs), str(m["mac"]))
            except (ValueError, KeyError, TypeError, AttributeError, asyncio.TimeoutError):
                ok = False
            if not ok:
                self.limit.fail(who)
                log.warning("a Hermes plugin with the wrong secret was refused (%s)", request.remote)
                await asyncio.sleep(1)
                await ws.close(code=4003, message=b"denied")
                return ws
            if self.plugin.online():
                await self.plugin.ws.close(code=4001, message=b"replaced")
            self.plugin.ws = ws
            self.plugin.info = {k: str(v)[:80] for k, v in (m.get("info") or {}).items() if k in ("version", "profile", "url")}
            log.info("Hermes connected")
            await ws.send_str(json.dumps({"type": "ready", "mac": access.mac(self.key, "home-hub-server-v1", theirs, nonce), "voice": self.engine.enabled}))
            async for raw in ws:
                if raw.type is WSMsgType.TEXT:
                    try:
                        await self.plugin.from_plugin(json.loads(raw.data))
                    except (ValueError, TypeError, AttributeError, KeyError):
                        pass
        except (ConnectionError, RuntimeError):
            pass
        finally:
            if self.plugin.ws is ws:
                self.plugin.ws, self.plugin.status = None, {}
                for x in list(self.plugin.lines.values()):
                    asyncio.create_task(x.close(code=1012, message=b"hermes offline"))
                for f in self.plugin.calls.values():
                    if not f.done():
                        f.set_result({"error": "Hermes disconnected"})
                log.info("Hermes disconnected")
                asyncio.create_task(self.ha.offline())
        return ws

    async def poll(self, did: str) -> None:
        r = await self.plugin.ask("call", 12, device=did, action="status", args={})
        if isinstance(r, dict) and "error" not in r:
            self.plugin.status[did] = {**r, "at": int(time.time())}
            await self.ha.changed(did)

    async def poller(self) -> None:
        """Device details, only while somebody looks at the page."""
        while True:
            await asyncio.sleep(3)
            watched = time.time() - self.viewed < 30 or self.ha.clients
            if not self.plugin.online() or not (watched or (self.updates.in_window() and int(time.time()) % 300 < 3)):
                continue
            try:
                r = await self.plugin.ask("devices", 8)
                now = time.time()
                await self.ha.devices(r.get("devices", []))
                for d in r.get("devices", []):
                    if d.get("online") and now - self.plugin.status.get(d["id"], {}).get("at", 0) > (4 if self.ha.clients else 15):
                        await self.poll(d["id"])
                    offer = self.updates.due(d["id"], self.plugin.status.get(d["id"], {})) if d.get("online") and d["id"] in self.plugin.status else None
                    if offer:
                        log.info("app update %s for %s", offer["version"], d["id"][:8])
                        await self.plugin.ask("call", device=d["id"], action="app_update", args=offer)
            except Exception as e:
                log.debug("poll: %s", e)

    def build(self) -> web.Application:
        app = web.Application(middlewares=[self.guard], client_max_size=64 * 1024)
        r = app.router
        r.add_get("/", self.root)
        r.add_get("/health", self.health)
        r.add_get("/health/hermes", self.hermes_health)
        r.add_get("/plugin", self.plugin_socket)
        r.add_get("/display", self.line)
        r.add_get("/ha", self.ha.socket)
        r.add_get("/api/ha", self.ha.info)
        r.add_post("/api/ha", self.ha.manage)
        r.add_get("/apk/{sha:[0-9a-f]{64}}.apk", self.apk)
        for n in ("app.js", "style.css", "icon.svg"):
            r.add_get(f"/{n}", lambda q, n=n: static(n))
        r.add_get("/api/me", self.me)
        r.add_post("/api/setup", self.setup)
        r.add_post("/api/login", self.login)
        r.add_post("/api/logout", self.logout)
        r.add_post("/api/password", self.password)
        r.add_get("/api/overview", self.overview)
        r.add_post("/api/pair", self.pair)
        r.add_post("/api/announce", self.announce)
        r.add_post("/api/server", self.server_settings)
        r.add_post("/api/tts", self.tts)
        r.add_get("/api/log", self.log_lines)
        r.add_get("/api/people", self.relay)
        r.add_post("/api/people", self.relay)
        r.add_post("/api/update", self.update_now)
        r.add_post("/api/apk", self.upload)
        r.add_post("/api/devices/{id:[0-9a-f]{20}}/call", self.call)
        r.add_post("/api/devices/{id:[0-9a-f]{20}}", self.change)
        r.add_delete("/api/devices/{id:[0-9a-f]{20}}", self.revoke)
        return app


async def static(name: str) -> web.FileResponse:
    return web.FileResponse(STATIC / name)


def memory() -> int:
    try:
        for line in Path("/proc/self/status").read_text().splitlines():
            if line.startswith("VmRSS"):
                return int(line.split()[1]) // 1024
    except OSError:
        pass
    return 0


async def main(events: Events) -> int:
    app = App(events)
    if not app.admin.configured():
        app.admin.setup_code()
        log.info("web UI not set up yet. Setup code: docker compose exec server python main.py setup-code")
    loop, stop = asyncio.get_running_loop(), asyncio.Event()
    for s in (signal.SIGTERM, signal.SIGINT):
        try:
            loop.add_signal_handler(s, stop.set)
        except NotImplementedError:  # Windows, development only
            pass
    runner = web.AppRunner(app.build(), access_log=None, shutdown_timeout=2)
    await runner.setup()
    await web.TCPSite(runner, os.environ.get("LISTEN") or "0.0.0.0", PORT).start()
    log.info("Hermes Home server %s on port %d", VERSION, PORT)
    tasks = [asyncio.create_task(app.poller()), asyncio.create_task(app.updates.run())]
    if app.engine.enabled:
        tasks.append(asyncio.create_task(app.engine.load()))
    await stop.wait()
    log.info("stopping")
    sys.stdout.flush()
    os._exit(0)  # a running inference must not delay the shutdown


def command(name: str) -> int:
    if name == "health":
        try:
            return 0 if urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=4).status == 200 else 1
        except OSError:
            return 1
    if name == "probe-gpu":
        print(json.dumps(probe(DATA)), flush=True)
        os._exit(0)
    admin = access.Admin(DATA)
    if name == "setup-code":
        print("The web UI is already set up. Forgot the password? Use: reset-password" if admin.configured() else admin.setup_code())
    elif name == "reset-password":
        admin.file.unlink(missing_ok=True)
        print(f"Password removed. Open the web UI and use this setup code: {admin.setup_code()}")
    elif name == "secret":
        print(access.shared_secret(DATA).decode())
    else:
        print("usage: main.py [health | setup-code | reset-password | secret]")
        return 2
    return 0


if __name__ == "__main__":
    if len(sys.argv) > 1:
        sys.exit(command(sys.argv[1]))
    ring = Events()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s", handlers=[logging.StreamHandler(sys.stdout), ring])
    sys.exit(asyncio.run(main(ring)))
