"""Sliders, fields and buttons in a drawing.

The agent declares with `screen_draw` what each control may do; the page only sends a name and a value. What it may be is
decided here, with the declared limits, so a page cannot do anything the agent did not declare, and the agent cannot
declare anything dangerous.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import time
import urllib.error
import urllib.request

logger = logging.getLogger(__name__)
DOMAINS = frozenset({"light", "switch", "climate", "cover", "fan", "media_player", "scene", "input_boolean", "input_number", "input_select", "input_text", "number",
                     "select", "humidifier", "vacuum", "water_heater"})
# Nobody opens the house by touching a picture.
NO_COVERS = frozenset({"door", "garage", "gate"})
DEVICE = frozenset({"volume_set", "brightness_set", "media_play", "media_pause", "media_next", "media_previous", "media_search", "play_url", "play_stop", "timer_set",
                    "timer_cancel", "torch_set", "screen_clear", "home", "app_open"})
MAX, POLL, LIFE = 40, 3, 7200
# What a page must never choose: the agent declared one entity.
TARGETS = frozenset({"entity_id", "device_id", "area_id", "label_id", "floor_id"})
_ENTITY = re.compile(r"^[a-z0-9_]+\.[a-z0-9_]+$")


def _clean(name: str, c: dict) -> dict:
    if not isinstance(c, dict):
        raise ValueError(f"control {name}: not an object")
    out = {}
    if "ha" in c:
        domain, _, service = str(c["ha"]).partition(".")
        entity = str(c.get("entity") or "")
        if domain not in DOMAINS or not re.fullmatch(r"[a-z0-9_]+", service or ""):
            raise ValueError(f"control {name}: {c['ha']} is not allowed. Domains: {', '.join(sorted(DOMAINS))}")
        if not _ENTITY.match(entity) or (entity.split(".")[0] != domain):
            raise ValueError(f"control {name}: entity must be one of {domain}.*")
        out.update(ha=f"{domain}/{service}", entity=entity)
    elif "device" in c:
        if c["device"] not in DEVICE:
            raise ValueError(f"control {name}: device action {c['device']} is not allowed. Allowed: {', '.join(sorted(DEVICE))}")
        out["device"] = str(c["device"])
    elif "ask" in c:
        out["ask"] = str(c["ask"])[:300]
    else:
        raise ValueError(f"control {name}: needs ha, device or ask")
    if c.get("field"):
        if str(c["field"]) in TARGETS:
            raise ValueError(f"control {name}: the field may not choose what is switched")
        out["field"] = str(c["field"])[:40]
    if isinstance(c.get("data"), dict):
        out["data"] = {str(k)[:40]: v for k, v in c["data"].items() if k not in TARGETS}
    for k in ("min", "max"):
        if isinstance(c.get(k), (int, float)) and not isinstance(c.get(k), bool):
            out[k] = c[k]
    if isinstance(c.get("options"), list):
        out["options"] = [str(x)[:100] for x in c["options"][:50]]
    return out


def value_of(control: dict, value):
    """The value as it may be used, or an error."""
    if "field" not in control and "ask" not in control:
        return None
    if "options" in control:
        if str(value) not in control["options"]:
            raise ValueError("not one of the options")
        return str(value)
    if "min" in control or "max" in control:
        v = float(value)
        if v != v or v < control.get("min", v) or v > control.get("max", v):
            raise ValueError("outside the limits")
        return int(v) if v == int(v) else v
    if isinstance(value, (bool, int, float)) and value == value:
        return value
    return str(value)[:200]


class Controls:
    def __init__(self, adapter):
        self.a = adapter
        self.open: dict[str, dict] = {}

    def declare(self, device: str, args: dict) -> None:
        """Takes controls and watch out of the arguments of screen_draw and remembers them."""
        old = self.open.pop(device, None)
        if old and old.get("task"):
            old["task"].cancel()
        controls, watch = args.pop("controls", None) or {}, args.pop("watch", None) or {}
        if not isinstance(controls, dict) or not isinstance(watch, dict) or len(controls) > MAX or len(watch) > MAX:
            raise ValueError(f"controls and watch are objects with at most {MAX} entries")
        controls = {str(k)[:40]: _clean(str(k), c) for k, c in controls.items()}
        for k, e in watch.items():
            if not _ENTITY.match(str(e).split("#")[0]):
                raise ValueError(f"watch {k}: {e} is not an entity")
        if controls or watch:
            self.open[device] = {"controls": controls, "watch": {str(k)[:40]: str(e) for k, e in watch.items()}, "until": time.time() + LIFE, "last": 0.0, "task": None}
            args["interactive"] = True

    def start(self, device: str) -> None:
        o = self.open.get(device)
        if o and o["watch"] and not o["task"]:
            o["task"] = asyncio.create_task(self._watch(device, o))

    def closed(self, device: str) -> None:
        o = self.open.pop(device, None)
        if o and o["task"]:
            o["task"].cancel()

    async def set(self, dev, name: str, value) -> dict:
        o = self.open.get(dev.info["id"])
        if not o or time.time() > o["until"]:
            return {"error": "This drawing is no longer active."}
        c = o["controls"].get(name)
        if not c:
            return {"error": f"unknown control {name}"}
        if time.time() - o["last"] < 0.08:
            await asyncio.sleep(0.1)
        o["last"] = time.time()
        try:
            v = value_of(c, value)
        except (ValueError, TypeError) as e:
            return {"error": str(e)}
        data = {**c.get("data", {}), **({c["field"]: v} if "field" in c else {})}
        if "device" in c:
            return await self.a.call_async(dev.info["id"], c["device"], data)
        if "ask" in c:
            text = c["ask"].replace("{value}", str(v))
            # Who touched the screen is unknown, so it is a guest who asks.
            asyncio.get_running_loop().create_task(self.a.touched(dev, text))
            return {"ok": True}
        if c["entity"].startswith("cover."):
            s = await self._ha("GET", f"states/{c['entity']}")
            # Unknown counts as a door.
            if "error" in s or s.get("attributes", {}).get("device_class") in NO_COVERS:
                return {"error": "Doors, garages and gates are not controlled by a drawing."}
        service = c["ha"]
        if service.endswith("/toggle") and isinstance(value, bool):
            service = service.replace("/toggle", "/turn_on" if value else "/turn_off")  # a switch says what it wants
        r = await self._ha("POST", f"services/{service}", {**data, "entity_id": c["entity"]})
        return r if isinstance(r, dict) and "error" in r else {"ok": True}

    async def _watch(self, device: str, o: dict) -> None:
        sent: dict = {}
        fails = 0
        while time.time() < o["until"] and self.open.get(device) is o and fails < 20:
            now = {}
            for key, e in o["watch"].items():
                entity, _, attribute = e.partition("#")
                s = await self._ha("GET", f"states/{entity}")
                if "error" not in s:
                    now[key] = s.get("attributes", {}).get(attribute) if attribute else s.get("state")
            fails = 0 if now else fails + 1
            dev = self.a._devices.get(device)
            if dev and now != sent:
                sent = now
                try:
                    await dev.push(type="values", values=now)
                except Exception:
                    return
            await asyncio.sleep(POLL)

    async def _ha(self, method: str, path: str, body: dict | None = None) -> dict:
        url, token = os.environ.get("HASS_URL", "").rstrip("/"), os.environ.get("HASS_TOKEN", "")
        if not url or not token:
            return {"error": "Home Assistant is not set up in Hermes (HASS_URL, HASS_TOKEN)."}

        def go():
            q = urllib.request.Request(f"{url}/api/{path}", method=method, data=json.dumps(body).encode() if body is not None else None,
                                       headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
            with urllib.request.urlopen(q, timeout=8) as r:
                return json.load(r)
        try:
            r = await asyncio.get_running_loop().run_in_executor(None, go)
            return r if isinstance(r, dict) else {"ok": True}
        except urllib.error.HTTPError as e:
            return {"error": f"Home Assistant: HTTP {e.code}"}
        except (OSError, ValueError) as e:
            return {"error": f"Home Assistant does not answer: {type(e).__name__}"}
