# Home Display protocol v1

JSON messages over one WebSocket. The device always dials out. `GET /health` returns `ok`.

| Direction | Message | Meaning |
|---|---|---|
| ← | `challenge {nonce, v}` | First message |
| → | `pair {key, sig, code, name, room}` | First contact. `key`: P-256 public key, DER, base64. `sig`: ECDSA-SHA256 over `home-display-v1\|` + nonce |
| → | `auth {device, sig}` | Later connections |
| ← | `welcome {device, name, room}` / `denied {reason}` | |
| → | `hello {actions}` | Device actions offered to the agent |
| → | `utterance {id, text, speaker: {id, name, level}}` | `level`: `sure`, `likely`, `unknown`. Only `sure` gets a personal identity |
| → | `stop {speaker}` | Interrupt the running turn; same `speaker` as the turn |
| ← | `state {state, outcome?}` | `thinking` / `idle` |
| ← | `delta {turn, text}` | Cumulative text so far; a new `turn` starts a new block |
| ← | `final {id, text}` | Complete answer |
| ← | `notice {text}` | Gateway status, not spoken |
| ← | `step {text}` | What the agent is doing, for the screen |
| ← → | `approval {id, text, command}` / `approval {choice}` | `once` or `deny`, by touch only |
| ← | `voice {url, ticket}` | Where the voice server is; `→ ticket` asks for a fresh one |
| ← | `renamed {name, room}` | Changed in the web UI |
| ← → | `call {id, action, args}` / `result {id, result}` | Agent uses the device |
