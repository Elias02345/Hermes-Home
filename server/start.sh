#!/usr/bin/env bash
# Started at boot by hermes-home.service. Without a working graphics card the server runs on the CPU instead of not at all.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"

wants="$(grep -E '^COMPOSE_FILE=' .env | cut -d= -f2- || true)"
if [[ "$wants" == *gpu* ]]; then
  # The driver may need a moment after boot; nvidia-smi also creates the device files.
  for _ in $(seq 1 15); do nvidia-smi >/dev/null 2>&1 && break; [[ -e /sys/module/nvidia ]] || break; sleep 2; done
  if nvidia-smi >/dev/null 2>&1; then
    if docker compose up -d --remove-orphans; then exit 0; fi
    echo "the container does not start with the graphics card, using the CPU" >&2
  else
    echo "the graphics card does not work (nvidia-smi), using the CPU" >&2
  fi
  COMPOSE_FILE="$(tr ':' '\n' <<<"$wants" | grep -v '^docker-compose.gpu.yml$' | paste -sd: - || true)" exec docker compose up -d --remove-orphans
fi
exec docker compose up -d --remove-orphans
