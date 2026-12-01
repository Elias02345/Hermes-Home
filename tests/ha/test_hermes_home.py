"""The Home Assistant integration against a small server of its own, or with HH_URL and HH_TOKEN against a real one (one display online).

pip install pytest-homeassistant-custom-component; pytest -p no:cacheprovider tests/ha
"""

from __future__ import annotations

import asyncio
import json
import os

import pytest
from aiohttp import WSMsgType, web
from homeassistant.config_entries import ConfigEntryState
from homeassistant.const import CONF_TOKEN, CONF_URL
from homeassistant.data_entry_flow import FlowResultType
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import device_registry as dr, entity_registry as er
from pytest_homeassistant_custom_component.common import MockConfigEntry

DOMAIN = "hermes_home"
DID = "ab" * 10
STATE = {"battery": 80, "battery_temp": 27.5, "plugged": True, "charging": False, "volume": 40, "brightness": 50, "lux": 12.0, "screen": "active", "app": "x", "torch": False, "dnd": False,
         "bluetooth": True, "phase": "idle", "ringing": False, "timers": 0, "next_timer": None, "mic": True, "voice_server": True, "app_version": "0.5.0", "model": "Test",
         "media": {"state": "playing", "title": "Song", "artist": "Band", "app": "stream", "position": 5, "duration": 100}}
pytestmark = pytest.mark.usefixtures("enable_custom_integrations", "socket_enabled")
REAL = os.environ.get("HH_URL")


class Server:
    def __init__(self):
        self.calls, self.ws, self.state = [], None, dict(STATE)

    def device(self, online=True):
        return {"id": DID, "name": "Küche", "room": "", "online": online, "screen": None, "state": self.state if online else {}}

    async def handle(self, request):
        if request.headers.get("Authorization") != "Bearer hh_good":
            return web.Response(status=401)
        if request.headers.get("Upgrade", "").lower() != "websocket":
            return web.json_response({"version": "0.5.0", "hermes": True})
        self.ws = ws = web.WebSocketResponse()
        await ws.prepare(request)
        await ws.send_str(json.dumps({"type": "hello", "version": "0.5.0", "devices": []}))
        await ws.send_str(json.dumps({"type": "device", "device": self.device()}))
        async for raw in ws:
            if raw.type is WSMsgType.TEXT:
                m = json.loads(raw.data)
                self.calls.append((m["action"], m["args"]))
                bad = m["action"] == "app_open"
                await ws.send_str(json.dumps({"type": "result", "id": m["id"], "result": {"error": "no such app"} if bad else {"ok": True}}))
                if m["action"] == "volume_set":
                    self.state["volume"] = m["args"]["percent"]
                    await ws.send_str(json.dumps({"type": "device", "device": self.device()}))
        return ws


@pytest.fixture
async def server(socket_enabled):
    s = Server()
    app = web.Application()
    app.router.add_get("/ha", s.handle)
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, "127.0.0.1", 0)
    await site.start()
    s.url = f"http://127.0.0.1:{site._server.sockets[0].getsockname()[1]}"
    yield s
    if s.ws:
        await s.ws.close()
    await runner.cleanup()


async def until(hass, check, seconds=5):
    for _ in range(int(seconds * 20)):
        await hass.async_block_till_done(wait_background_tasks=False)
        if check():
            return
        await asyncio.sleep(0.05)
    raise AssertionError(f"did not happen: {[s.entity_id for s in hass.states.async_all()]}")


async def start(hass, url, token):
    entry = MockConfigEntry(domain=DOMAIN, data={CONF_URL: url, CONF_TOKEN: token})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    return entry


@pytest.mark.skipif(bool(REAL), reason="real server")
async def test_flow(hass, server):
    r = await hass.config_entries.flow.async_init(DOMAIN, context={"source": "user"})
    assert r["type"] is FlowResultType.FORM
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {CONF_URL: server.url, CONF_TOKEN: "hh_bad"})
    assert r["errors"] == {"base": "invalid_auth"}
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {CONF_URL: "http://127.0.0.1:9", CONF_TOKEN: "hh_good"})
    assert r["errors"] == {"base": "cannot_connect"}
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {CONF_URL: server.url, CONF_TOKEN: "hh_good"})
    assert r["type"] is FlowResultType.CREATE_ENTRY
    entry = r["result"]
    await until(hass, lambda: hass.states.get("media_player.kuche"))
    assert await hass.config_entries.async_unload(entry.entry_id)


@pytest.mark.skipif(bool(REAL), reason="real server")
async def test_entities_and_commands(hass, server):
    entry = await start(hass, server.url, "hh_good")
    await until(hass, lambda: hass.states.get("media_player.kuche") and hass.states.get("sensor.kuche_battery"))
    p = hass.states.get("media_player.kuche")
    assert p.state == "playing" and p.attributes["media_title"] == "Song" and p.attributes["volume_level"] == 0.4
    assert hass.states.get("sensor.kuche_illuminance").state == "12.0"
    assert hass.states.get("binary_sensor.kuche_connected").state == "on"
    device = next(iter(dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id)))
    assert device and len(er.async_entries_for_device(er.async_get(hass), device.id)) >= 20

    call = hass.services.async_call
    await call("media_player", "volume_set", {"entity_id": "media_player.kuche", "volume_level": 0.7}, blocking=True)
    await until(hass, lambda: hass.states.get("media_player.kuche").attributes["volume_level"] == 0.7)
    await call("media_player", "play_media", {"entity_id": "media_player.kuche", "media": {"media_content_id": "http://radio/x.mp3", "media_content_type": "music"}, "announce": True}, blocking=True)
    await call("media_player", "play_media", {"entity_id": "media_player.kuche", "media": {"media_content_id": "amazon music: Queen", "media_content_type": "music"}}, blocking=True)
    await call("switch", "turn_on", {"entity_id": "switch.kuche_torch"}, blocking=True)
    await call("number", "set_value", {"entity_id": "number.kuche_brightness", "value": 33}, blocking=True)
    await call("button", "press", {"entity_id": "button.kuche_dashboard"}, blocking=True)
    await call("notify", "send_message", {"entity_id": "notify.kuche_announcement", "message": "Hallo"}, blocking=True)
    out = await call(DOMAIN, "draw", {"device_id": device.id, "html": "<b>x</b>", "seconds": 9}, blocking=True, return_response=True)
    assert out == {device.id: {"ok": True}}
    assert server.calls == [("volume_set", {"percent": 70}), ("play_url", {"url": "http://radio/x.mp3", "title": "", "announce": True}), ("media_search", {"query": "Queen", "app": "amazon music"}),
                            ("torch_set", {"on": True}), ("brightness_set", {"percent": 33}), ("home", {}), ("announce", {"text": "Hallo"}), ("screen_draw", {"html": "<b>x</b>", "seconds": 9})]
    with pytest.raises(HomeAssistantError):
        await call(DOMAIN, "open_app", {"device_id": device.id, "app": "x"}, blocking=True)

    await server.ws.send_str(json.dumps({"type": "device", "device": server.device(False)}))
    await until(hass, lambda: hass.states.get("media_player.kuche").state == "unavailable")
    assert hass.states.get("binary_sensor.kuche_connected").state == "off"
    await server.ws.send_str(json.dumps({"type": "removed", "id": DID}))
    await until(hass, lambda: hass.states.get("media_player.kuche") is None)
    assert await hass.config_entries.async_unload(entry.entry_id)


@pytest.mark.skipif(bool(REAL), reason="real server")
async def test_reconnect_and_reauth(hass, server):
    entry = await start(hass, server.url, "hh_good")
    await until(hass, lambda: hass.states.get("media_player.kuche"))
    await server.ws.close()
    await until(hass, lambda: hass.states.get("media_player.kuche").state == "unavailable")
    await until(hass, lambda: hass.states.get("media_player.kuche").state == "playing")
    await server.ws.close(code=4003)
    await until(hass, lambda: any(f["context"]["source"] == "reauth" for f in hass.config_entries.flow.async_progress()))
    assert entry.state is ConfigEntryState.LOADED
    assert await hass.config_entries.async_unload(entry.entry_id)


@pytest.mark.skipif(not REAL, reason="needs HH_URL and HH_TOKEN")
async def test_real(hass):
    entry = await start(hass, REAL, os.environ["HH_TOKEN"])
    await until(hass, lambda: hass.states.async_entity_ids("media_player"), 30)
    await until(hass, lambda: hass.states.get(hass.states.async_entity_ids("media_player")[0]).state != "unavailable", 30)
    player = hass.states.async_entity_ids("media_player")[0]
    for s in sorted(hass.states.async_all(), key=lambda s: s.entity_id):
        print(f"{s.entity_id:50s} {s.state}")
    call = hass.services.async_call
    before = hass.states.get(player).attributes["volume_level"]
    await call("media_player", "volume_set", {"entity_id": player, "volume_level": 0.2}, blocking=True)
    await until(hass, lambda: abs(hass.states.get(player).attributes["volume_level"] - 0.2) < 0.05, 20)
    if url := os.environ.get("HH_MEDIA"):
        await call("media_player", "play_media", {"entity_id": player, "media": {"media_content_id": url, "media_content_type": "music"}}, blocking=True)
        await until(hass, lambda: hass.states.get(player).state == "playing", 20)
        print("playing", hass.states.get(player).attributes.get("media_title"), hass.states.get(player).attributes.get("media_duration"))
        await call("media_player", "media_pause", {"entity_id": player}, blocking=True)
        await until(hass, lambda: hass.states.get(player).state == "paused", 20)
        await call("media_player", "media_stop", {"entity_id": player}, blocking=True)
        await until(hass, lambda: hass.states.get(player).state == "idle", 20)
        await call("media_player", "play_media", {"entity_id": player, "media": {"media_content_id": url, "media_content_type": "music"}, "announce": True}, blocking=True)
    for name in ("torch",):
        sw = next(e for e in hass.states.async_entity_ids("switch") if e.endswith(name))
        await call("switch", "turn_on", {"entity_id": sw}, blocking=True)
        await until(hass, lambda: hass.states.get(sw).state == "on", 20)
        await call("switch", "turn_off", {"entity_id": sw}, blocking=True)
        await until(hass, lambda: hass.states.get(sw).state == "off", 20)
    device = next(iter(dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id)))
    print(await call(DOMAIN, "draw", {"device_id": device.id, "html": "<h1>Home Assistant</h1>", "title": "HA", "seconds": 8}, blocking=True, return_response=True))
    await call("media_player", "volume_set", {"entity_id": player, "volume_level": before}, blocking=True)
    assert await hass.config_entries.async_unload(entry.entry_id)
