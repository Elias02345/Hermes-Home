"""A display as a loudspeaker: streams, speech, and whatever app is playing."""

from __future__ import annotations

from typing import Any

from homeassistant.components import media_source
from homeassistant.components.media_player import (
    BrowseMedia,
    MediaPlayerDeviceClass,
    MediaPlayerEntity,
    MediaPlayerEntityFeature as F,
    MediaPlayerState,
    MediaType,
    async_process_play_media_url,
)
from homeassistant.core import callback
from homeassistant.util import dt as dt_util

from .entity import HermesEntity, setup


async def async_setup_entry(hass, entry, add) -> None:
    setup(hass, entry, add, lambda c, d: [HermesPlayer(c, d, "player")])


class HermesPlayer(HermesEntity, MediaPlayerEntity):
    _attr_name = None
    _attr_device_class = MediaPlayerDeviceClass.SPEAKER
    _attr_media_content_type = MediaType.MUSIC
    _attr_supported_features = (F.PLAY_MEDIA | F.MEDIA_ANNOUNCE | F.BROWSE_MEDIA | F.PLAY | F.PAUSE | F.STOP | F.NEXT_TRACK | F.PREVIOUS_TRACK | F.SEEK
                                | F.VOLUME_SET | F.VOLUME_STEP)

    def __init__(self, client, display, key) -> None:
        super().__init__(client, display, key)
        self._seen: tuple = ()
        self._refresh()

    @property
    def _media(self) -> dict:
        return self.state_data.get("media") or {}

    def _refresh(self) -> None:
        m = self._media
        key = (m.get("state"), m.get("title"), m.get("position"))
        if key != self._seen:
            self._seen = key
            self._attr_media_position_updated_at = dt_util.utcnow() if m else None
        self._attr_media_position = m.get("position")
        self._attr_media_duration = m.get("duration")
        self._attr_media_title = m.get("title") or None
        self._attr_media_artist = m.get("artist") or None
        self._attr_app_name = m.get("app") or None
        volume = self.state_data.get("volume")
        self._attr_volume_level = None if volume is None else volume / 100
        self._attr_state = {"playing": MediaPlayerState.PLAYING, "paused": MediaPlayerState.PAUSED}.get(m.get("state"), MediaPlayerState.IDLE)

    @callback
    def updated(self) -> None:
        self._refresh()
        self.async_write_ha_state()

    async def async_play_media(self, media_type: MediaType | str, media_id: str, announce: bool | None = None, **kwargs: Any) -> None:
        title = (kwargs.get("extra") or {}).get("title", "")
        if media_source.is_media_source_id(media_id):
            media_id = (await media_source.async_resolve_media(self.hass, media_id, self.entity_id)).url
        elif "://" not in media_id and not media_id.startswith("/"):
            # A name instead of an address: an installed music app looks for it. "amazon music: Queen" chooses the app.
            app, _, query = media_id.rpartition(": ")
            await self.run("media_search", query=query, app=app)
            return
        await self.run("play_url", url=async_process_play_media_url(self.hass, media_id), title=title, announce=bool(announce))

    async def async_browse_media(self, media_content_type: MediaType | str | None = None, media_content_id: str | None = None) -> BrowseMedia:
        return await media_source.async_browse_media(self.hass, media_content_id, content_filter=lambda i: i.media_content_type.startswith("audio/"))

    async def async_set_volume_level(self, volume: float) -> None:
        await self.run("volume_set", percent=round(volume * 100))

    async def async_media_play(self) -> None:
        await self.run("media_play")

    async def async_media_pause(self) -> None:
        await self.run("media_pause")

    async def async_media_stop(self) -> None:
        await self.run("play_stop" if self._media.get("app") == "stream" else "media_pause")

    async def async_media_next_track(self) -> None:
        await self.run("media_next")

    async def async_media_previous_track(self) -> None:
        await self.run("media_previous")

    async def async_media_seek(self, position: float) -> None:
        await self.run("media_seek", seconds=int(position))
