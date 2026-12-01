"""Hermes Home: old phones as voice assistants and displays, in Home Assistant."""

from __future__ import annotations

from collections.abc import Callable

import voluptuous as vol
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import CONF_TOKEN, CONF_URL, Platform
from homeassistant.core import HomeAssistant, ServiceCall, SupportsResponse, callback
from homeassistant.exceptions import HomeAssistantError, ServiceValidationError
from homeassistant.helpers import config_validation as cv, device_registry as dr
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.typing import ConfigType

from .client import HermesHomeClient, base_url
from .const import DOMAIN

PLATFORMS = [Platform.BINARY_SENSOR, Platform.BUTTON, Platform.MEDIA_PLAYER, Platform.NOTIFY, Platform.NUMBER, Platform.SENSOR, Platform.SWITCH]
CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)
type HermesConfigEntry = ConfigEntry[HermesHomeClient]

_TARGET = {vol.Required("device_id"): vol.All(cv.ensure_list, [cv.string])}
SERVICES: dict[str, tuple[str, vol.Schema]] = {
    "announce": ("announce", vol.Schema({**_TARGET, vol.Required("text"): cv.string})),
    "show": ("screen_show", vol.Schema({**_TARGET, vol.Optional("title"): cv.string, vol.Optional("text"): cv.string, vol.Optional("items"): vol.All(cv.ensure_list, [cv.string]),
                                        vol.Optional("image"): cv.string, vol.Optional("url"): cv.string, vol.Optional("seconds"): vol.Coerce(int)})),
    "draw": ("screen_draw", vol.Schema({**_TARGET, vol.Required("html"): cv.string, vol.Optional("title"): cv.string, vol.Optional("width"): vol.Coerce(int),
                                        vol.Optional("height"): vol.Coerce(int), vol.Optional("seconds"): vol.Coerce(int)})),
    "clear": ("screen_clear", vol.Schema(_TARGET)),
    "timer": ("timer_set", vol.Schema({**_TARGET, vol.Required("seconds"): vol.Coerce(int), vol.Optional("label"): cv.string})),
    "cancel_timer": ("timer_cancel", vol.Schema({**_TARGET, vol.Optional("label"): cv.string})),
    "open_app": ("app_open", vol.Schema({**_TARGET, vol.Required("app"): cv.string})),
    "open_url": ("url_open", vol.Schema({**_TARGET, vol.Required("url"): cv.string})),
    "search_media": ("media_search", vol.Schema({**_TARGET, vol.Required("query"): cv.string, vol.Optional("app"): cv.string})),
}


async def async_setup(hass: HomeAssistant, config: ConfigType) -> bool:
    """Register the services once."""

    def handler(action: str) -> Callable:
        async def run(call: ServiceCall) -> dict:
            data = dict(call.data)
            out = {}
            for device_id in data.pop("device_id"):
                client, display = _display(hass, device_id)
                out[device_id] = r = await client.call(display, action, **data)
                if "error" in r:
                    raise HomeAssistantError(str(r["error"]))
            return out

        return run

    for name, (action, schema) in SERVICES.items():
        hass.services.async_register(DOMAIN, name, handler(action), schema=schema, supports_response=SupportsResponse.OPTIONAL)
    return True


def _display(hass: HomeAssistant, device_id: str) -> tuple[HermesHomeClient, str]:
    for entry in hass.config_entries.async_loaded_entries(DOMAIN):
        for device in dr.async_entries_for_config_entry(dr.async_get(hass), entry.entry_id):
            if device.id == device_id:
                return entry.runtime_data, next(i for d, i in device.identifiers if d == DOMAIN)
    raise ServiceValidationError("This is not a connected Hermes Home display.")


async def async_setup_entry(hass: HomeAssistant, entry: HermesConfigEntry) -> bool:
    client = HermesHomeClient(async_get_clientsession(hass), base_url(entry.data[CONF_URL]), entry.data[CONF_TOKEN])
    entry.runtime_data = client

    @callback
    def new(display: str) -> None:
        async_dispatcher_send(hass, f"{DOMAIN}_{entry.entry_id}_new", display)

    @callback
    def removed(display: str) -> None:
        registry = dr.async_get(hass)
        for device in dr.async_entries_for_config_entry(registry, entry.entry_id):
            if (DOMAIN, display) in device.identifiers:
                registry.async_update_device(device.id, remove_config_entry_id=entry.entry_id)

    @callback
    def auth_failed() -> None:
        entry.async_start_reauth(hass)

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    client.on_new, client.on_removed, client.on_auth_failed = new, removed, auth_failed
    entry.async_create_background_task(hass, client.run(), "hermes_home connection")
    return True


async def async_unload_entry(hass: HomeAssistant, entry: HermesConfigEntry) -> bool:
    await entry.runtime_data.stop()
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)


async def async_remove_config_entry_device(hass: HomeAssistant, entry: HermesConfigEntry, device: dr.DeviceEntry) -> bool:
    return not any(i in entry.runtime_data.displays for d, i in device.identifiers if d == DOMAIN)
