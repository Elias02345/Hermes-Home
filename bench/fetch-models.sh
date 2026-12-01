#!/usr/bin/env bash
# Laedt die Phase-0-Modelle von den offiziellen k2-fsa/openWakeWord/Hermes-Releases und prueft die GitHub-Pruefsummen.
set -Eeuo pipefail
cd "$(dirname "$0")"; mkdir -p models-dl models; export MSYS_NO_PATHCONV=1
B=https://github.com/k2-fsa/sherpa-onnx/releases/download
get() { # url sha256
  local f="models-dl/${1##*/}"
  if [[ ! -s "$f" ]] || ! echo "$2 *$f" | sha256sum -c --status; then curl -fL --retry 3 -sS -C - -o "$f" "$1" || { rm -f "$f"; curl -fL --retry 3 -sS -o "$f" "$1"; }; fi
  echo "$2 *$f" | sha256sum -c --status || { echo "[FEHLER] Pruefsumme: $f" >&2; exit 1; }
  case "$f" in
    *.tar.bz2) local d; d=$(basename "$f" .tar.bz2); 
      # Erst woanders auspacken: ein halb ausgepackter Ordner darf nie auf dem Geraet landen.
      [[ -d "models/$d" ]] || { rm -rf models-dl/tmp; mkdir models-dl/tmp; tar xjf "$f" -C models-dl/tmp; mv "models-dl/tmp/$d" models/; } ;;
    *) cp -n "$f" "models/${1##*/}" || true ;;
  esac
  echo "[OK] ${f##*/}"
}
while read -r url sum; do [[ -z "$url" || "$url" == \#* ]] || get "${url/@B/$B}" "$sum"; done < models.lock
