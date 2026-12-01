"""Set up with the address of the server and a token from its web UI."""

from __future__ import annotations

from collections.abc import Mapping
from typing import Any

import voluptuous as vol
from homeassistant.config_entries import ConfigFlow, ConfigFlowResult
from homeassistant.const import CONF_TOKEN, CONF_URL
from homeassistant.helpers.aiohttp_client import async_get_clientsession

from .client import CannotConnect, InvalidAuth, base_url, check
from .const import DOMAIN


class HermesHomeFlow(ConfigFlow, domain=DOMAIN):
    VERSION = 1

    async def _try(self, url: str, token: str) -> dict[str, str]:
        try:
            await check(async_get_clientsession(self.hass), url, token)
        except InvalidAuth:
            return {"base": "invalid_auth"}
        except CannotConnect:
            return {"base": "cannot_connect"}
        return {}

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            url, token = base_url(user_input[CONF_URL]), user_input[CONF_TOKEN].strip()
            self._async_abort_entries_match({CONF_URL: url})
            if not (errors := await self._try(url, token)):
                return self.async_create_entry(title="Hermes Home", data={CONF_URL: url, CONF_TOKEN: token})
        schema = vol.Schema({vol.Required(CONF_URL): str, vol.Required(CONF_TOKEN): str})
        return self.async_show_form(step_id="user", errors=errors, data_schema=self.add_suggested_values_to_schema(schema, user_input))

    async def async_step_reauth(self, entry_data: Mapping[str, Any]) -> ConfigFlowResult:
        return await self.async_step_reauth_confirm()

    async def async_step_reauth_confirm(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            entry, token = self._get_reauth_entry(), user_input[CONF_TOKEN].strip()
            if not (errors := await self._try(entry.data[CONF_URL], token)):
                return self.async_update_reload_and_abort(entry, data_updates={CONF_TOKEN: token})
        return self.async_show_form(step_id="reauth_confirm", errors=errors, data_schema=vol.Schema({vol.Required(CONF_TOKEN): str}))
