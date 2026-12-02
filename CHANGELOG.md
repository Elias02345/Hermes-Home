# Changelog

## 0.6.1 – 2026-12-02

- **Hermes knows who speaks**, also when it belongs to one person: name and certainty come with every spoken message, and Hermes is asked to use that person's memories and preferences and to keep new facts under their name
- **Voices:** a voice is only certain when it is clearly closer to the person than to a set of strangers' voices that comes with the app (LibriSpeech, CC-BY-4.0). Measured with 40 real speakers: no stranger was taken for somebody of the house; before, one in two hundred from across the room. Enrolling adds quiet and distant versions of the reading: from across the room 73 % instead of 52 % certain
- Measured with 381 recordings of real people saying "Computer" (Picovoice wake-word-benchmark): with noise in the room the learned wake word hears 83 to 88 %, the text alone 35 %

## 0.6.0 – 2026-12-02

- **Wake words learn on the display:** a small network on the sound features, trained on the phone in one to two minutes from synthetic voices, guided recordings (30 in six situations, each also in computed rooms and noises) and from daily use: calls that led to a command count, calls that led to nothing and rejected television count against. It proposes, a pause before the word and the text recognizer decide. It also learns how the recognizer spells the word for the people here
- **Voices learn more:** up to 60 samples per person from more and overlapping pieces and the same voice from across the room, "learn more" adds instead of replacing, and very certain recognitions in daily use add what is new (at most twelve a day). Each person gets a threshold that fits their voice
- Learning runs when nobody uses the display, at low priority, never when the battery is hot. Only sound features are kept, encrypted on the phone; recordings are thrown away at once. Both can be switched off
- The web UI shows which wake words a display has learned
- First start of the app asks (optionally) for the wake word recordings, too
- Hardening from a review: learning never blocks the microphone; unreadable voices or training data are put aside instead of being overwritten; drawings cannot steer a control to another target and treat covers whose state is unknown as doors; announcements from Home Assistant cannot leave the microphone deaf; updating keeps the host network setting and the secret the container made itself, and backs up a stopped database
- Recognition: quieter voices and television further away count less when deciding where a sentence ends; follow-ups are only taken from someone about as loud as the speaker before

## 0.5.0 – 2026-12-01

- **Home Assistant:** every display is a device with speaker (media player, announcements above the music), sensors, switches, buttons and actions; integration for HACS, access with a token of its own from the web UI
- **Drawings to touch:** sliders, switches, fields and buttons that control Home Assistant or the display within declared limits; live values; built-in look, rings, lines and bars
- **Hints and small pleasures** that wait until somebody looks, with a switch in the app and the web UI
- **Amazon Music** with the account of the app: songs, albums, artists and playlists by name
- **Operating apps:** several steps in one call, tapping by text, scrolling to a text, waiting; a fresh look at apps that change pages silently
- Skills for drawing, hints, operating apps and music
- **One line for Ubuntu Server 26.04** with an NVIDIA card: driver as signed modules, the server falls back to the CPU instead of not starting, `doctor.sh` with `--repair`, backups before updates

Coming from 0.4.0: pull the new image, run `setup.py apply` of the new package, update the app.

## 0.4.0 – 2026-12-01

- The server is the center between displays and Hermes: displays need only its address, Hermes opens no port
- Recognition and speech on NVIDIA cards (`-cuda` image), chosen by measuring at the start; made for 4 GB cards such as the GTX 1050 Ti
- `install.sh` for VMs and bare metal, `proxmox-vm.sh` for Proxmox with the card passed through
- One conversation with your chats (Telegram and others): link a person to a chat in the web UI. The setup now uses the profile you chat with; a separate profile is optional
- Hermes commands by voice (model, reasoning, new conversation and more) for people who may
- Wake words: ten presets and your own, several at once, with or without "hey"
- German and English app, German/English/French/Spanish wake word models, language per display
- Who does recognition, speech and speaker recognition is chosen by ability or set per display
- App updates over the server, silent with root; only with the same signature
- Web UI: people, graphics card, app updates, abilities, more settings
- The agent draws on the display: `screen_draw` shows HTML, CSS and JavaScript in a box that can be moved and resized and closes by itself; the agent knows the size of the screen and gets errors and overflow reported. New skill `home-display-drawing`
- Recognition: German is understood on the device by the model that measured best (about half the errors of before, far fewer with quiet voices, no waiting for the server); quiet voices are lifted; a wake word after a finished sentence works while people talk
- Fixes from the test on the Galaxy S9+: a freshly paired display reconnects after the server was cut off, announcements do not wake the display, the wake phrase of older versions is kept, and without the server the device loads its own second pass

Coming from 0.3.0: run `setup.py apply` of the new package. Displays paired with the plugin directly keep working; to use the server for everything enter its address (port 8657) in the app. A separate profile `home` stays in use if you pass `--profile home`.

## 0.3.0 – 2026-12-01

- Web UI in the server: see, add, rename, configure and remove displays, announcements, volume, brightness, media, restart, server state and log (English and German)
- The plugin dials out to the server with mutual proof; Hermes needs no further open port
- Server image `ghcr.io/elias02345/hermes-home` (was `hermes-home-voice`); service `server`, variables `TAG`, `IMAGE`, `HOST_PORT`, `VOICE=on|off`
- Setup package: `--server` (was `--voice`), `--no-voice`, English output
- App: reports more state, remote settings, notices when it was removed

Coming from 0.2.x: run `setup.py apply` again. The old container of the same folder is replaced; the models in `data/` are kept.

## 0.2.3 – 2026-12-01

- Optional voice server for recognition and speech in the home network, with fallback to the device
- Setup package with which an existing Hermes sets itself up
- Galaxy S9+: almost no CPU use when idle, charge limit checks the voltage, short commands stay German, speech quality limited to real time
- Device control can be enabled over USB (`install.ps1 -Control`)

## 0.1.0 – 2026-12-01

- First testable version: app, Hermes plugin, benchmark
