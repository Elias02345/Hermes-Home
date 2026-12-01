#!/usr/bin/env bash
# Checks the Hermes Home server: sudo ./doctor.sh [--repair]
set -uo pipefail
[[ ${EUID} -eq 0 ]] || { echo "[FATAL] run as root" >&2; exit 1; }
cd "$(dirname "$(readlink -f "$0")")" || exit 1
bad=0
ok()   { echo "[OK]    $*"; }
err()  { echo "[ERROR] $*"; bad=$((bad + 1)); }
note() { echo "[INFO]  $*"; }
value() { grep -E "^$1=" .env | tail -1 | cut -d= -f2-; }

if [[ "${1:-}" == --repair ]]; then
  note "repairing"
  chmod 600 .env
  systemctl enable --now docker hermes-home.service >/dev/null 2>&1
  if command -v nvidia-ctk >/dev/null && ! docker info -f '{{json .Runtimes}}' | grep -q nvidia; then nvidia-ctk runtime configure --runtime=docker >/dev/null && systemctl restart docker; fi
  docker compose pull -q
  systemctl restart hermes-home.service
  sleep 10
fi

. /etc/os-release
note "$PRETTY_NAME, kernel $(uname -r), image $(value TAG)"
if docker info >/dev/null 2>&1; then ok "Docker $(docker version -f '{{.Server.Version}}')"; else err "Docker does not run: systemctl status docker"; fi
if systemctl is-enabled -q hermes-home.service; then ok "starts at boot"; else err "does not start at boot: systemctl enable hermes-home"; fi
free="$(df --output=avail -BG . | tail -1 | tr -dc 0-9)"
if (( free >= 4 )); then ok "$free GB free"; else err "only $free GB free"; fi

state="$(docker inspect -f '{{.State.Status}}' hermes-home 2>/dev/null)"
if [[ "$state" == running ]]; then ok "container runs"; else err "container: ${state:-missing}. Try: $PWD/doctor.sh --repair"; fi
url="http://$(value BIND_ADDR):$(value HOST_PORT)"
if curl -fs -m 5 "$url/api/me" >/dev/null; then ok "web UI $url"; else err "web UI does not answer at $url"; fi
health="$(curl -s -m 5 -w ' %{http_code}' "$url/health" | tr '\n' ' ')"
case "$health" in *200) ok "speech is ready" ;; *503) note "speech is not ready yet: ${health% 503}" ;; *) err "health: $health" ;; esac
if curl -fs -m 5 "$url/health/hermes" >/dev/null; then ok "Hermes is connected"; else note "Hermes is not connected yet"; fi

card="$(lspci -nn -d 10de: 2>/dev/null | grep -E 'VGA|3D' | head -1)"
if [[ -n "$card" ]]; then
  note "card: ${card#*: }"
  if smi="$(nvidia-smi --query-gpu=name,driver_version,memory.used,memory.total --format=csv,noheader 2>&1)"; then
    ok "driver: $smi"
    if [[ "$(value COMPOSE_FILE)" == *gpu* ]]; then
      if docker exec hermes-home nvidia-smi -L >/dev/null 2>&1; then ok "the container sees the card"; else err "the container does not see the card. Try: $PWD/doctor.sh --repair"; fi
    else note "the card is not used (installed with --no-gpu?)"; fi
  else
    err "driver: $(head -1 <<<"$smi")"
    if [[ -e /sys/module/nouveau ]]; then note "nouveau is still loaded: restart the machine"; fi
    if command -v mokutil >/dev/null && mokutil --sb-state 2>/dev/null | grep -q enabled; then note "Secure Boot is on; it refuses modules that were built here"; fi
    dmesg 2>/dev/null | grep -iE 'nvrm|nvidia' | tail -3
  fi
fi
note "$(docker logs hermes-home 2>&1 | grep -E 'ready:|not be used|no CUDA' | tail -2 | sed 's/^[0-9: ,-]* //' | tr '\n' ';')"
if (( bad )); then echo "$bad problem(s)"; else echo "everything is fine"; fi
exit "$bad"
