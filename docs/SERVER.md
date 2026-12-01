# Server: Docker, VM, Proxmox, bare metal, graphics card

The server is always the same container. The scripts only prepare the machine around it.

## Docker host

```bash
mkdir -p /root/hermes-home/data && cd /root/hermes-home
B=https://raw.githubusercontent.com/Elias02345/Hermes-Home/v0.5.0/server
curl -fsSLO $B/docker-compose.yml && curl -fsSLO $B/docker-compose.gpu.yml && curl -fsSL $B/.env.example -o .env
docker compose up -d
```

## Ubuntu Server, VM or bare metal: one line

Ubuntu Server 26.04 (also 24.04, 22.04, Debian 12 and 13), with or without an NVIDIA card:

```bash
curl -fsSL https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/install.sh | sudo bash
```

Installs Docker, finds an NVIDIA card, installs the right driver and the container toolkit, creates `/root/hermes-home` with a generated secret, starts now and at every boot, and prints address and setup code. After a fresh driver one restart is needed (`sudo reboot`); until then, and whenever the card does not work, the server runs on the CPU.

- Options: `… | sudo bash -s -- --bind 192.168.1.10 --no-gpu --no-voice --version v0.5.0`
- Update or repair: the same line again. `data/` and `.env` stay; before that a backup of both without models goes to `/root/hermes-home/backup`.
- State: `sudo /root/hermes-home/doctor.sh`, with `--repair` it also tries to fix.
- On Ubuntu the driver comes as finished modules signed by Canonical (works with Secure Boot, follows kernel updates). Docker from the snap store cannot use graphics cards and is refused.

## Proxmox VE

On the Proxmox host, as root:

```bash
curl -fsSLO https://raw.githubusercontent.com/Elias02345/Hermes-Home/v0.5.0/proxmox-vm.sh
bash proxmox-vm.sh --ssh-key ~/.ssh/id_ed25519.pub --ip 192.168.1.60/24,gw=192.168.1.1
```

Creates an Ubuntu 26.04 VM (4 cores, 6 GB RAM, 40 GB disk), passes the NVIDIA card through and lets `install.sh` run on the first boot. It changes nothing on the host: if IOMMU is off, snippets are not allowed, or the card shares its IOMMU group with something else, it says what to do and stops. `--gpu 01:00` chooses a card, `--gpu none` does without.

## Graphics card

Use the image tag ending in `-cuda` and `docker-compose.gpu.yml` (`install.sh` does both).

- **Recognition** then uses Parakeet v3 in 16 bit instead of 8 bit: faster, and much better from a distance. **Speech** uses Supertonic 3 in 32 bit.
- At the start a separate process loads both models on the card and measures. Only what is really faster there moves; if the card fails, the CPU takes over and the web UI shows why (*Server → Graphics card*). `GPU=off` switches it off.
- 4 GB of memory are enough for both models. One job runs at a time, and finished questions come before interim transcripts.

**GTX 900 and 10 series (GTX 1050 Ti and others):** driver branch 580 is the last one that supports them, with the closed kernel modules; `install.sh` picks that. The image stays on CUDA 12 with cuDNN 9.10, because newer cuDNN versions dropped these cards. 

## Connect Hermes

On the Hermes host, with the same secret as in the server's `.env`:

```bash
scp root@SERVER:/root/hermes-home/.env /root/hermes-home-server.env
python3 setup.py apply --server ws://SERVER:8657 --secret-from /root/hermes-home-server.env && rm /root/hermes-home-server.env
```

Hermes dials out to the server; no port has to be opened on the Hermes host.

## What runs where

| Job | Place |
|---|---|
| Wake word, playback, display, device control | always the phone |
| Who is speaking | the phone, if it has the model, otherwise the server |
| Recognition | the server, otherwise the phone |
| Speech | whoever is faster, otherwise the phone |
| Conversation, tools, memory | Hermes |

Every display can be set to *device* or *server* per job in the web UI. If the server is gone, phones that have the models go on alone for local commands.

## App updates

The server looks for new releases every six hours (or takes an uploaded APK) and offers them to the displays at night. With root the installation is silent, otherwise Android may ask once. A display refuses everything that is not newer or not signed like its installed app, so a hijacked server cannot install foreign software.
