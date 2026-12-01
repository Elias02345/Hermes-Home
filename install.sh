#!/usr/bin/env bash
# Hermes Home server on a fresh Debian or Ubuntu machine (VM, bare metal): Docker, NVIDIA driver if there is a card,
# the container, start at boot. Safe to run again; also updates to a new version.
#   sudo bash install.sh [--version v0.4.0] [--bind ADDRESS] [--no-gpu] [--no-voice]
set -Eeuo pipefail
[[ ${EUID} -eq 0 ]] || { echo "[FATAL] run as root: sudo bash install.sh" >&2; exit 1; }

RELEASE="v0.4.0" BIND="" WANT_GPU=1 VOICE=on
REPO="Elias02345/Hermes-Home" DIR="/root/hermes-home"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --version) RELEASE="$2"; shift 2 ;;
    --bind) BIND="$2"; shift 2 ;;
    --no-gpu) WANT_GPU=0; shift ;;
    --no-voice) VOICE=off; shift ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
[[ "$RELEASE" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "[FATAL] bad version" >&2; exit 2; }

log()  { echo "[INFO] $*"; }
ok()   { echo "[OK] $*"; }
warn() { echo "[WARN] $*" >&2; }
fail() { echo "[FATAL] $*" >&2; exit 1; }
apt_do() {
  for n in 1 2 3; do
    DEBIAN_FRONTEND=noninteractive apt-get -o DPkg::Lock::Timeout=300 "$@" && return 0
    warn "apt-get $1 failed ($n/3)"; sleep 5
  done
  fail "apt-get $* failed"
}

. /etc/os-release
ARCH="$(dpkg --print-architecture)"
case "${ID}:${VERSION_ID:-}" in
  ubuntu:22.04 | ubuntu:24.04 | ubuntu:26.04 | debian:12 | debian:13) ok "${PRETTY_NAME} (${ARCH})" ;;
  *) warn "${PRETTY_NAME} is not tested; tested are Debian 12/13 and Ubuntu 22.04/24.04" ;;
esac
apt_do update -qq
apt_do install -y -qq ca-certificates curl gnupg pciutils >/dev/null

# ---- Docker ----
install -m 0755 -d /etc/apt/keyrings
if ! docker compose version >/dev/null 2>&1; then
  log "installing Docker"
  curl -fsSL --retry 5 "https://download.docker.com/linux/${ID}/gpg" -o /etc/apt/keyrings/docker.asc
  echo "deb [arch=${ARCH} signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/${ID} ${VERSION_CODENAME} stable" >/etc/apt/sources.list.d/docker.list
  apt_do update -qq
  apt_do install -y -qq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin >/dev/null
fi
systemctl enable --now docker >/dev/null 2>&1 || warn "docker service could not be enabled"
ok "Docker $(docker --version | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1)"

# ---- graphics card ----
GPU=0 REBOOT=0
CARD="$(lspci -nn -d 10de: 2>/dev/null | grep -E 'VGA|3D' | head -1 || true)"
if [[ -n "$CARD" && $WANT_GPU -eq 1 && "$ARCH" == amd64 ]]; then
  ID_HEX="$(grep -oE '10de:[0-9a-f]{4}' <<<"$CARD" | head -1 | cut -d: -f2)"
  log "found ${CARD#*: }"
  # Up to Volta (device ids below 1e00) only the closed kernel modules work, and driver 580 is the last branch.
  OLD=0; (( 16#$ID_HEX < 16#1e00 )) && OLD=1
  if ! nvidia-smi >/dev/null 2>&1; then
    if [[ "$ID" == ubuntu ]]; then
      SUFFIX=""; [[ $OLD -eq 0 ]] && SUFFIX="-open"
      apt_do install -y -qq "linux-headers-$(uname -r)" "nvidia-headless-580-server${SUFFIX}" nvidia-utils-580-server >/dev/null
    else
      for f in /etc/apt/sources.list.d/debian.sources /etc/apt/sources.list; do
        [[ -f $f ]] && sed -i -E 's/^(Components: main)( .*)?$/\1 contrib non-free non-free-firmware/; s/^(deb .* main)( [a-z -]*)?$/\1 contrib non-free non-free-firmware/' "$f"
      done
      apt_do update -qq
      apt_do install -y -qq "linux-headers-$(uname -r)" nvidia-kernel-dkms nvidia-smi libcuda1 >/dev/null
    fi
    printf 'blacklist nouveau\noptions nouveau modeset=0\n' >/etc/modprobe.d/blacklist-nouveau.conf
    update-initramfs -u >/dev/null 2>&1 || true
    modprobe nvidia 2>/dev/null || true
  fi
  if nvidia-smi >/dev/null 2>&1; then ok "driver $(nvidia-smi --query-gpu=driver_version --format=csv,noheader | head -1)"; else REBOOT=1; warn "the driver needs a reboot"; fi
  if ! command -v nvidia-ctk >/dev/null; then
    curl -fsSL --retry 5 https://nvidia.github.io/libnvidia-container/gpgkey | gpg --dearmor --yes -o /etc/apt/keyrings/nvidia-container.gpg
    echo "deb [signed-by=/etc/apt/keyrings/nvidia-container.gpg] https://nvidia.github.io/libnvidia-container/stable/deb/\$(ARCH) /" >/etc/apt/sources.list.d/nvidia-container.list
    apt_do update -qq
    apt_do install -y -qq nvidia-container-toolkit >/dev/null
    nvidia-ctk runtime configure --runtime=docker >/dev/null
    systemctl restart docker || true
  fi
  GPU=1
fi

# ---- server ----
mkdir -p "$DIR/data" && chmod 700 "$DIR"
cd "$DIR"
for f in docker-compose.yml docker-compose.hostnet.yml docker-compose.gpu.yml; do
  curl -fsSL --retry 5 "https://raw.githubusercontent.com/${REPO}/${RELEASE}/server/${f}" -o "$f.new" && mv "$f.new" "$f"
done
[[ -f .env ]] || { curl -fsSL --retry 5 "https://raw.githubusercontent.com/${REPO}/${RELEASE}/server/.env.example" -o .env; FRESH=1; }
chmod 600 .env
put() { if grep -q "^$1=" .env; then sed -i "s|^$1=.*|$1=$2|" .env; else echo "$1=$2" >>.env; fi; }
[[ -n "$BIND" || -z "${FRESH:-}" ]] || BIND="$(ip -4 route get 192.0.2.1 2>/dev/null | grep -oE 'src [0-9.]+' | cut -d' ' -f2)"
[[ -n "$BIND" ]] && put BIND_ADDR "$BIND"
[[ -n "${FRESH:-}" ]] && put VOICE "$VOICE"
[[ -n "$(grep -E '^VOICE_SECRET=.{32,}' .env || true)" ]] || put VOICE_SECRET "$(head -c 48 /dev/urandom | base64 | tr -d '/+=\n')"
if [[ $GPU -eq 1 ]]; then put TAG "${RELEASE}-cuda"; put COMPOSE_FILE docker-compose.yml:docker-compose.gpu.yml; put MEM_LIMIT 6g; else put TAG "$RELEASE"; fi

# Starts the stack at boot once the driver is there; later restarts are Docker's own job.
cat >/etc/systemd/system/hermes-home.service <<EOF
[Unit]
Description=Hermes Home server
After=network-online.target docker.service
Wants=network-online.target
Requires=docker.service

[Service]
Type=oneshot
RemainAfterExit=yes
WorkingDirectory=$DIR
ExecStart=/usr/bin/docker compose up -d --remove-orphans
ExecStop=/usr/bin/docker compose stop
TimeoutStartSec=1800
Restart=on-failure
RestartSec=30

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable hermes-home.service >/dev/null 2>&1 || true
log "loading the image (the -cuda image has about 5 GB)"
docker compose pull -q || warn "image not loaded yet, it will be tried again at the start"
if [[ $REBOOT -eq 0 ]]; then systemctl restart hermes-home.service || { docker compose ps; docker compose logs --tail 40; fail "start failed"; }; fi

ADDR="$(grep '^BIND_ADDR=' .env | cut -d= -f2)"
echo
ok "installed in $DIR (data only in $DIR/data)"
[[ $REBOOT -eq 1 ]] && warn "reboot now; the server starts by itself afterwards"
cat <<EOF
Web UI:      http://${ADDR}:$(grep -E '^HOST_PORT=' .env | cut -d= -f2 || echo 8657)
Setup code:  cd $DIR && docker compose exec server python main.py setup-code
Hermes host: python3 setup.py apply --server ws://${ADDR}:8657
             and the same secret: $DIR/.env VOICE_SECRET = HOMEDISPLAY_VOICE_SECRET in the Hermes .env (copy with scp, not through a chat)
First start: downloads up to 2.5 GB of models; state in the web UI under Server
EOF
