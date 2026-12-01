# Changelog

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
