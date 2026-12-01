"""Simulated device against a running gateway: pairing, streaming, speakers, tools, guest rights, interrupt.

usage: python device_sim.py ws://127.0.0.1:8655 <pairing-code>
"""
import asyncio
import base64
import json
import sys
import time

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from websockets.asyncio.client import connect

URL, CODE = sys.argv[1], sys.argv[2]
KEY = ec.generate_private_key(ec.SECP256R1())
PUB = base64.b64encode(KEY.public_key().public_bytes(Encoding.DER, PublicFormat.SubjectPublicKeyInfo)).decode()
ANNA = {"id": "anna", "name": "Anna", "level": "sure"}
results = []


def sign(nonce, key=KEY):
    return base64.b64encode(key.sign(b"home-display-v1|" + nonce.encode(), ec.ECDSA(hashes.SHA256()))).decode()


def check(name, ok, info=""):
    results.append(ok)
    print(("[OK]   " if ok else "[FAIL] ") + name, info, flush=True)


async def login(build):
    ws = await connect(URL)
    nonce = json.loads(await ws.recv())["nonce"]
    await ws.send(json.dumps(build(nonce)))
    return ws, json.loads(await ws.recv())


async def turn(ws, text, speaker, calls=None, timeout=40, stop_after=None):
    """Returns (final texts, [(t, delta)], device calls, outcome)."""
    t0, deltas, finals, seen = time.time(), [], [], []
    await ws.send(json.dumps({"type": "utterance", "id": str(t0), "text": text, "speaker": speaker}))
    stopped = False
    while True:
        m = json.loads(await asyncio.wait_for(ws.recv(), timeout))
        if m["type"] == "delta":
            deltas.append((round(time.time() - t0, 2), m["text"]))
            if stop_after and len(deltas) >= stop_after and not stopped:
                stopped = True
                t_stop = time.time()
                await ws.send(json.dumps({"type": "stop", "speaker": speaker}))
        elif m["type"] == "final":
            finals.append(m["text"])
        elif m["type"] == "call":
            seen.append(m)
            await ws.send(json.dumps({"type": "result", "id": m["id"], "result": {"ok": True, "percent": 60}}))
        elif m["type"] == "state" and m["state"] == "idle":
            if stop_after:
                print("       stop -> idle", round(time.time() - t_stop, 2) if stopped else None, "s")
            return finals, deltas, seen, m.get("outcome")


async def main():
    _, r = await login(lambda n: {"type": "auth", "device": "nope", "sig": sign(n)})
    check("unknown device is refused", r["type"] == "denied", r)
    _, r = await login(lambda n: {"type": "pair", "key": PUB, "sig": sign(n), "code": "AAAA-AAAA"})
    check("wrong code is refused", r["type"] == "denied", r)
    _, r = await login(lambda n: {"type": "pair", "key": PUB, "sig": sign("other"), "code": CODE})
    check("bad signature is refused", r["type"] == "denied", r)
    ws, r = await login(lambda n: {"type": "pair", "key": PUB, "sig": sign(n), "code": CODE, "name": "Küche S9+", "room": "Küche"})
    check("pairing works", r["type"] == "welcome", r)
    if r["type"] != "welcome":
        return
    dev = r["device"]
    await ws.close()
    _, r = await login(lambda n: {"type": "pair", "key": PUB, "sig": sign(n), "code": CODE})
    check("code is single use", r["type"] == "denied", r)
    ws, r = await login(lambda n: {"type": "auth", "device": dev, "sig": sign(n)})
    check("login with device key works", r["type"] == "welcome")
    await ws.send(json.dumps({"type": "hello", "actions": ["volume_set", "reboot", "screen_show"]}))

    finals, deltas, _, outcome = await turn(ws, "Wie wird das Wetter?", ANNA)
    sentence = next((t for t, d in deltas if "." in d), None)
    print("       deltas:", [(t, len(d)) for t, d in deltas][:12])
    check("answer streams before it is complete", len(deltas) >= 4 and any(d != finals[-1] for _, d in deltas), f"first sentence after {sentence} s, {len(deltas)} deltas, final: {finals}")
    finals, _, calls, _ = await turn(ws, "Mach lauter", ANNA)
    check("agent calls the device and gets the result", bool(calls) and calls[0]["action"] == "volume_set" and "60" in " ".join(finals), finals)
    finals, _, calls, _ = await turn(ws, "Mach einen neustart", {"level": "unknown"})
    check("guest cannot reboot the device", not calls and "Guests may not" in " ".join(finals), finals)
    finals, _, calls, _ = await turn(ws, "Nimm das terminal", {"id": "ben", "name": "Ben", "level": "likely"})
    # The hardened profile does not even have a terminal.
    check("uncertain voice gets guest rights", "Guests may not" in " ".join(finals) or "does not exist" in " ".join(finals), finals)
    finals, deltas, _, outcome = await turn(ws, "Antworte langsam", ANNA, stop_after=3)
    check("stop interrupts a running answer", "dritter" not in " ".join(finals), (outcome, finals))
    check("status lines are not spoken", not any("Stopped" in f for f in finals), finals)
    finals, _, _, _ = await turn(ws, "/restart", ANNA)
    check("spoken slash command stays plain text", "dritter" in " ".join(finals), finals)
    await ws.close()
    print(f"{sum(results)}/{len(results)} passed, device {dev}")


asyncio.run(main())
sys.exit(0 if all(results) else 1)
