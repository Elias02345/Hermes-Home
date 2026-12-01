# Status of 0.4.0

## Tested

- **Through the server:** 13/13 device simulation (pairing, streaming, guest rights, interrupt) over the tunnel, against Hermes 0.23.5 on Windows and Linux; separate and shared profile
- **Shared conversation:** voice continues a chat and back, new conversation followed, both at once, unlinking, guests see nothing; model switch by voice with the result read aloud (against a test chat platform, not the real Telegram)
- **Wake words:** German voices (synthetic) on the device model; bare names in the middle of a sentence do not wake; end to end in the emulator with Computer, Hey Jarvis, Jarvis
- **App updates:** foreign signature, older version, wrong file refused; the offer, download and checks work. Without root Android asks once
- **GPU image:** all CUDA libraries resolve, both GPU models load in exactly this runtime and give the right result (computed on the CPU); a card that does not work falls back with the reason
- **install.sh** in an Ubuntu 24.04 container with a simulated GTX 1050 Ti (driver 580 and container toolkit install); **proxmox-vm.sh** against simulated Proxmox commands
- **Galaxy S9+** with app 0.2.3 only

## Not tested yet

- Any real NVIDIA card: speed and memory on the GTX 1050 Ti are unknown
- A real Proxmox host, the first boot of the VM, systemd restart of the gateway
- Silent update with root, app 0.4.0 on the S9+, device control there
- The real Telegram, a real LLM, real voices and rooms, several displays at once, French and Spanish

## Known limits

- App texts are German and English; French and Spanish are spoken and understood, the texts then are English
- Local instant commands (timer, volume and so on) exist in German and English
- Music plays through installed apps, Home Assistant or direct streams; there is no own multi-room player yet
- In a linked conversation everybody in the room hears the answers
