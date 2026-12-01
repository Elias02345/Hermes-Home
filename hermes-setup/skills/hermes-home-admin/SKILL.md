---
name: hermes-home-admin
description: "Install, pair, check, update and repair Hermes Home."
version: 0.5.0
author: Elias Kanakidis
metadata:
  hermes:
    tags: [smart-home, setup, maintenance]
    related_skills: [home-display-control, home-automation]
---

# Hermes Home administration

Hermes Home turns old Android phones into voice displays. Parts: the app on the phone, the plugin `home-display` in a Hermes profile (the one the user chats with, or a separate one), and the Hermes Home server (Docker, port 8657): web UI for the displays, plus recognition and speech. The wake word and the voice profiles stay on the phone.

Everything is done with `setup.py` from the setup package. Keep the unpacked package; ask the user for the path or the ZIP if it is gone.

| Task | Command |
|---|---|
| Look, change nothing | `python3 setup.py check` |
| Show every step | `python3 setup.py plan …` |
| Install or update | `python3 setup.py apply …` (safe to repeat) |
| Verify | `python3 setup.py verify` |
| Pair a display | web UI → *Add display*, or `python3 setup.py pair` |
| List or revoke displays | web UI, or `hermes home-display list` / `revoke <id>` (with `-p NAME` for a separate profile) |
| Same conversation as a chat | web UI → *People*: choose the chat |
| Wake words, language, who computes what | web UI → display → *Settings* |
| Update the app on displays | web UI → *Server* → *App updates* (by itself at night) |
| Undo the last apply | `python3 setup.py rollback` |

## Pairing

Run `pair` only when the user stands in front of the display: the code works once and for a few minutes. Give them address and code to type in under *Einstellungen → Hermes*.

## Symptoms

| Symptom | Check |
|---|---|
| Display "nicht erreichbar" | `verify`; then bind address, firewall, Docker port 8655; phone in the same network |
| Display "abgelehnt" | Revoked or different Hermes profile: pair again |
| Answers start late | Use a fast model in this profile: `hermes -p home model` |
| "Sprachserver nicht erreichbar" | `docker compose logs` in the server folder; "loading" right after the first start is normal |
| Web UI says Hermes is not connected | `HOMEDISPLAY_VOICE_URL` and `HOMEDISPLAY_VOICE_SECRET` in the profile's `.env`, then restart the gateway |
| Web UI password forgotten | The user runs `docker compose exec server python main.py reset-password` in the server folder |
| Voice stutters | web UI → Server → Quality, a lower number |
| Guest rights although known | Voice not learned yet: *Einstellungen → Stimmen* on the display |

## Never

- Print, log or send the contents of `.env`, `voice.key`, `mcp.token` or a pairing code to anyone but the user in front of you.
- Delete `plugin-data/home-display/` of the profile (paired devices) or the `data/` folder of the server.
- Bind to `0.0.0.0` on a machine with a public address. Use a TLS reverse proxy and `wss://`.
- Weaken `platform_toolsets.home_display`: no terminal and no file tools for a microphone in a room.
- Approve requests on the display, or set the web UI password, for the user.
