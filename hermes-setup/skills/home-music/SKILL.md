---
name: home-music
description: "Play music and video on Hermes Home displays: Amazon Music, streams, other apps."
version: 0.5.0
author: Elias Kanakidis
metadata:
  hermes:
    tags: [smart-home, music, media, amazon-music]
    related_skills: [home-display-control, home-automation, home-display-computer-use]
---

# Home music

Use what the user names. Without a name: the music app set for this display (leave `app` empty), what they used last (memory), otherwise this order:

1. **Amazon Music**, if installed and signed in on the display: `media_search {query, kind, app: "amazon music"}`. `kind`: `song`, `album`, `artist`, `playlist`; leave it out when unclear. It picks the best hit, starts it and returns `playing` and `chosen` (about 3 seconds for a song, 8 for an album). Put title and artist into `query`.
2. **Music Assistant through Home Assistant**, if a player for that room exists: works for groups of rooms (`music_assistant.play_media`).
3. **A direct stream** with `play_url` (internet radio, Jellyfin). The display plays it itself, without re-encoding.
4. **Another app** with `media_search {query, app}`: youtube, youtube music, spotify, jellyfin. Apps that allow it play in the background; if only results open, go on with `ui_do`.

## Amazon Music

- The account signed in to the app is used, with its plan: without Unlimited some songs play only shuffled or as a station. If `chosen` is right but it did not start, say that.
- Own playlists and library: `ui_do` with `{"do":"url","url":"https://music.amazon.com/my/playlists"}`, `tap` the name, `tap` "Abspielen" (Play).
- `playing` is what really runs. If it is not what was asked for, search again with title and artist, once.
- Not signed in: the user signs in on the display. Never enter the password.

## While it plays

- "Leiser/lauter": `volume_set {delta}` on the device that plays. "Stopp", "weiter", "nächstes", "zurück": `media_pause`, `media_play`, `media_next`, `media_previous`; `media_seek {seconds}`; streams from `play_url` end with `play_stop`.
- Draw a small player when music starts: title, artist, volume slider (`device: volume_set`, `field: percent`), pause and next buttons (skill `home-display-drawing`).
- Say one short sentence, then be quiet.
- Video apps keep the screen; afterwards the display returns to its dashboard by itself, or call `home`.
- Other rooms: every display is also a speaker in Home Assistant (`media_player.<name>`), see docs/HOME-ASSISTANT.md.
- Never buy a subscription or accept an offer.
