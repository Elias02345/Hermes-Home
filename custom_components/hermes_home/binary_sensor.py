"""Yes or no."""

from __future__ import annotations

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.const import EntityCategory

from .entity import HermesEntity, setup

SENSORS = (
    ("charging", "charging", BinarySensorDeviceClass.BATTERY_CHARGING, EntityCategory.DIAGNOSTIC),
    ("plugged", "plugged", BinarySensorDeviceClass.PLUG, EntityCategory.DIAGNOSTIC),
    ("microphone", "mic", None, None),
    ("ringing", "ringing", None, None),
    ("voice_server", "voice_server", BinarySensorDeviceClass.CONNECTIVITY, EntityCategory.DIAGNOSTIC),
)


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [*(HermesBinary(c, d, *x) for x in SENSORS), HermesOnline(c, d, "online")])


class HermesBinary(HermesEntity, BinarySensorEntity):
    def __init__(self, client, display, key, field, device_class, category) -> None:
        super().__init__(client, display, key)
        self._field, self._attr_device_class, self._attr_entity_category = field, device_class, category

    @property
    def is_on(self) -> bool | None:
        return self.state_data.get(self._field)


class HermesOnline(HermesEntity, BinarySensorEntity):
    _attr_device_class = BinarySensorDeviceClass.CONNECTIVITY
    _attr_entity_category = EntityCategory.DIAGNOSTIC

    @property
    def available(self) -> bool:
        return True

    @property
    def is_on(self) -> bool:
        return self.client.connected and bool(self.data.get("online"))
