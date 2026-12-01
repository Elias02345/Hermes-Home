# Status of 0.3.0

## Tested

- **Galaxy S9+** (Exynos 9810, Android 15, rooted), app 0.2.3: all models load on ARM; second pass 1.2 s for 3 s of speech; speech 0.56–0.67 s per second of audio at 5 steps; ambient clock, home screen, root, charge switch
- **Emulator** with a real Hermes 0.23.5 (test model instead of an LLM): pairing, streaming, barge-in, guest rights, approvals, device control, overlay, display states, restart after crash and reboot
- **Server:** 11 protocol checks, web UI and access checks (`server/test_web.py`), plugin link with mutual proof, fallback to the device when the server stops, SIGTERM, health
- **Setup package** in a Linux container: check, plan, apply, second apply, verify, pair, 13/13 device simulation, rollback, changed package, bad input; `--server local` with Docker

## Not tested yet

- App 0.3.0 and the server on the real phone; device control there (its ROM crashes on the accessibility page)
- Gateway restart through systemd, ha-mcp with a real Home Assistant, MCP from the default profile, the arm64 image on real hardware
- A real LLM, far-field microphone, wake word during music, voice recognition with several people

## Known limits

- The app is in German. "Hey Hermes" uses an English wake word model plus text matching for German pronunciation, so a small German model stays on the phone.
- Music plays through installed apps, Home Assistant or direct streams; there is no own multi-room player yet.
- One web UI account.
