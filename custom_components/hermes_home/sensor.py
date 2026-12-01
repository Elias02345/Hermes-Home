"""What a display measures and does."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from homeassistant.components.sensor import SensorDeviceClass, SensorEntity, SensorEntityDescription, SensorStateClass
from homeassistant.const import LIGHT_LUX, PERCENTAGE, EntityCategory, UnitOfTemperature

from .entity import HermesEntity, setup


@dataclass(frozen=True, kw_only=True)
class Description(SensorEntityDescription):
    value: Callable[[dict], Any]


def _lux(s: dict) -> float | None:
    v = s.get("lux")
    return None if v is None or v < 0 else v


SENSORS = (
    Description(key="voice", device_class=SensorDeviceClass.ENUM, options=["off", "loading", "idle", "listening", "thinking", "speaking"], value=lambda s: s.get("phase")),
    Description(key="illuminance", device_class=SensorDeviceClass.ILLUMINANCE, native_unit_of_measurement=LIGHT_LUX, state_class=SensorStateClass.MEASUREMENT, value=_lux),
    Description(key="battery", device_class=SensorDeviceClass.BATTERY, native_unit_of_measurement=PERCENTAGE, state_class=SensorStateClass.MEASUREMENT,
                entity_category=EntityCategory.DIAGNOSTIC, value=lambda s: s.get("battery")),
    Description(key="battery_temperature", device_class=SensorDeviceClass.TEMPERATURE, native_unit_of_measurement=UnitOfTemperature.CELSIUS,
                state_class=SensorStateClass.MEASUREMENT, entity_category=EntityCategory.DIAGNOSTIC, value=lambda s: s.get("battery_temp")),
    Description(key="screen", device_class=SensorDeviceClass.ENUM, options=["active", "ambient", "night", "black"], value=lambda s: s.get("screen")),
    Description(key="app", value=lambda s: s.get("app") or None),
    Description(key="timers", state_class=SensorStateClass.MEASUREMENT, value=lambda s: s.get("timers")),
    Description(key="next_timer", device_class=SensorDeviceClass.TIMESTAMP, value=lambda s: datetime.fromtimestamp(s["next_timer"], UTC) if s.get("next_timer") else None),
    Description(key="app_version", entity_category=EntityCategory.DIAGNOSTIC, value=lambda s: s.get("app_version")),
)


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [HermesSensor(c, d, x) for x in SENSORS])


class HermesSensor(HermesEntity, SensorEntity):
    entity_description: Description

    def __init__(self, client, display, description: Description) -> None:
        super().__init__(client, display, description.key)
        self.entity_description = description

    @property
    def native_value(self) -> Any:
        v = self.entity_description.value(self.state_data)
        return None if self.entity_description.options and v not in self.entity_description.options else v
