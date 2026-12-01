"""Speaks a message with the voice of the display."""

from __future__ import annotations

from homeassistant.components.notify import NotifyEntity, NotifyEntityFeature

from .entity import HermesEntity, setup


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [HermesNotify(c, d, "announcement")])


class HermesNotify(HermesEntity, NotifyEntity):
    _attr_supported_features = NotifyEntityFeature.TITLE

    async def async_send_message(self, message: str, title: str | None = None) -> None:
        await self.run("announce", text=f"{title}. {message}" if title else message)
