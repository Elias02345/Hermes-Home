#!/usr/bin/env bash
# Hermes Home server on a fresh Ubuntu Server or Debian machine: Docker, the driver for an NVIDIA card, the container,
# start at boot. Run it again to update or repair; data/ and .env are kept.
#
#   curl -fsSL https://raw.githubusercontent.com/Elias02345/Hermes-Home/main/install.sh | sudo bash
#
# Options (after "bash -s --"): --version v0.6.1  --bind ADDRESS  --no-gpu  --no-voice
set -Eeuo pipefail

RELEASE="v0.6.1" BIND="" WANT_GPU=1 VOICE=on
REPO="Elias02345/Hermes-Home" DIR="/root/hermes-home"
BASE="${HERMES_HOME_SOURCE:-}" # another place for the files, for tests

if [[ -t 1 ]]; then G=$'\033[32m' Y=$'\033[33m' R=$'\033[31m' B=$'\033[1m' N=$'\033[0m'; else G="" Y="" R="" B="" N=""; fi
log()  { echo "[INFO] $*"; }
ok()   { echo "${G}[OK]${N} $*"; }
warn() { echo "${Y}[WARN]${N} $*" >&2; }
fail() { echo "${R}[FATAL]${N} $*" >&2; exit 1; }
trap 'echo "${R}[FATAL]${N} stopped at line $LINENO. Running the same command again continues." >&2' ERR

apt_do() {
  local n
  for n in 1 2 3; do
    DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a apt-get -o DPkg::Lock::Timeout=600 -o Dpkg::Use-Pty=0 "$@" && return 0
    warn "apt-get $1 failed ($n/3)"; sleep 5
  done
  return 1
}
add() { apt_do install -y -qq --no-install-recommends "$@" >/dev/null; }
there() { apt-cache show "$1" >/dev/null 2>&1; }
driver_works() { command -v nvidia-smi >/dev/null && nvidia-smi >/dev/null 2>&1; }
get() { curl -fsSL --retry 5 --retry-all-errors "${BASE:-https://raw.githubusercontent.com/$REPO/$RELEASE}/$1" -o "$2"; }
put() { if grep -q "^$1=" .env; then sed -i "s|^$1=.*|$1=$2|" .env; else echo "$1=$2" >>.env; fi; }
value() { grep -E "^$1=" .env | tail -1 | cut -d= -f2- || true; }

system() {
  . /etc/os-release
  ARCH="$(dpkg --print-architecture)"
  case "$ID:${VERSION_ID:-}" in
    ubuntu:26.04 | ubuntu:24.04 | ubuntu:22.04 | debian:12 | debian:13) ok "$PRETTY_NAME ($ARCH), kernel $(uname -r)" ;;
    *) warn "$PRETTY_NAME is not tested; made for Ubuntu Server 26.04, 24.04, 22.04 and Debian 12, 13" ;;
  esac
  local free
  free="$(df --output=avail -BG / | tail -1 | tr -dc 0-9)"
  (( free >= 15 )) || warn "only ${free} GB free; with a graphics card about 15 GB are needed"
  apt_do update -qq || fail "apt-get update failed"
  add ca-certificates curl gnupg pciutils iproute2 || fail "basic packages could not be installed"
}

docker_engine() {
  if [[ "$(readlink -f "$(command -v docker || echo /none)")" == *snap* ]]; then
    fail "Docker is installed as a snap, which cannot use graphics cards. Remove it if nothing else needs it (sudo snap remove docker) and run this again."
  fi
  if ! docker compose version >/dev/null 2>&1; then
    log "installing Docker"
    install -m 0755 -d /etc/apt/keyrings
    if curl -fsSL --retry 5 "https://download.docker.com/linux/$ID/gpg" -o /etc/apt/keyrings/docker.asc &&
      echo "deb [arch=$ARCH signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/$ID $VERSION_CODENAME stable" >/etc/apt/sources.list.d/docker.list &&
      apt_do update -qq && add docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin; then :; else
      warn "Docker's own packages are not available, taking those of the distribution"
      rm -f /etc/apt/sources.list.d/docker.list
      apt_do update -qq && add docker.io docker-compose-v2 || fail "Docker could not be installed"
    fi
  fi
  systemctl enable --now docker >/dev/null 2>&1 || fail "the Docker service does not start: journalctl -u docker"
  ok "Docker $(docker version -f '{{.Server.Version}}'), Compose $(docker compose version --short)"
}

# Ubuntu: modules built and signed by Canonical for the running kernel (work with Secure Boot), otherwise built here.
ubuntu_driver() {
  local open="$1" kernel flavor p follow="" packages=()
  kernel="$(uname -r)" flavor="${kernel##*-}"
  local branch="580-server$open"
  there "linux-modules-nvidia-$branch-$kernel" && packages+=("linux-modules-nvidia-$branch-$kernel")
  # The matching package that follows kernel updates.
  for p in "$flavor-hwe-${VERSION_ID}" "$flavor"; do
    if dpkg -s "linux-image-$p" >/dev/null 2>&1 && there "linux-modules-nvidia-$branch-$p"; then follow="linux-modules-nvidia-$branch-$p"; break; fi
  done
  # Virtual machines have the generic kernel without its meta package.
  [[ -n "$follow" ]] || { there "linux-modules-nvidia-$branch-$flavor" && follow="linux-modules-nvidia-$branch-$flavor"; }
  [[ ${#packages[@]} -gt 0 || -z "$follow" ]] || packages+=("$follow")
  if (( ${#packages[@]} )) && add "${packages[@]}" "nvidia-headless-no-dkms-$branch" nvidia-utils-580-server; then
    if [[ -n "$follow" ]]; then add "$follow" || warn "$follow could not be installed; after a kernel update run this again"; fi
    [[ -n "$(find "/lib/modules/$kernel" -name 'nvidia.ko*' -print -quit 2>/dev/null)" ]] && return 0
    warn "no finished module for kernel $kernel yet"
  fi
  log "building the kernel module, this takes a few minutes"
  add "linux-headers-$kernel" "nvidia-headless-$branch" nvidia-utils-580-server || return 1
  if command -v mokutil >/dev/null && mokutil --sb-state 2>/dev/null | grep -q enabled; then
    warn "Secure Boot is on: a module built here is refused until its key is enrolled (or Secure Boot is switched off)"
  fi
}

debian_driver() {
  local f
  for f in /etc/apt/sources.list.d/debian.sources /etc/apt/sources.list; do
    [[ -f $f ]] && sed -i -E 's/^(Components: main)( .*)?$/\1 contrib non-free non-free-firmware/; s/^(deb .* main)( [a-z -]*)?$/\1 contrib non-free non-free-firmware/' "$f"
  done
  apt_do update -qq && add "linux-headers-$(uname -r)" nvidia-kernel-dkms nvidia-smi libcuda1 nvidia-persistenced
}

graphics() {
  GPU=0 REBOOT=0
  local card hex open=""
  card="$(lspci -nn -d 10de: 2>/dev/null | grep -E 'VGA|3D' | head -1 || true)"
  [[ -n "$card" && $WANT_GPU -eq 1 ]] || { log "no NVIDIA card used, recognition and speech run on the CPU"; return; }
  [[ "$ARCH" == amd64 ]] || { warn "graphics cards are used on amd64 only"; return; }
  hex="$(grep -oE '10de:[0-9a-f]{4}' <<<"$card" | head -1 | cut -d: -f2)"
  ok "found ${card#*: }"
  # Up to Volta (ids below 1e00, e.g. the GTX 1050 Ti 1c82) only the closed modules work, and 580 is their last branch.
  (( 16#$hex >= 16#1e00 )) && open="-open"
  if ! driver_works; then
    log "installing NVIDIA driver 580${open}"
    if [[ "$ID" == ubuntu ]]; then ubuntu_driver "$open"; else debian_driver; fi || { warn "the driver could not be installed; the server runs on the CPU. Try again later with the same command."; return; }
    printf 'blacklist nouveau\noptions nouveau modeset=0\n' >/etc/modprobe.d/blacklist-nouveau.conf
    update-initramfs -u >/dev/null 2>&1 || true
    modprobe -r nouveau >/dev/null 2>&1 || true
    modprobe nvidia >/dev/null 2>&1 || true
  fi
  if ! command -v nvidia-ctk >/dev/null; then
    log "installing the NVIDIA container toolkit"
    install -m 0755 -d /etc/apt/keyrings
    if curl -fsSL --retry 5 https://nvidia.github.io/libnvidia-container/gpgkey | gpg --dearmor --yes -o /etc/apt/keyrings/nvidia-container.gpg &&
      echo "deb [signed-by=/etc/apt/keyrings/nvidia-container.gpg] https://nvidia.github.io/libnvidia-container/stable/deb/\$(ARCH) /" >/etc/apt/sources.list.d/nvidia-container.list &&
      apt_do update -qq && add nvidia-container-toolkit; then :; else warn "the container toolkit could not be installed; the server runs on the CPU"; return; fi
  fi
  if ! docker info -f '{{json .Runtimes}}' 2>/dev/null | grep -q nvidia; then
    nvidia-ctk runtime configure --runtime=docker >/dev/null 2>&1
    systemctl restart docker
  fi
  GPU=1
  if driver_works; then ok "driver $(nvidia-smi --query-gpu=driver_version,memory.total --format=csv,noheader | head -1)"; else REBOOT=1; fi
}

server() {
  install -d -m 700 "$DIR" "$DIR/data"
  cd "$DIR"
  local f fresh=0
  for f in docker-compose.yml docker-compose.hostnet.yml docker-compose.gpu.yml start.sh doctor.sh; do
    get "server/$f" "$f.new" || fail "server/$f could not be loaded"
    mv "$f.new" "$f"
  done
  chmod 700 start.sh doctor.sh
  if [[ ! -f .env ]]; then get server/.env.example .env || fail ".env.example could not be loaded"; fresh=1; fi
  chmod 600 .env
  if (( ! fresh )); then
    # What cannot be loaded again; the models can.
    install -d -m 700 backup
    # A database must not change while it is copied.
    docker compose stop -t 20 >/dev/null 2>&1 || true
    tar --exclude=data/models --exclude=data/apk -czf "backup/$(date +%Y%m%d-%H%M%S).tgz" .env data 2>/dev/null || warn "backup incomplete"
    find backup -name '*.tgz' -printf '%T@ %p\n' | sort -rn | tail -n +6 | cut -d' ' -f2- | xargs -r rm -f
  fi
  if [[ -z "$BIND" && $fresh -eq 1 ]]; then BIND="$(ip -4 route get 192.0.2.1 2>/dev/null | grep -oE 'src [0-9.]+' | cut -d' ' -f2 || true)"; fi
  [[ -n "$BIND" ]] && put BIND_ADDR "$BIND"
  (( fresh )) && put VOICE "$VOICE"
  # A secret the container made itself is already known to Hermes; keep it.
  if [[ ! "$(value VOICE_SECRET)" =~ ^.{32,}$ ]]; then
    if [[ -s data/secrets/voice.key ]]; then put VOICE_SECRET "$(tr -d '\n' <data/secrets/voice.key)"; else put VOICE_SECRET "$(head -c 60 /dev/urandom | base64 -w0 | tr -d '/+=')"; fi
  fi
  if (( GPU )); then
    put TAG "$RELEASE-cuda"; put MEM_LIMIT 6g
  else
    put TAG "$RELEASE"
  fi
  # Other entries (host network for tunnels) stay; only the graphics card file comes and goes.
  local files
  files="$(value COMPOSE_FILE | tr ':' '\n' | grep -v -e '^docker-compose.gpu.yml$' -e '^$' | paste -sd: - || true)"
  [[ -n "$files" ]] || files=docker-compose.yml
  (( GPU )) && files="$files:docker-compose.gpu.yml"
  if [[ "$files" == docker-compose.yml ]] && [[ -z "$(value COMPOSE_FILE)" ]]; then :; else put COMPOSE_FILE "$files"; fi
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
ExecStart=$DIR/start.sh
ExecStop=/usr/bin/docker compose stop
TimeoutStartSec=1800
Restart=on-failure
RestartSec=30

[Install]
WantedBy=multi-user.target
EOF
  systemctl daemon-reload
  systemctl enable hermes-home.service >/dev/null 2>&1
  log "loading the image ($( (( GPU )) && echo 'about 5 GB' || echo 'about 250 MB'))"
  local n
  for n in 1 2 3; do docker compose pull -q && break; warn "image not loaded ($n/3)"; sleep 10; done
  systemctl restart hermes-home.service || { docker compose logs --tail 40 || true; fail "start failed: journalctl -u hermes-home"; }
}

summary() {
  local addr port url n code=""
  addr="$(value BIND_ADDR)" port="$(value HOST_PORT)" url=""
  url="http://$addr:${port:-8657}"
  for n in $(seq 1 60); do curl -fs -m 3 "$url/api/me" >/dev/null 2>&1 && break; sleep 2; done
  curl -fs -m 3 "$url/api/me" >/dev/null 2>&1 || { docker compose logs --tail 40 || true; fail "the web UI does not answer at $url"; }
  curl -fs -m 3 "$url/api/me" | grep -q '"setup": *true' && code="$(docker compose exec -T server python main.py setup-code 2>/dev/null | tail -1 || true)"
  echo
  ok "${B}Hermes Home $RELEASE runs${N} in $DIR (data only in $DIR/data)"
  echo "  Web UI       ${B}$url${N}"
  [[ -n "$code" ]] && echo "  Setup code   ${B}$code${N}   (asked for once, then choose your own password)"
  echo "  State        sudo $DIR/doctor.sh"
  echo "  Speech       loads up to 2.5 GB of models at the first start, see the web UI under Server"
  if (( REBOOT )); then
    echo
    warn "${B}One restart is needed for the graphics card: sudo reboot${N}"
    warn "Until then the server runs on the CPU; afterwards it starts by itself with the card."
  fi
  cat <<EOF

Connect Hermes (as the user Hermes runs as):
  curl -fsSLO https://github.com/$REPO/releases/download/$RELEASE/hermes-home-setup.zip && python3 -m zipfile -e hermes-home-setup.zip .
  cd hermes-home-setup
  Hermes on this machine:  sudo install -m 600 -o "\$USER" $DIR/.env /tmp/hh.env
  Hermes elsewhere:        ssh -t USER@$addr sudo cat $DIR/.env > /tmp/hh.env && chmod 600 /tmp/hh.env
  python3 setup.py apply --server ws://$addr:${port:-8657} --secret-from /tmp/hh.env && rm /tmp/hh.env
EOF
}

main() {
  [[ ${EUID} -eq 0 ]] || fail "run as root: curl -fsSL https://raw.githubusercontent.com/$REPO/main/install.sh | sudo bash"
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --version) RELEASE="${2:-}"; shift 2 ;;
      --bind) BIND="${2:-}"; shift 2 ;;
      --no-gpu) WANT_GPU=0; shift ;;
      --no-voice) VOICE=off; shift ;;
      *) fail "unknown option $1" ;;
    esac
  done
  [[ "$RELEASE" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "bad version"
  system
  docker_engine
  graphics
  server
  summary
}

# Everything is read before anything runs, and no command can eat the rest of a script that comes through a pipe.
main "$@" </dev/null
