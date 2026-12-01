"""Who may do what. Enforced in code, independent of what the model was told."""

from __future__ import annotations

GUEST = "guest"
PLATFORM = "home_display"
# Device actions a guest (or an uncertain voice) may trigger.
GUEST_ACTIONS = frozenset({"timer_set", "timer_cancel", "timer_list", "volume_set", "media_pause", "media_play", "media_next",
                           "media_previous", "media_seek", "media_search", "screen_show", "screen_draw", "screen_run", "screen_clear"})
GUEST_TOOLS = frozenset({"home_devices", "home_device_call", "web_search", "clarify", "tool_search", "tool_describe"})

# Short German status lines for the display while the agent works.
_LABELS = {
    "web_search": "Sucht im Internet", "web_extract": "Liest eine Webseite", "terminal": "Führt einen Befehl aus",
    "ha_call_service": "Schaltet im Smart Home", "ha_get_state": "Fragt das Smart Home", "ha_list_entities": "Fragt das Smart Home",
    "memory": "Merkt sich etwas", "session_search": "Sucht in früheren Gesprächen", "cronjob": "Plant eine Aufgabe",
    "read_file": "Liest eine Datei", "write_file": "Schreibt eine Datei", "vision_analyze": "Sieht sich ein Bild an",
    "browser_navigate": "Öffnet eine Webseite", "image_generate": "Erstellt ein Bild", "delegate_task": "Verteilt die Aufgabe",
}


def label(tool: str) -> str | None:
    if tool == "hermes_command":
        return "Stellt Hermes um"
    if tool in ("home_device_call", "home_devices", "clarify", "tool_search", "tool_describe", "tool_call"):
        return None
    if tool in _LABELS:
        return _LABELS[tool]
    if "automation" in tool:
        return "Arbeitet an einer Automation"
    if tool.startswith(("ha_", "mcp__ha", "mcp_ha")):
        return "Arbeitet im Smart Home"
    return tool.replace("mcp__", "").replace("__", " ").replace("_", " ").capitalize()[:40]


def _session() -> tuple[str, str]:
    from gateway.session_context import get_session_env
    return get_session_env("HERMES_SESSION_PLATFORM"), get_session_env("HERMES_SESSION_USER_ID")


def decide(platform: str, user_id: str, tool: str, args: dict | None) -> str | None:
    """Returns a refusal reason, or None when allowed. A home display without a known user counts as guest."""
    if platform != PLATFORM or (user_id and user_id != GUEST):
        return None
    if tool not in GUEST_TOOLS:
        return f"Guests may not use {tool}."
    action = (args or {}).get("action")
    inner = (args or {}).get("args")
    if tool == "home_device_call" and action == "screen_draw" and (isinstance(inner, str) or isinstance(inner, dict) and (inner.get("controls") or inner.get("watch"))):
        return "Guests may not draw controls or house data."
    if tool == "home_device_call" and action not in GUEST_ACTIONS:
        return f"Guests may not run the device action {action}."
    return None


def pre_tool_call(tool_name: str = "", args: dict | None = None, **_):
    platform, user = _session()
    reason = decide(platform, user, tool_name, args)
    if reason:
        return {"action": "block", "message": reason}
    if platform == PLATFORM:
        from . import tools
        text = label(tool_name)
        a = tools.adapter()
        if text and a is not None:
            from gateway.session_context import get_session_env
            a.step(get_session_env("HERMES_SESSION_CHAT_ID"), text)
    return None
