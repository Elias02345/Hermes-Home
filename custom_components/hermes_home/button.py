"""Press once."""

from __future__ import annotations

from homeassistant.components.button import ButtonDeviceClass, ButtonEntity
from homeassistant.const import EntityCategory

from .entity import HermesEntity, setup

BUTTONS = (("dashboard", "home", None, None), ("screen_off", "screen_off", None, None), ("clear", "screen_clear", None, None),
           ("cancel_timers", "timer_cancel", None, None), ("restart", "reboot", ButtonDeviceClass.RESTART, EntityCategory.CONFIG))


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [HermesButton(c, d, *x) for x in BUTTONS])


class HermesButton(HermesEntity, ButtonEntity):
    def __init__(self, client, display, key, action, device_class, category) -> None:
        super().__init__(client, display, key)
        self._action, self._attr_device_class, self._attr_entity_category = action, device_class, category

    async def async_press(self) -> None:
        await self.run(self._action)
