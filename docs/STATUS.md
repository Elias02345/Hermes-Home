# Status of 0.6.1

## Tested

- **Through the server:** 13/13 device simulation (pairing, streaming, guest rights, interrupt) over the tunnel, against Hermes 0.23.5 on Windows and Linux; separate and shared profile
- **Shared conversation:** voice continues a chat and back, new conversation followed, both at once, unlinking, guests see nothing; model switch by voice with the result read aloud (against a test chat platform, not the real Telegram)
- **Wake words:** German voices (synthetic) on the device model; bare names in the middle of a sentence do not wake; end to end in the emulator with Computer, Hey Jarvis, Jarvis
- **Recognition, German** (word errors in percent; commands by ten synthetic voices nearby / far / quiet / with another voice, and 40 real recordings of FLEURS nearby / far / quiet, simulated rooms): Kroko streaming 1 / 2 / 4 / 7 and 6 / 14 / 39; Parakeet v3 3 / 5 / 25 / 30 and 8 / 27 / 91; Whisper turbo int8 17 / 22 / 27 / 26 and 6 / 14 / 41; Canary 180M 2 / 11 / 13 / 73 and 6 / 11 / 31; German FastConformer 3 / 3 / 10 / 83 and 5 / 15 / 39; Qwen3-ASR 0.6B 10 / 9 / 13 / 51 and 8 / 22 / 63. The other languages still use Parakeet on the server
- **Home Assistant 2026.10** with the integration: set-up, wrong token, entities, commands, reconnect, new token; 26 entities of the real S9+, volume, stream, pause, announcement, torch and drawing through it
- **Drawings to touch** on the S9+: slider, switch, buttons and live values against a simulated Home Assistant; limits, foreign controls, sandbox and gentle hints
- **Amazon Music** 26.42 on the S9+ with a signed-in account: song (3 s), album in order, artist, playlist
- **Operating apps** on the S9+: steps in one call, scrolling, failing step
- **Wake words learned on the device** (emulator with injected sound, 10 synthetic voices, 5 rooms, 30 sentences of other speech with the word in the middle): after learning from synthetic voices "Computer" was heard 50 of 50 times with 0 of 30 false alarms; on the S9+ the learning took 82 to 99 s, an evening with television in the room gave no false wake. Measured on the PC first: the learned network finds the word in 100 % of distant, quiet and running speech where the text alone found 30 % and 10 %
- **Real voices:** wake word "Computer" from 381 recordings of real people (Picovoice wake-word-benchmark) in simulated rooms: learned from synthetic voices 99 / 89 / 87 % near / far / noisy, with 30 recordings of people 100 / 96 / 93 %, the text recognizer alone 100 / 99 / 35 %. Voice profiles with 40 real speakers (LibriSpeech dev-clean), six enrolled with 45 s each: certain and right 83 / 73 / 27 % near / far / quiet, never a stranger taken for one of them (with the strangers' voices of the app)
- **App updates:** foreign signature, older version, wrong file refused; the offer, download and checks work. Without root Android asks once
- **GPU image:** all CUDA libraries resolve, both GPU models load in exactly this runtime and give the right result (computed on the CPU); a card that does not work falls back with the reason
- **install.sh** in real virtual machines with Ubuntu Server 26.04 and 24.04 (GitHub Actions, every change): one line through a pipe, simulated GTX 1050 Ti, signed driver 580 for the running kernel, container toolkit, restart, fallback to the CPU, second run, doctor; **proxmox-vm.sh** against simulated Proxmox commands
- **Galaxy S9+** (Exynos 9810, Android 15, Magisk) with 0.4.0 through the server: update from 0.2.3 kept the voices and settings; pairing, device control, announcements, timers, screen, settings, German recognition on the device (0.1 s after the sentence), speech on the server; drawings (size, scripts, errors, resize, endless loop, no network); wake words also in the middle of talk, at a third of the volume; wake words Computer, Hey Jarvis, Hey Hermes played in the room and heard by the real microphone; unknown voices stay guests; silent root update over the server (10 s, microphone and device control work afterwards); hard server stop, the device's own models take over, reconnect

## Not tested yet

- Any real NVIDIA card: speed and memory on the GTX 1050 Ti are unknown
- A real Proxmox host, the first boot of the VM, systemd restart of the gateway
- The real Telegram, a real LLM, real voices and rooms, several displays at once, French and Spanish

## Known limits

- While other people talk or a television speaks without a pause, a bare wake word can be missed; "Hey ..." works better
- App texts are German and English; French and Spanish are spoken and understood, the texts then are English
- Local instant commands (timer, volume and so on) exist in German and English
- Music plays through installed apps, Home Assistant or direct streams; there is no own multi-room player yet
- In a linked conversation everybody in the room hears the answers
