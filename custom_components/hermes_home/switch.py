"""Torch, do not disturb, Bluetooth."""

from __future__ import annotations

from typing import Any

from homeassistant.components.switch import SwitchEntity

from .entity import HermesEntity, setup

SWITCHES = (("torch", "torch", "torch_set"), ("do_not_disturb", "dnd", "dnd_set"), ("bluetooth", "bluetooth", "bluetooth_set"))


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [HermesSwitch(c, d, *x) for x in SWITCHES])


class HermesSwitch(HermesEntity, SwitchEntity):
    def __init__(self, client, display, key, field, action) -> None:
        super().__init__(client, display, key)
        self._field, self._action = field, action

    @property
    def is_on(self) -> bool | None:
        return self.state_data.get(self._field)

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self.run(self._action, on=True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self.run(self._action, on=False)
