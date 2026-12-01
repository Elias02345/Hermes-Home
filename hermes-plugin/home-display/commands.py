"""Hermes commands by voice: the agent runs them for people who may, because nobody can type a slash on a wall.

Reading commands answer inside the turn. Changing ones run right after the spoken answer, the way the same person
would type them in a chat; Hermes applies its own checks.
"""

from __future__ import annotations

import asyncio
import json
import logging
import re

logger = logging.getLogger(__name__)

READ = {"status": "_handle_status_command", "context": "_handle_context_command", "profile": "_handle_profile_command",
        "models": "_handle_model_command", "commands": "_handle_help_command"}
# No approvals, no yolo, no restart, no update, no pause: those stay with the keyboard.
CHANGE = {"model", "reasoning", "fast", "personality", "new", "compress", "title", "resume", "bg", "goal", "undo", "retry",
          "reload-mcp", "reload-skills"}
_CLEAN = re.compile(r"[*_`#>|]|[←-⯿🌀-🫿️]")

TOOL = {
    "name": "hermes_command",
    "description": (
        "Operate Hermes itself for the person speaking, who cannot type slash commands on a voice display.\n"
        "Read now: models (all models and providers you can switch to), status, context, profile, commands.\n"
        "Change (runs right after your spoken answer, its result is read aloud): model{args: name, e.g. 'codex' or "
        "'gpt-5 --provider openai'; add --global to keep it for every chat}, reasoning{args: none|low|medium|high|xhigh}, "
        "fast{args: on|off}, personality{args: name}, new (fresh conversation), compress, title{args}, resume{args: title}, "
        "bg{args: a task to do in the background}, goal{args}, undo, retry, reload-mcp, reload-skills.\n"
        "For a model given by a spoken name call models first and pass the exact name. Ask back only if several fit. "
        "Answer in half a sentence, for example 'Ich stelle auf Codex um.'"),
    "parameters": {"type": "object", "required": ["command"], "properties": {
        "command": {"type": "string", "enum": sorted(READ) + sorted(CHANGE)}, "args": {"type": "string"}}},
}


def speakable(text: str) -> str:
    """First meaningful line of a command's reply, without decoration."""
    for line in (text or "").splitlines():
        line = re.sub(r"\s+", " ", _CLEAN.sub("", line)).strip(" :-–")
        if any(c.isalnum() for c in line):
            return line[:240]
    return ""


def _session() -> tuple[str, str, str]:
    from gateway.session_context import get_session_env
    return get_session_env("HERMES_SESSION_PLATFORM"), get_session_env("HERMES_SESSION_CHAT_ID"), get_session_env("HERMES_SESSION_USER_ID")


def run(args: dict, **_) -> str:
    from . import tools
    platform, chat, user = _session()
    a = tools.adapter()
    if platform != "home_display" or a is None or not chat:
        return json.dumps({"error": "Only for voice displays. In this chat type the slash command."})
    command = str(args.get("command", "")).strip().lstrip("/").lower()
    rest = re.sub(r"\s+", " ", str(args.get("args") or "")).strip()[:300]
    if command not in READ and command not in CHANGE:
        return json.dumps({"error": f"unknown command {command}", "commands": sorted(READ) + sorted(CHANGE)})
    if not a.may_command(user):
        return json.dumps({"error": "This person may not change Hermes. It can be allowed in the web UI under People."})
    if command in READ:
        try:
            text = asyncio.run_coroutine_threadsafe(a.read_command(chat, READ[command], "" if command == "models" else rest), a._loop).result(40)
        except Exception as e:
            return json.dumps({"error": f"{type(e).__name__}: {e}"})
        return json.dumps({"result": str(text or "")[:6000]}, ensure_ascii=False)
    a.after_turn(chat, f"/{command} {rest}".strip())
    return json.dumps({"ok": True, "note": "Runs right after your answer; its result is read aloud. Do not repeat it."})
