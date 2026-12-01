"""Brightness of the screen."""

from __future__ import annotations

from homeassistant.components.number import NumberEntity
from homeassistant.const import PERCENTAGE

from .entity import HermesEntity, setup


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [HermesBrightness(c, d, "brightness")])


class HermesBrightness(HermesEntity, NumberEntity):
    _attr_native_min_value = 1
    _attr_native_max_value = 100
    _attr_native_step = 1
    _attr_native_unit_of_measurement = PERCENTAGE

    @property
    def native_value(self) -> float | None:
        v = self.state_data.get("brightness")
        return v if v is not None and v >= 0 else None  # below zero: automatic

    async def async_set_native_value(self, value: float) -> None:
        await self.run("brightness_set", percent=int(value))
