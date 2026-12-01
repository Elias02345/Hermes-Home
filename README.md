# Hermes Home

Turns an old Android phone into a voice assistant and smart display for [Hermes Agent](https://github.com/NousResearch/hermes-agent) and Home Assistant. Everything runs in your house: wake word and voice profiles on the phone, recognition and speech on the phone or on your own server.

| Part | What it does |
|---|---|
| **App** (`app/`) | Wake word, conversation, dashboard, ambient clock, overlay, device control. Android 12+, arm64, root optional |
| **Server** (`server/`) | Docker container: web UI to manage the displays, plus fast recognition and better speech |
| **Plugin** (`hermes-plugin/`) | Connects the displays to Hermes: pairing, streaming, tools, MCP, rights per person |
| **Setup package** (`hermes-setup/`) | A ZIP with which an existing Hermes sets everything up itself |

```
phone ──(wake word, voice profile, playback)──┐
  │  text, tools                              │ audio (optional)
  ▼                                           ▼
Hermes + plugin ──(dials out, shared secret)─► Hermes Home server ◄── browser (web UI)
```

## Start

1. Download `hermes-home-setup.zip` from [Releases](https://github.com/Elias02345/Hermes-Home/releases), give it to your Hermes and say: *"Set up Hermes Home from this package. Read START-HERE.md first."* Or run it yourself:
   ```bash
   unzip hermes-home-setup.zip && cd hermes-home-setup
   python3 setup.py check
   python3 setup.py apply --bind 192.168.1.50 --server local
   ```
2. Open the web UI (`http://192.168.1.50:8657`) and set a password with the setup code:
   ```bash
   cd ~/hermes-home && docker compose exec server python main.py setup-code
   ```
3. Install the app on the phone, click **Add display** in the web UI and scan the code.

Details: [docs/SETUP.md](docs/SETUP.md). What is tested and what is not: [docs/STATUS.md](docs/STATUS.md).

## Server without the setup package

```bash
mkdir -p /root/hermes-home/data && cd /root/hermes-home
curl -fsSLO https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/server/docker-compose.yml
curl -fsSL https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/server/.env.example -o .env
docker compose up -d
```

Image: `ghcr.io/elias02345/hermes-home` (amd64, arm64). `VOICE=off` runs the web UI alone (about 30 MB RAM), `VOICE=on` needs about 1.5 GB RAM and 1 GB disk. Everything persistent is in `data/`.

## Security

- Displays prove themselves with a P-256 key from the Android Keystore. Pairing codes work once and for five minutes.
- The web UI has one password (scrypt), a one-time setup code that only the host can read, same-site cookies and rate limits. It can manage displays; it cannot see screens, notifications or conversations, and it cannot turn a microphone on.
- The agent cannot change display settings or answer its own approvals. Guests and uncertain voices get harmless actions only, enforced in code.
- The server stores no audio, text or voice prints. Without TLS the traffic on your LAN can be read; use a reverse proxy with `https`/`wss` (for example [CloudGate](https://github.com/Elias02345/CloudGate)) for anything else. Never bind to a public address without TLS.

## Build

```bash
sh ./gradlew :app:testDebugUnitTest :app:assembleRelease      # JDK 17, Android SDK 36
docker build -t hermes-home server
python hermes-setup/build.py hermes-home-setup.zip
```

Without `keystore.properties` the APK is signed with the debug key. Pushes build and test; tags `vX.Y.Z` publish the image and a release. The app is currently in German.

## Built with

sherpa-onnx, LiteRT, OkHttp, Backdrop by Kyant, openWakeWord feature models, aiohttp, segno (Apache-2.0, MIT or BSD), Silero VAD (MIT), the "Hey Hermes" wake word model from Hermes Agent (MIT). Downloaded at run time, not part of this repository: Kroko German (CC-BY-SA), Supertonic 3 (OpenRAIL), Parakeet v3 (CC-BY-4.0), 3D-Speaker CAM++.

Not affiliated with Nous Research or Home Assistant.
