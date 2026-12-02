"""What sliders and buttons in drawings may do: python -m unittest tests/test_controls.py"""

import asyncio
import importlib.util
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent / "hermes-plugin" / "home-display"


def load(name):
    spec = importlib.util.spec_from_file_location(name, HERE / f"{name}.py")
    m = importlib.util.module_from_spec(spec)
    sys.modules[name] = m
    spec.loader.exec_module(m)
    return m


controls, policy = load("controls"), load("policy")


class Dev:
    info = {"id": "d"}

    def __init__(self):
        self.sent = []

    async def push(self, **m):
        self.sent.append(m)


class Adapter:
    def __init__(self):
        self.calls, self._devices, self.asked = [], {"d": Dev()}, []

    async def call_async(self, device, action, args):
        self.calls.append((device, action, args))
        return {"ok": True}

    async def touched(self, dev, text):
        self.asked.append(text)


class Test(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.a = Adapter()
        self.c = controls.Controls(self.a)
        self.http = []

        async def ha(method, path, body=None):
            self.http.append((method, path, body))
            return {"state": "closed", "attributes": {"device_class": "garage" if "garage" in path else "blind", "t": 20}}
        self.c._ha = ha

    def declare(self, **kw):
        args = {"html": "x", "controls": kw}
        self.c.declare("d", args)
        return args

    def test_refused(self):
        for c in ({"ha": "lock.unlock", "entity": "lock.x"}, {"ha": "script.turn_on", "entity": "script.x"}, {"ha": "alarm_control_panel.disarm", "entity": "alarm_control_panel.x"},
                  {"ha": "homeassistant.restart", "entity": "homeassistant.x"}, {"ha": "light.turn_on", "entity": "lock.x"}, {"ha": "light.turn_on", "entity": "all"},
                  {"ha": "light.turn_on/../../x", "entity": "light.x"}, {"ha": "cover.open_cover", "entity": "cover.blind", "field": "area_id"}, {"ha": "light.turn_on", "entity": "light.x", "field": "entity_id"}, {"device": "reboot"}, {"device": "settings_set"}, {"device": "ui_tap"}, {}, "x"):
            with self.assertRaises(ValueError, msg=str(c)):
                self.declare(a=c)
        with self.assertRaises(ValueError):
            self.c.declare("d", {"watch": {"a": "../config"}})

    async def test_limits(self):
        args = self.declare(t={"ha": "climate.set_temperature", "entity": "climate.x", "field": "temperature", "min": 16, "max": 26, "data": {"entity_id": "lock.y", "hvac_mode": "heat"}},
                            m={"ha": "select.select_option", "entity": "select.x", "field": "option", "options": ["A", "B"]}, l={"ha": "light.toggle", "entity": "light.x"},
                            v={"device": "volume_set", "field": "percent", "min": 0, "max": 100}, q={"ask": "Was ist {value}?"})
        self.assertNotIn("controls", args)
        self.assertTrue(args["interactive"])
        dev = self.a._devices["d"]
        self.assertEqual(await self.c.set(dev, "t", 21.5), {"ok": True})
        self.assertEqual(self.http[-1], ("POST", "services/climate/set_temperature", {"hvac_mode": "heat", "temperature": 21.5, "entity_id": "climate.x"}))
        for bad in (99, -1, float("nan"), "x", None, [1]):
            self.assertIn("error", await self.c.set(dev, "t", bad))
        self.assertIn("error", await self.c.set(dev, "m", "C"))
        await self.c.set(dev, "m", "B")
        self.assertEqual(self.http[-1][2], {"option": "B", "entity_id": "select.x"})
        await self.c.set(dev, "l", False)
        self.assertEqual(self.http[-1][1], "services/light/turn_off")
        await self.c.set(dev, "v", 30)
        self.assertEqual(self.a.calls[-1], ("d", "volume_set", {"percent": 30}))
        await self.c.set(dev, "q", "Regen")
        await asyncio.sleep(0)
        self.assertEqual(self.a.asked, ["Was ist Regen?"])
        self.assertIn("error", await self.c.set(dev, "unknown", 1))
        self.c.closed("d")
        self.assertIn("error", await self.c.set(dev, "t", 20))

    async def test_no_doors(self):
        self.declare(g={"ha": "cover.open_cover", "entity": "cover.garage"}, b={"ha": "cover.open_cover", "entity": "cover.blind"})
        dev = self.a._devices["d"]
        self.assertIn("error", await self.c.set(dev, "g", True))
        self.assertFalse([h for h in self.http if h[0] == "POST"])
        self.assertEqual(await self.c.set(dev, "b", True), {"ok": True})
        # Without an answer from Home Assistant a cover counts as a door.
        async def broken(method, path, body=None):
            self.http.append((method, path, body))
            return {"error": "timeout"}
        self.c._ha = broken
        self.assertIn("error", await self.c.set(dev, "b", True))
        self.assertFalse([h for h in self.http if h[0] == "POST" and "blind" in str(h)][1:])

    async def test_watch(self):
        self.c.declare("d", {"watch": {"t": "climate.x#t", "s": "climate.x"}})
        self.c.start("d")
        await asyncio.sleep(0.05)
        self.assertEqual(self.a._devices["d"].sent, [{"type": "values", "values": {"t": 20, "s": "closed"}}])
        self.c.closed("d")

    def test_guests(self):
        call = lambda **a: policy.decide("home_display", "guest", "home_device_call", {"action": "screen_draw", "args": a})
        self.assertIsNone(call(html="x"))
        self.assertTrue(call(html="x", controls={"a": {"ask": "x"}}))
        self.assertTrue(call(html="x", watch={"a": "sensor.x"}))
        self.assertTrue(policy.decide("home_display", "guest", "home_device_call", {"action": "screen_draw", "args": '{"controls":{}}'}))
        self.assertTrue(policy.decide("home_display", "guest", "home_device_call", {"action": "ui_do", "args": {}}))
        self.assertIsNone(policy.decide("home_display", "p-anna", "home_device_call", {"action": "screen_draw", "args": {"controls": {"a": 1}}}))


if __name__ == "__main__":
    unittest.main()
