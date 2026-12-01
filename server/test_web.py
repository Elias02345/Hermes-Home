"""Checks web UI backend and plugin link against a freshly started server without a password:

python test_web.py http://127.0.0.1:8657   (VOICE_SECRET and SETUP_CODE in the environment)
"""
import asyncio
import hashlib
import hmac
import json
import os
import secrets
import sys

import aiohttp

URL, SECRET, CODE = sys.argv[1], os.environ["VOICE_SECRET"], os.environ["SETUP_CODE"]
PW, PW2 = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
H = {"X-Hermes-Home": "1"}
DID = "ab" * 10
failed = 0


def check(name, cond, info=""):
    global failed
    failed += not cond
    print(("[OK]   " if cond else "[FAIL] ") + name, info if not cond else "")


def mac(key, *parts):
    return hmac.new(key.encode(), "|".join(parts).encode(), hashlib.sha256).hexdigest()


tunnel: list = []
hub = None


async def plugin(s, key, answer=None):
    global hub
    ws = await s.ws_connect(URL + "/plugin")
    nonce, mine = (await ws.receive_json())["nonce"], secrets.token_urlsafe(32)
    await ws.send_json({"nonce": mine, "mac": mac(key, "home-hub-plugin-v1", nonce, mine), "info": {"version": "t", "evil": "x"}})
    r = await ws.receive()
    if r.type is not aiohttp.WSMsgType.TEXT:
        return None, None
    ready = json.loads(r.data)
    hub = ws

    async def serve():
        async for raw in ws:
            m = json.loads(raw.data)
            if m["type"] != "ask":
                tunnel.append(m)
                if m["type"] == "data":
                    await ws.send_json({"type": "data", "c": m["c"], "d": "echo " + m["d"]})
                continue
            await ws.send_json({"type": "answer", "id": m["id"], "result": answer(m["op"], m["args"])})
    return (asyncio.create_task(serve()) if answer else ws), hmac.compare_digest(ready["mac"], mac(key, "home-hub-server-v1", mine, nonce))


async def main():
    jar = aiohttp.CookieJar(unsafe=True)
    async with aiohttp.ClientSession(cookie_jar=jar) as s, aiohttp.ClientSession() as anon:
        async def req(method, path, body=None, sess=s, headers=H):
            async with sess.request(method, URL + path, json=body, headers=headers) as r:
                try:
                    return r.status, await r.json(), r
                except aiohttp.ContentTypeError:
                    return r.status, None, r

        st, _, r = await req("GET", "/")
        check("page", st == 200 and "default-src 'self'" in r.headers["Content-Security-Policy"] and r.headers["X-Frame-Options"] == "DENY")
        for p in ("/app.js", "/style.css", "/icon.svg"):
            check("static " + p, (await req("GET", p))[0] == 200)
        for p in ("/main.py", "/static/../main.py", "/..%2fmain.py", "/data/secrets/voice.key"):
            check("not served: " + p, (await req("GET", p))[0] == 404)
        check("me", (await req("GET", "/api/me"))[1]["setup"] is True)
        for m, p in (("GET", "/api/overview"), ("GET", "/api/log"), ("POST", "/api/pair"), ("POST", "/api/tts"), ("POST", "/api/announce"), ("POST", "/api/server"), ("GET", "/api/people"), ("POST", "/api/people"), ("POST", "/api/update"), ("POST", "/api/apk?version=1.0.0"),
                     ("POST", "/api/password"), ("POST", f"/api/devices/{DID}/call"), ("DELETE", f"/api/devices/{DID}")):
            check(f"login needed: {m} {p}", (await req(m, p, {}, anon))[0] == 401)
        check("login before setup", (await req("POST", "/api/login", {"password": ""}))[0] == 403)
        check("wrong code", (await req("POST", "/api/setup", {"code": "AAAA-AAAA-AAAA", "password": PW}))[0] == 403)
        check("short password", (await req("POST", "/api/setup", {"code": CODE, "password": "short"}))[0] == 400)
        check("no header = forged", (await req("POST", "/api/setup", {"code": CODE, "password": PW}, headers={}))[0] == 403)
        check("foreign origin", (await req("POST", "/api/setup", {"code": CODE, "password": PW}, headers={**H, "Origin": "http://evil.example"}))[0] == 403)
        st, _, r = await req("POST", "/api/setup", {"code": CODE, "password": PW})
        cookie = r.headers.get("Set-Cookie", "")
        check("setup", st == 200 and "HttpOnly" in cookie and "SameSite=Strict" in cookie)
        check("setup only once", (await req("POST", "/api/setup", {"code": CODE, "password": PW}))[0] == 409)
        check("signed in", (await req("GET", "/api/me"))[1] == {**(await req("GET", "/api/me"))[1], "auth": True, "setup": False})
        check("secure cookie behind https", "Secure" in (await req("POST", "/api/login", {"password": PW}, headers={**H, "X-Forwarded-Proto": "https"}))[2].headers["Set-Cookie"])
        await req("POST", "/api/login", {"password": PW})
        st, o, _ = await req("GET", "/api/overview")
        check("overview without Hermes", st == 200 and o["hermes"]["online"] is False and o["devices"] == [])
        check("pair without Hermes", (await req("POST", "/api/pair", {}))[0] == 503)

        check("plugin: wrong secret", (await plugin(anon, "x" * 40))[1] is None)
        seen = []

        def answer(op, args):
            seen.append((op, args))
            return {"devices": {"devices": [{"id": DID, "name": "<b>Küche</b>", "room": "Küche", "online": True}]}, "pair": {"code": "ABCD-EFGH", "ttl": 300, "url": "ws://192.168.1.2:8655"},
                    "call": {"ok": True, "battery": 80, "echo": args.get("args")}, "update": {"ok": True}, "revoke": {"ok": True},
                    "people": {"people": [{"id": "p-a", "name": "A"}], "chats": []}, "person": {"ok": True, "got": args.get("person")}}[op]
        task, proof = await plugin(anon, SECRET, answer)
        check("plugin: connected, server proves itself", proof)
        st, o, _ = await req("GET", "/api/overview")
        check("devices", o["hermes"]["online"] and o["devices"][0]["name"] == "<b>Küche</b>" and "evil" not in o["hermes"])
        st, p, _ = await req("POST", "/api/pair", {})
        check("pair", p["code"] == "ABCD-EFGH" and p["link"].startswith("hermeshome://pair?url=ws%3A") and p["qr"].startswith("data:image/svg+xml"))
        st, r, _ = await req("POST", f"/api/devices/{DID}/call", {"action": "volume_set", "args": {"percent": 30}})
        check("call", r["echo"] == {"percent": 30})
        for bad in ("ui_screenshot", "ui_tap", "notifications_list", "play_url", "wifi_set", "app_open"):
            check("not allowed: " + bad, (await req("POST", f"/api/devices/{DID}/call", {"action": bad}))[0] == 403)
        check("people", (await req("GET", "/api/people"))[1]["people"][0]["id"] == "p-a")
        check("person", (await req("POST", "/api/people", {"id": "p-a", "link": "telegram:1:"}))[1]["got"] == {"id": "p-a", "link": "telegram:1:"})
        check("no app yet", (await req("POST", "/api/update", {"device": DID}))[0] == 409)

        async def upload(data, version="1.2.3"):
            async with s.post(f"{URL}/api/apk?version={version}", data=data, headers={**H, "Content-Type": "application/octet-stream"}) as r:
                return r.status, await r.json()
        check("upload: not an APK", (await upload(b"hello"))[0] == 400)
        check("upload: no version", (await upload(b"PK\x03\x04" + bytes(100), "x"))[0] == 400)
        st, a = await upload(b"PK\x03\x04" + bytes(200_000))
        check("upload larger than other requests", st == 200 and a["size"] == 200_004)
        async with anon.get(f"{URL}/apk/{a['sha256']}.apk") as r:
            check("displays get exactly that file", r.status == 200 and hashlib.sha256(await r.read()).hexdigest() == a["sha256"])
        check("no other file", (await req("GET", "/apk/" + "0" * 64 + ".apk"))[0] == 404 and (await req("GET", "/apk/state.json"))[0] == 404)
        check("update is offered to the display", (await req("POST", "/api/update", {"device": DID}))[1]["echo"] == {"path": f"/apk/{a['sha256']}.apk", "sha256": a["sha256"], "size": 200_004, "version": "1.2.3"})
        check("settings", (await req("POST", "/api/server", {"auto_update": False, "update_from": 2}))[0] == 200 and (await req("GET", "/api/overview"))[1]["updates"]["from"] == 2)
        check("unknown setting", (await req("POST", "/api/server", {"evil": 1}))[0] == 400)
        check("linked to Hermes", (await req("GET", "/health/hermes"))[0] == 200)
        check("bad device id", (await req("POST", "/api/devices/..%2f..%2fx/call", {"action": "status"}))[0] == 404)
        check("rename", (await req("POST", f"/api/devices/{DID}", {"name": "A", "room": "B"}))[1] == {"ok": True})
        check("rename bad", (await req("POST", f"/api/devices/{DID}", {"name": "A"}))[0] == 400)
        check("revoke", (await req("DELETE", f"/api/devices/{DID}"))[1] == {"ok": True} and ("revoke", {"device": DID}) in seen)
        check("announce", (await req("POST", "/api/announce", {"text": "Essen", "devices": [DID]}))[1]["results"][0]["echo"] == {"text": "Essen"})
        check("announce empty", (await req("POST", "/api/announce", {"text": "  ", "devices": [DID]}))[0] == 400)
        for _ in range(8):
            if any(x[0] == "call" and x[1]["action"] == "status" for x in seen):
                break
            await req("GET", "/api/overview")
            await asyncio.sleep(1)
        check("status polled while watched", (await req("GET", "/api/overview"))[1]["devices"][0]["status"]["battery"] == 80)
        line = await anon.ws_connect(URL + "/display")
        for _ in range(20):
            if tunnel:
                break
            await asyncio.sleep(0.1)
        await line.send_str("hello")
        check("display line reaches the plugin and back", (await asyncio.wait_for(line.receive(), 5)).data == "echo hello" and tunnel[0]["type"] == "open")
        await line.close()
        await asyncio.sleep(0.3)
        check("closing is passed on", tunnel[-1]["type"] == "shut")
        line = await anon.ws_connect(URL + "/display")
        task.cancel()
        await hub.close()
        check("display is told when Hermes goes", (await asyncio.wait_for(line.receive(), 8)).type is aiohttp.WSMsgType.CLOSE)
        try:
            await anon.ws_connect(URL + "/display")
            check("no line without Hermes", False)
        except aiohttp.WSServerHandshakeError as e:
            check("no line without Hermes", e.status == 503)
        check("too large", (await req("POST", "/api/announce", {"text": "x" * 100_000, "devices": []}))[0] == 413)
        check("steps", (await req("POST", "/api/server", {"tts_steps": 3}))[0] == 200 and (await req("GET", "/api/overview"))[1]["voice"].get("manual", 3) == 3)
        check("steps range", (await req("POST", "/api/server", {"tts_steps": 99}))[0] == 400)
        await req("POST", "/api/server", {"tts_steps": 0})
        st, _, r = await req("POST", "/api/tts", {"text": "Hallo", "voice": 1})
        check("tts", (st == 200 and r.headers["Content-Type"] == "audio/wav") or st == 503)
        # Home Assistant
        check("ha: login needed", (await req("POST", "/api/ha", {}, anon))[0] == 401)
        check("ha: no token yet", (await req("GET", "/api/ha"))[1]["token"] is False)
        check("ha: closed without a token", (await anon.get(URL + "/ha", headers={"Authorization": "Bearer "})).status == 401)
        ha = (await req("POST", "/api/ha", {}))[1]["token"]
        bearer = {"Authorization": f"Bearer {ha}"}
        check("ha: wrong token", (await anon.get(URL + "/ha", headers={"Authorization": "Bearer hh_wrong"})).status == 401)
        check("ha: token works", (await anon.get(URL + "/ha", headers=bearer)).status == 200)
        check("ha: token opens nothing else", (await anon.get(URL + "/api/overview", headers=bearer)).status == 401)
        ws = await anon.ws_connect(URL + "/ha", headers=bearer)
        check("ha: hello", (await ws.receive_json(timeout=5))["type"] == "hello")
        await ws.send_json({"type": "call", "id": 1, "device": DID, "action": "settings_set", "args": {}})
        check("ha: no settings", "not allowed" in (await ws.receive_json(timeout=5))["result"]["error"])
        await ws.send_json({"type": "call", "id": 2, "device": DID, "action": "announce", "args": {}})
        m = {}
        while m.get("type") != "result":
            m = await ws.receive_json(timeout=5)
        check("ha: says when Hermes is gone", "error" in m["result"], m)
        await req("POST", "/api/ha", {"remove": True})
        while (x := await ws.receive(timeout=5)).type is aiohttp.WSMsgType.TEXT:
            pass
        check("ha: removed token ends the connection", x.type is aiohttp.WSMsgType.CLOSE and x.data == 4003, x)
        check("ha: and opens nothing", (await anon.get(URL + "/ha", headers=bearer)).status == 401)
        log = json.dumps((await req("GET", "/api/log"))[1])
        check("log keeps no secrets or words", not any(x in log for x in (PW, SECRET, ha, CODE, "Essen", "ABCD-EFGH")))

        async with aiohttp.ClientSession(cookie_jar=aiohttp.CookieJar(unsafe=True)) as other:
            await req("POST", "/api/login", {"password": PW}, other)
            check("password: old needed", (await req("POST", "/api/password", {"old": "nope", "new": PW2}))[0] == 403)
            check("password changed", (await req("POST", "/api/password", {"old": PW, "new": PW2}))[0] == 200)
            check("other sessions end", (await req("GET", "/api/overview", sess=other))[0] == 401)
        check("still signed in", (await req("GET", "/api/overview"))[0] == 200)
        check("logout", (await req("POST", "/api/logout", {}))[0] == 200 and (await req("GET", "/api/overview"))[0] == 401)
        codes = [(await req("POST", "/api/login", {"password": "wrong-password"}, anon))[0] for _ in range(7)]
        check("guessing is stopped", 429 in codes, codes)
        check("right password waits, too", (await req("POST", "/api/login", {"password": PW2}))[0] == 429)
    sys.exit(failed)

asyncio.run(main())
