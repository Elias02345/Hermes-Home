---
name: home-music
description: "Play music and video on Hermes Home displays."
version: 0.3.0
author: Elias Kanakidis
metadata:
  hermes:
    tags: [smart-home, music, media]
    related_skills: [home-display-control, home-automation]
---

# Home music

## Order

1. **Music Assistant through Home Assistant**, if a player for that room exists: best quality, works for groups of rooms. Use the Home Assistant tools (`music_assistant.play_media`).
2. **A direct stream** with `play_url` (internet radio, Jellyfin stream). The display plays it itself, without re-encoding.
3. **An installed app** with `media_search {query, app}`: youtube, youtube music, amazon music, jellyfin, spotify. If it only opens results, choose with `ui_look` and `ui_tap`.

Use what the user names. Without a name use what they used last (memory), otherwise the order above.

## Rules

- "Leiser/lauter" during music: `volume_set {delta}` on the device that plays.
- "Stopp", "weiter", "nächstes": `media_pause`, `media_play`, `media_next`; streams started with `play_url` end with `play_stop`.
- Say one short sentence, then be quiet: the voice talks over the music.
- Video apps keep the screen; afterwards the display returns to its dashboard by itself, or call `home`.
- Never sign in anywhere or buy a subscription. If an app asks for it, tell the user.
