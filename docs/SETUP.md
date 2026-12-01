# Setup

## 1. Hermes and server

`hermes-home-setup.zip` contains `START-HERE.md` for your Hermes and `setup.py` for you:

```bash
python3 setup.py check                                          # look only
python3 setup.py plan  --bind 192.168.1.50 --server local       # show every step
python3 setup.py apply --bind 192.168.1.50 --server local
python3 setup.py verify
```

- The displays join the profile you chat with (`--profile default`): same memory, same conversations. Other chats keep their settings; where streaming was off, it stays off for them. `--profile home` creates a separate profile instead.
- `--bind` is the LAN address of the host for the server (unencrypted in the home network). Behind a TLS proxy use `127.0.0.1` and a `wss://` address.
- `--server local` starts the container in `~/hermes-home`. `--no-voice` runs the web UI without speech. `--server ws://HOST:8657` uses a server on another machine, see [SERVER.md](SERVER.md).
- `--home-assistant` adds [ha-mcp](https://github.com/homeassistant-ai/ha-mcp); `HASS_URL` and `HASS_TOKEN` belong in the profile's `.env`.
- Only with a separate profile: `--link-default` lets your normal assistant make announcements and control displays.
- Undo: `python3 setup.py rollback`. Pairings and models stay.
- The model is most of the waiting time. Say "switch the model to …" at a display, or choose a fast one for this profile.

## 2. Web UI

`http://HOST:8657`. First visit: setup code from the host, then your own password.

```bash
docker compose exec server python main.py setup-code
docker compose exec server python main.py reset-password
```

It shows the displays (battery, voltage, temperature, screen, what is playing), adds, renames and removes them, changes their settings, controls volume, brightness and media, restarts phones, makes announcements, updates the app, and shows state and log of the server.

**People** appear after their voice was learned at a display. Choose the chat each one continues; linked people may operate Hermes by voice.

Reverse proxy: forward WebSockets, keep the `Host` header and set `X-Forwarded-Proto`. Everything uses this one address: `/display` and `/` for displays, `/plugin` for Hermes, `/apk/…` for updates.

## 3. Phone

With a PC: USB debugging on, then `.\install.ps1` (copies models from `bench\models` if present). Without: install the APK and load the models in the app.

1. **Language and wake word**, then **rights:** "Alles per Root (Magisk) erlauben", or tap the items one by one. Does the accessibility page crash on your ROM: `.\install.ps1 -NoModels -Control`.
2. **Hermes:** scan the QR code from the web UI, or type address and code.
3. **Models:** with a voice server the small wake word model is enough; the others are the fallback.
4. **Home Assistant** and **voices** are optional. Without a learned voice everybody counts as a guest.

## Update

Server: new `TAG` in `.env`, then `docker compose pull && docker compose up -d`. Plugin and skills: run `setup.py apply` of the new package. App: install the new APK over the old one.

## Announcements from Home Assistant

`hermes home-display mcp` shows the token (with `-p NAME` for a separate profile).

```yaml
rest_command:
  hermes_home_announce:
    url: "http://127.0.0.1:8656/announce"
    method: POST
    headers: {Authorization: "Bearer TOKEN"}
    content_type: "application/json"
    payload: '{"text": "{{ text }}"}'
```

## Back up (sacred paths)

- Hermes: `<HERMES_HOME>/plugin-data/home-display/`, or below `profiles/NAME/` (paired devices, people, MCP token) and the profile's `.env`
- Server: `data/` and `.env`. `data/models` can be downloaded again.
- Own builds: `hermes-home.jks` and `keystore.properties`
- Phone: voice profiles and keys live in the Android Keystore and cannot be backed up. After a factory reset pair and enroll again.
