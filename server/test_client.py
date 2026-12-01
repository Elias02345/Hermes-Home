"""Checks a running server: python test_client.py ws://127.0.0.1:8657 (secret in VOICE_SECRET)"""
import asyncio
import base64
import hashlib
import hmac
import json
import os
import sys
import time

import numpy as np
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from websockets.asyncio.client import connect

URL, SECRET = sys.argv[1], os.environ["VOICE_SECRET"].encode()
KEY = ec.generate_private_key(ec.SECP256R1())
PUB = base64.b64encode(KEY.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
failed = 0


def check(name, cond, info=""):
    global failed
    failed += not cond
    print(("[OK]   " if cond else "[FAIL] ") + name, info)


def ticket(secret=SECRET, exp=300):
    body = base64.urlsafe_b64encode(json.dumps({"key": PUB, "exp": int(time.time()) + exp}).encode()).decode()
    return body + "." + hmac.new(secret, b"home-voice-v1|" + body.encode(), hashlib.sha256).hexdigest()


async def login(t, key=KEY):
    ws = await connect(URL, max_size=None)
    nonce = json.loads(await ws.recv())["nonce"]
    sig = base64.b64encode(key.sign(b"home-display-v1|voice|" + nonce.encode(), ec.ECDSA(hashes.SHA256()))).decode()
    await ws.send(json.dumps({"ticket": t, "sig": sig}))
    return ws, json.loads(await ws.recv())


async def collect(ws, rid):
    pcm, partials = b"", []
    while True:
        m = await asyncio.wait_for(ws.recv(), 60)
        if isinstance(m, bytes):
            pcm += m[5:]
            continue
        m = json.loads(m)
        if m["type"] == "partial":
            partials.append(m["text"])
        elif m["type"] in ("done", "text", "embedding", "failed") and m["id"] == rid:
            return m, pcm, partials


def head(i):
    return bytes([1]) + i.to_bytes(4, "big")


async def main():
    for name, t, k in (("wrong secret", ticket(b"x" * 40), KEY), ("expired", ticket(exp=-5), KEY),
                       ("foreign key", ticket(), ec.generate_private_key(ec.SECP256R1())), ("garbage", "a.b.c", KEY)):
        ws, m = await login(t, k)
        check("denied: " + name, m["type"] == "denied")
        await ws.close()
    ws, m = await login(ticket())
    check("login", m["type"] == "ready", m)
    rate = m["rate"]
    t = time.monotonic()
    await ws.send(json.dumps({"type": "tts", "id": 1, "text": "Schalte bitte das Licht im Wohnzimmer ein und spiele etwas Musik.", "voice": 1}))
    m, pcm, _ = await collect(ws, 1)
    sec = len(pcm) / 2 / rate
    check("tts", m["type"] == "done" and sec > 1.5, f"{sec:.1f} s in {time.monotonic() - t:.2f} s")
    a = np.frombuffer(pcm, "<i2").astype("float32")
    n = int(len(a) * 16000 / rate)
    low = np.interp(np.arange(n) * rate / 16000, np.arange(len(a)), a).astype("<i2").tobytes()
    await ws.send(json.dumps({"type": "stt", "id": 2, "partials": True}))
    for i in range(0, len(low), 2560):
        await ws.send(head(2) + low[i:i + 2560])
        await asyncio.sleep(0.08)
    await ws.send(json.dumps({"type": "end", "id": 2}))
    m, _, partials = await collect(ws, 2)
    text = m.get("text", "")
    check("stt", "licht" in text.lower() and "wohnzimmer" in text.lower(), f"{m.get('ms')} ms: {text}")
    check("partials", len(partials) > 0, f"{len(partials)}: {partials[:2]}")
    vec = []
    half = len(low) // 4 * 2
    for i, part in ((3, low[:half]), (4, low[half:])):
        await ws.send(json.dumps({"type": "embed", "id": i}))
        for k in range(0, len(part), 60000):
            await ws.send(head(i) + part[k:k + 60000])
        await ws.send(json.dumps({"type": "end", "id": i}))
        m, _, _ = await collect(ws, i)
        vec.append(np.array(m["vector"]))
    check("embedding", len(vec[0]) > 100 and float(vec[0] @ vec[1]) > 0.4, f"dim {len(vec[0])}, same voice {float(vec[0] @ vec[1]):.2f}")
    await ws.send("{broken")
    check("bad message", json.loads(await ws.recv())["type"] == "error")
    await ws.send(json.dumps({"type": "end", "id": 99}))
    check("unknown request", json.loads(await ws.recv())["type"] == "failed")
    await ws.close()
    sys.exit(failed)


asyncio.run(main())
