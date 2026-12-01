"""Common to all entities of a display."""

from __future__ import annotations

from collections.abc import Callable, Iterable

from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity import Entity

from .client import HermesHomeClient
from .const import DOMAIN


def setup(hass: HomeAssistant, entry, add, make: Callable[[HermesHomeClient, str], Iterable[Entity]]) -> None:
    """Entities for every display, those known now and those that come later."""
    client: HermesHomeClient = entry.runtime_data

    @callback
    def new(display: str) -> None:
        add(make(client, display))

    for d in client.displays:
        new(d)
    entry.async_on_unload(async_dispatcher_connect(hass, f"{DOMAIN}_{entry.entry_id}_new", new))


class HermesEntity(Entity):
    _attr_has_entity_name = True
    _attr_should_poll = False

    def __init__(self, client: HermesHomeClient, display: str, key: str) -> None:
        self.client, self.display = client, display
        self._attr_unique_id = f"{display}_{key}"
        self._attr_translation_key = key
        d, s = self.data, self.state_data
        self._attr_device_info = DeviceInfo(identifiers={(DOMAIN, display)}, name=d.get("name") or f"Hermes Home {display[:6]}", manufacturer="Hermes Home",
                                            model=s.get("model"), sw_version=s.get("app_version"), suggested_area=d.get("room") or None)

    @property
    def data(self) -> dict:
        return self.client.displays.get(self.display) or {}

    @property
    def state_data(self) -> dict:
        return self.data.get("state") or {}

    @property
    def available(self) -> bool:
        return self.client.connected and bool(self.data.get("online"))

    @callback
    def updated(self) -> None:
        self.async_write_ha_state()

    async def async_added_to_hass(self) -> None:
        self.async_on_remove(self.client.listen(self.display, self.updated))

    async def run(self, action: str, **args) -> dict:
        r = await self.client.call(self.display, action, **args)
        if "error" in r:
            raise HomeAssistantError(str(r["error"]))
        return r
