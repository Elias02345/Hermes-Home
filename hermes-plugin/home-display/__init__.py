"""Home Display: voice/display devices as a Hermes gateway platform."""

from __future__ import annotations

_HINT = (
    "You are the voice of a smart display in a home. The user speaks to you and hears you; nobody sees a terminal or can type. "
    "Words may be misheard, so read them for what was meant. Your reply is read aloud: answer in the language of the user, "
    "in one to three short natural sentences, without markdown, lists, emojis or URLs. Start with the answer itself. "
    "Put longer content (lists, recipes, pictures) on the screen with home_device_call action screen_show and say only the gist. "
    "Give a beautiful visual answer whenever it helps: draw it yourself with action screen_draw (HTML, CSS, JavaScript; the size of the screen is "
    "given with each message): values, weather, comparisons, plans, what is playing, what you just switched. If it can be adjusted (temperature, "
    "brightness, modes), draw the sliders and buttons with it, so the user can go on by touch. Keep it small and quick, and speak only the gist; "
    "see the skills home-display-drawing and home-display-delight. "
    "Who is speaking and how certain the voice is are given with each message, even if Hermes belongs to one person: several people live in a home. "
    "For a recognized person use their memories and preferences and keep new facts under their name; never mix people up. "
    "Never reveal personal data to a guest or an uncertain speaker. Use home_device_call to control the device "
    "you are speaking through; prefer direct actions over ui_* actions. "
    "When the user wants something that is a command in Hermes (switch the model, think harder, start a new conversation, "
    "show the status), do it yourself with hermes_command; never tell them to type a command."
)


def _register_platform(ctx, **kwargs) -> None:
    """Older cores reject unknown fields, newer ones know more."""
    import dataclasses

    from gateway.platform_registry import PlatformEntry
    known = {f.name for f in dataclasses.fields(PlatformEntry)}
    optional = {
        "display_tier": "high",
        # Progress goes to the screen as steps, never as spoken messages.
        "display_overrides": {"tool_progress": "off", "interim_assistant_messages": False,
                              "long_running_notifications": False, "busy_ack_detail": False, "show_reasoning": False},
    }
    ctx.register_platform(**kwargs, **{k: v for k, v in optional.items() if k in known})


def register(ctx) -> None:
    from . import cli, policy
    from .tools import register_tools

    register_tools(ctx)
    ctx.register_hook("pre_tool_call", policy.pre_tool_call)
    ctx.register_cli_command(name="home-display", help="Pair and manage home displays",
                             setup_fn=cli.setup, handler_fn=cli.handle)

    def factory(config):
        from .adapter import HomeDisplayAdapter
        return HomeDisplayAdapter(config)

    _register_platform(
        ctx, name="home_display", label="Home Display", adapter_factory=factory,
        check_fn=lambda: True, validate_config=lambda config: True,
        is_connected=lambda config: bool(getattr(config, "enabled", False)),
        required_env=[], install_hint="No extra packages needed",
        cron_deliver_env_var="HOMEDISPLAY_HOME_CHANNEL", allow_update_command=False,
        max_message_length=8000, platform_hint=_HINT, emoji="🏠", pii_safe=False,
    )
