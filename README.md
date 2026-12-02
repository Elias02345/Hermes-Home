# Hermes Home

Turns old Android phones into voice assistants and smart displays for [Hermes Agent](https://github.com/NousResearch/hermes-agent) and Home Assistant. Everything runs in your house: the phones listen, know who is speaking and play; a small server in between does what weak phones cannot, on the CPU or an old graphics card such as a GTX 1050 Ti.

- **One conversation everywhere:** what you say to a display continues your Telegram (or other) chat with Hermes, and the other way round
- **Wake words:** Hermes, Jarvis, Computer, Echo, Nova and more, your own words, with or without "hey"; each display learns them and the voices of the house further, on the device
- **Hermes by voice:** "switch the model to codex", "new conversation"; the agent does it, nobody types commands
- **Draws what you ask for:** temperatures of the flat, a comparison, a plan, with sliders and buttons to go on by touch; hints and small pleasures when somebody is there
- **Home Assistant:** every display is a speaker with sensors, switches and actions ([docs/HOME-ASSISTANT.md](docs/HOME-ASSISTANT.md))
- **Music:** Amazon Music with your account, radio and streams, other apps
- **Hands on the phone:** the agent operates any app, with rights per person
- **Control center:** displays, people, settings, announcements, app updates, graphics card, all in the web UI
- **Languages:** German, English, French, Spanish for the wake word; more for speech on the server

| Part | What it does |
|---|---|
| **App** (`app/`) | Wake word, conversation, dashboard, ambient clock, overlay, device control. Android 12+, arm64, root optional |
| **Server** (`server/`) | The center between displays and Hermes: web UI, recognition and speech (CPU or NVIDIA), app updates. Docker, or a VM / bare metal with `install.sh`, Proxmox with `proxmox-vm.sh` |
| **Plugin** (`hermes-plugin/`) | Connects the displays to Hermes: pairing, streaming, tools, MCP, rights per person |
| **Integration** (`custom_components/`) | The displays in Home Assistant, for HACS |
| **Setup package** (`hermes-setup/`) | A ZIP with which an existing Hermes sets everything up itself |

```
phones ──(one address: text, tools, audio, updates)──► Hermes Home server ◄── browser (web UI)
 wake word, who speaks,                                 │ recognition, speech (CPU/GPU)
 playback, device control                               ▲
                                    Hermes + plugin ────┘ dials out, shared secret
```

## Start

On an Ubuntu Server (26.04, 24.04) or Debian, with or without an NVIDIA card:

```bash
curl -fsSL https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/install.sh | sudo bash
```

It prints the address of the web UI, the setup code and the command that connects your Hermes. Details and Proxmox: [docs/SERVER.md](docs/SERVER.md). Or let your Hermes do everything:

1. Download `hermes-home-setup.zip` from [Releases](https://github.com/Elias02345/Hermes-Home/releases), give it to your Hermes and say: *"Set up Hermes Home from this package. Read START-HERE.md first."* Or run it yourself:
   ```bash
   unzip hermes-home-setup.zip && cd hermes-home-setup
   python3 setup.py check
   python3 setup.py apply --bind 192.168.1.50 --server local      # or --server ws://VM:8657
   ```
2. Open the web UI (`http://192.168.1.50:8657`) and set a password with the setup code:
   ```bash
   cd ~/hermes-home && docker compose exec server python main.py setup-code
   ```
3. Install the app on the phone, click **Add display** in the web UI and scan the code.

Details: [docs/SETUP.md](docs/SETUP.md). VM, Proxmox, graphics card: [docs/SERVER.md](docs/SERVER.md). What is tested and what is not: [docs/STATUS.md](docs/STATUS.md).

## Server without the setup package

```bash
mkdir -p /root/hermes-home/data && cd /root/hermes-home
curl -fsSLO https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/server/docker-compose.yml
curl -fsSL https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/server/.env.example -o .env
docker compose up -d
```

Image: `ghcr.io/elias02345/hermes-home` (amd64, arm64), with `-cuda` at the end of the tag for NVIDIA cards (amd64). `VOICE=off` runs the web UI alone (about 30 MB RAM), `VOICE=on` needs about 1.5 GB RAM and 1 GB disk. Everything persistent is in `data/`.

## Security

- Displays prove themselves with a P-256 key from the Android Keystore. Pairing codes work once and for five minutes.
- The web UI has one password (scrypt), a one-time setup code that only the host can read, same-site cookies and rate limits. It can manage displays; it cannot see screens, notifications or conversations, and it cannot turn a microphone on.
- Displays install only updates signed like the app they run.
- The server carries the displays' conversation to Hermes without storing it; the plugin still authenticates each display itself. Voice commands for Hermes are limited to people you allow.
- The agent cannot change display settings or answer its own approvals. Guests and uncertain voices get harmless actions only, enforced in code.
- The server stores no audio, text or voice prints. Without TLS the traffic on your LAN can be read; use a reverse proxy with `https`/`wss` (for example [CloudGate](https://github.com/Elias02345/CloudGate)) for anything else. Never bind to a public address without TLS.

## Build

```bash
sh ./gradlew :app:testDebugUnitTest :app:assembleRelease      # JDK 17, Android SDK 36
docker build -t hermes-home server
python hermes-setup/build.py hermes-home-setup.zip
```

Without `keystore.properties` the APK is signed with the debug key. Pushes build and test; tags `vX.Y.Z` publish the images and a release.

## Built with

sherpa-onnx, LiteRT, OkHttp, Backdrop by Kyant, openWakeWord feature models, aiohttp, segno (Apache-2.0, MIT or BSD), Silero VAD (MIT), the "Hey Hermes" wake word model from Hermes Agent (MIT). The features of speech that teach the wake words what is not meant come from FLEURS (Google, CC-BY-4.0), the strangers' voices from LibriSpeech (CC-BY-4.0). Downloaded at run time, not part of this repository: Kroko German (CC-BY-SA), Supertonic 3 (OpenRAIL), Parakeet v3 (CC-BY-4.0), 3D-Speaker CAM++.

Not affiliated with Nous Research or Home Assistant.
