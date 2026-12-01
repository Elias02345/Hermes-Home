"""One conversation everywhere: a person's voice continues the same session as their chat (Telegram and others).

Hermes allows several routes on one session and serializes the turns itself (gateway/turn_lease.py); this module only
points the display's route at the session the linked chat is in right now. If anything here fails, the display keeps
its own conversation.
"""

from __future__ import annotations

import asyncio
import logging

logger = logging.getLogger(__name__)
PLATFORM = "home_display"
# Part of the chat id, so linking and unlinking never ends the chat's conversation.
LINKED = "+chat"


def chats(adapter) -> list[dict]:
    """Direct chats on other platforms that a person can be linked to, newest first."""
    store = getattr(adapter, "_session_store", None)
    if store is None:
        return []
    out: dict[str, dict] = {}
    for e in store.list_sessions():
        o = getattr(e, "origin", None)
        if o is None or o.platform.value == PLATFORM or o.chat_type != "dm" or not o.chat_id:
            continue
        key = f"{o.platform.value}:{o.chat_id}:{o.thread_id or ''}"
        at = getattr(e, "updated_at", None)
        item = {"key": key, "platform": o.platform.value, "name": o.user_name or o.chat_name or str(o.chat_id), "at": at.isoformat() if at else ""}
        if key not in out or item["at"] > out[key]["at"]:
            out[key] = item
    return sorted(out.values(), key=lambda x: x["at"], reverse=True)[:100]


def _origin(store, link: str):
    best = None
    for e in store.list_sessions():
        o = getattr(e, "origin", None)
        if o is not None and o.platform.value != PLATFORM and f"{o.platform.value}:{o.chat_id}:{o.thread_id or ''}" == link:
            if best is None or (getattr(e, "updated_at", None) or 0) > (getattr(best, "updated_at", None) or 0):
                best = e
    return best.origin if best else None


async def follow(adapter, source, link: str) -> bool:
    """Points the route of ``source`` at the linked chat's current session."""
    store = getattr(adapter, "_session_store", None)
    if store is None or not link:
        return False
    try:
        origin = await asyncio.to_thread(_origin, store, link)
        if origin is None:
            return False
        # Asked through its own route, the chat applies its reset rules and follows compressions.
        target = (await asyncio.to_thread(store.get_or_create_session, origin)).session_id
        own = await asyncio.to_thread(store.get_or_create_session, source)
        if own.session_id == target:
            return True
        moved = await asyncio.to_thread(lambda: store.switch_session(own.session_key, target, preserve_prompt_pin=False))
        if moved is None:
            return False
        runner = getattr(adapter, "gateway_runner", None)
        if runner is not None:
            # A cached agent would keep writing to the session it was built with.
            for name in ("_release_running_agent_state", "_evict_cached_agent"):
                f = getattr(runner, name, None)
                if f:
                    f(own.session_key)
        logger.info("home_display: %s continues %s", own.session_key.rsplit(":", 1)[-1], link.split(":")[0])
        return True
    except Exception as e:
        logger.warning("home_display: could not continue the linked chat: %s", e)
        return False
