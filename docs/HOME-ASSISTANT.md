# Displays in Home Assistant

Every display becomes a device with

| | |
|---|---|
| **Speaker** (`media_player`) | plays links, radio and the media browser of Home Assistant, speech and announcements above the music, shows and controls whatever app is playing, volume, seek. A name instead of a link searches: `amazon music: Queen` |
| **Announcement** (`notify`) | speaks with the voice of the display |
| **Sensors** | voice (waiting, listening, thinking, speaking), illuminance, screen, app in front, timers, next timer, battery, battery temperature, app version |
| **Binary sensors** | connected, microphone, ringing, charging, plugged in, voice server |
| **Switches** | torch, do not disturb, Bluetooth (root) |
| **Number** | brightness |
| **Buttons** | dashboard, screen off, clear screen, cancel timers, restart (root) |
| **Actions** | `hermes_home.announce`, `show`, `draw`, `clear`, `timer`, `cancel_timer`, `open_app`, `open_url`, `search_media` |

## Setup

1. HACS → ⋮ → *Custom repositories* → `https://github.com/Elias02345/Hermes-Home`, type *Integration* → install **Hermes Home** → restart Home Assistant. (Or copy `custom_components/hermes_home` into the folder `custom_components` of your configuration.)
2. Web UI of the Hermes Home server → *Account* → *Home Assistant* → *Create token*.
3. Home Assistant → *Settings → Devices & services → Add integration* → **Hermes Home** → address of the server (`192.168.1.10:8657`) and token.

Displays that are paired later appear by themselves. Media from Home Assistant is loaded by the display, so the address of Home Assistant under *Settings → System → Network* has to be reachable for the phones.

The token opens only what is listed above: no settings, no updates, no pairing, no contents of the screen, no notifications. *New token* ends the old one; Home Assistant then asks for it.

## Sliders in drawings

Drawings of the agent can carry sliders, switches and buttons that control Home Assistant directly (skill `home-display-drawing`). For that Hermes itself needs access: `HASS_URL` (for example `http://192.168.1.10:8123`) and `HASS_TOKEN` (a long-lived token of a Home Assistant user) in the `.env` of the Hermes profile, then restart the gateway. Doors, locks, gates, alarm systems, scripts and automations are never controlled by a drawing.

## Examples

```yaml
# Doorbell: speak everywhere, show who is there in the kitchen
triggers: [{trigger: state, entity_id: binary_sensor.doorbell, to: "on"}]
actions:
  - action: notify.send_message
    target: {entity_id: [notify.kitchen_announcement, notify.hall_announcement]}
    data: {message: "Es hat geklingelt."}
  - action: hermes_home.show
    data: {device_id: 0123456789abcdef, title: "Haustür", image: "http://192.168.1.10:8123/local/door.jpg", seconds: 60}
```

```yaml
# Speech of Home Assistant on a display
actions:
  - action: tts.speak
    target: {entity_id: tts.piper}
    data: {media_player_entity_id: media_player.kitchen, message: "Die Waschmaschine ist fertig."}
```

```yaml
# A drawing with values of Home Assistant
actions:
  - action: hermes_home.draw
    data:
      device_id: 0123456789abcdef
      title: Wohnung
      seconds: 60
      html: >
        <div class="grid">
        <hh-ring value="{{ states('sensor.bad_temperatur') }}" min="10" max="30" unit="°C" label="Bad"></hh-ring>
        <hh-ring value="{{ states('sensor.kueche_temperatur') }}" min="10" max="30" unit="°C" label="Küche"></hh-ring>
        </div>
```
