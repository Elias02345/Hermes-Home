# Server protocols, version 1

## Speech

One WebSocket per display at `/`. Text frames are JSON, binary frames are `kind (1 byte) | id (4 bytes, big endian) | 16 bit PCM little endian`.

Access: the Hermes plugin issues a ticket for a paired device key: `body.hmac_sha256(secret, "home-voice-v1|" + body)` with `body = base64url({"key","exp"})`.
The server sends `challenge {nonce}`, the display answers `{ticket, sig}`; `sig` is ECDSA P-256 over `home-display-v1|voice|<nonce>`.
The ticket is useless without the private key, which never leaves the Android Keystore.

| Display sends | Server answers |
|---|---|
| `stt {id, partials}`, binary kind 1 (16 kHz), `end {id}` | `partial {id,text}`, `text {id,text,ms}` |
| `embed {id}`, binary kind 1, `end {id}` | `embedding {id,vector}` |
| `tts {id,text,voice,speed,steps,lang}` | binary kind 2, `done {id,rate}` |
| `cancel {id}` | nothing |

`failed {id,error}` ends any request. `GET /health` is 200 once the models are loaded.
Nothing is stored: no audio, no text, no fingerprints.

## Hermes plugin

The plugin connects to `/plugin`. Server: `challenge {nonce}`. Plugin: `{nonce, mac, info}` with `mac = hmac_sha256(secret, "home-hub-plugin-v1|" + server nonce + "|" + plugin nonce)`. Server: `ready {mac, voice}` with `mac = hmac_sha256(secret, "home-hub-server-v1|" + plugin nonce + "|" + server nonce)`; the plugin hangs up if it is wrong.

Displays connect to `/display`; the server carries their frames to the plugin as `open {c}`, `data {c, d}`, `shut {c}` and back. It cannot sign for them: the plugin checks every display's key itself.

For its own requests the server sends `ask {id, op, args}` and gets `answer {id, result}`. Operations: `devices`, `pair {url}`, `update {device, name, room}`, `revoke {device}`, `call {device, action, args}`. The plugin decides which actions exist (`hub.py`): no screen contents, no notifications, no operating of apps.
