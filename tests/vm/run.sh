#!/usr/bin/env bash
# Boots a real Ubuntu Server in QEMU and lets install.sh work in it, with a simulated GTX 1050 Ti, including a restart.
#   tests/vm/run.sh resolute|noble IMAGE.tar      (a saved CPU image, tagged below as the CUDA one)
set -Eeuo pipefail
RELEASE="$1" IMAGE="$2"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="$(mktemp -d)"
trap 'echo "failed at line $LINENO"; tail -30 "$WORK/console.log" 2>/dev/null || true' ERR
trap 'kill $(jobs -p) 2>/dev/null || true' EXIT
VERSION="$(grep -oE 'RELEASE="v[0-9.]+' "$ROOT/install.sh" | cut -d'"' -f2)"

cd "$WORK"
curl -fsSL --retry 5 "https://cloud-images.ubuntu.com/$RELEASE/current/$RELEASE-server-cloudimg-amd64.img" -o disk.img
qemu-img resize -q disk.img 40G
ssh-keygen -q -t ed25519 -N "" -f key
cat >user-data <<EOF
#cloud-config
users: [{name: test, sudo: "ALL=(ALL) NOPASSWD:ALL", shell: /bin/bash, ssh_authorized_keys: ["$(cat key.pub)"]}]
EOF
echo "instance-id: t1" >meta-data
cloud-localds seed.img user-data meta-data

mkdir srv && cp -r "$ROOT/install.sh" "$ROOT/server" srv/ && cp "$IMAGE" srv/image.tar
python3 -m http.server 8000 --bind 127.0.0.1 --directory srv >/dev/null 2>&1 &
boot() {
  qemu-system-x86_64 -enable-kvm -cpu host -smp 3 -m 6G -nographic -serial file:console.log -monitor none \
    -drive file=disk.img,if=virtio,discard=unmap -drive file=seed.img,if=virtio,format=raw \
    -netdev user,id=n0,hostfwd=tcp:127.0.0.1:2222-:22 -device virtio-net-pci,netdev=n0 >/dev/null 2>&1 &
}
SSH=(ssh -i key -p 2222 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR -o ConnectTimeout=5 test@127.0.0.1)
vm() { "${SSH[@]}" "$@"; }
up() { for _ in $(seq 1 60); do vm true 2>/dev/null && return 0; sleep 3; done; return 1; }
check() { if eval "$2"; then echo "[OK]   $1"; else echo "[FAIL] $1"; FAILED=1; fi; }
FAILED=0

boot
up && vm "cloud-init status --wait >/dev/null; . /etc/os-release; echo \"== \$PRETTY_NAME, kernel \$(uname -r)\""

echo "== one line, with a card"
# The card is simulated where the installer looks for it; driver, module, toolkit and container are real.
vm 'printf "#!/bin/sh\necho \"01:00.0 VGA compatible controller [0300]: NVIDIA Corporation GP107 [GeForce GTX 1050 Ti] [10de:1c82] (rev a1)\"\n" | sudo tee /usr/local/bin/lspci >/dev/null; sudo chmod +x /usr/local/bin/lspci'
# The release is not published while this runs: the image is loaded under its future name.
vm 'curl -fsS http://10.0.2.2:8000/image.tar -o image.tar; sudo sed -i "s/^secure_path/#&/" /etc/sudoers; true'
vm "curl -fsSL http://10.0.2.2:8000/install.sh | sudo HERMES_HOME_SOURCE=http://10.0.2.2:8000 bash -s -- --no-gpu 2>&1" >first.log || { tail -30 first.log; }
vm "sudo docker load -qi image.tar && for t in $VERSION $VERSION-cuda; do sudo docker tag hermes-home:test ghcr.io/elias02345/hermes-home:\$t; done; rm image.tar"
vm "curl -fsSL http://10.0.2.2:8000/install.sh | sudo HERMES_HOME_SOURCE=http://10.0.2.2:8000 bash 2>&1" | tee second.log | tail -45
check "installer finished" 'grep -q "Hermes Home $VERSION runs" second.log'
check "setup code is shown" 'grep -qE "Setup code +[A-Z0-9]{4}" second.log'
check "found the card" 'grep -q "GTX 1050 Ti" second.log'
check "asks for the restart" 'grep -q "sudo reboot" second.log'
check "driver 580 for the running kernel" 'vm "modinfo -F version nvidia" | grep -q ^580'
check "closed module (Pascal)" 'vm "modinfo -F license nvidia" | grep -qi nvidia'
check "module is signed by Canonical" 'vm "modinfo -F signer nvidia" | grep -qi canonical'
vm "dpkg -l" >dpkg.log
check "follows kernel updates" 'grep -qE "ii  linux-modules-nvidia-580-server-generic(-hwe-[0-9.]+)? " dpkg.log'
check "nvidia-smi and container toolkit" 'vm "command -v nvidia-smi nvidia-ctk" | wc -l | grep -q 2'
check "runs on the CPU meanwhile" 'vm "sudo docker inspect -f {{.State.Status}} hermes-home" | grep -q running'
check "environment is private" 'vm "sudo stat -c %a /root/hermes-home/.env" | grep -q 600'
# shellcheck disable=SC2034 # used in a check below
SECRET="$(vm "sudo grep ^VOICE_SECRET= /root/hermes-home/.env")"

echo "== restart"
vm "sudo reboot" || true
sleep 15; up
for _ in $(seq 1 40); do vm "sudo docker inspect -f {{.State.Status}} hermes-home 2>/dev/null" | grep -q running && break; sleep 3; done
check "starts by itself" 'vm "sudo docker inspect -f {{.State.Status}} hermes-home" | grep -q running'
check "service is content" 'vm "systemctl is-active hermes-home" | grep -q ^active'
for _ in $(seq 1 30); do vm "curl -fs http://10.0.2.15:8657/api/me" 2>/dev/null | grep -q version && break; sleep 2; done
check "web UI answers" 'vm "curl -fs http://10.0.2.15:8657/api/me" | grep -q version'
check "nouveau stays away" '! vm "lsmod" | grep -q ^nouveau'
vm "sudo /root/hermes-home/doctor.sh" | tee doctor.log || true
check "doctor names the driver problem" 'grep -q "\[ERROR\] driver" doctor.log && grep -q "web UI http" doctor.log'

echo "== card claims to work, container cannot get it"
vm 'printf "#!/bin/sh\necho 580.178.04, 4096 MiB\n" | sudo tee /usr/local/bin/nvidia-smi >/dev/null; sudo chmod +x /usr/local/bin/nvidia-smi; sudo systemctl restart hermes-home'
sleep 5
check "falls back to the CPU" 'vm "sudo docker inspect -f {{.State.Status}} hermes-home" | grep -q running && vm "sudo journalctl -u hermes-home -b" | grep -q "using the CPU"'
vm "sudo rm /usr/local/bin/nvidia-smi"

echo "== again"
vm "curl -fsSL http://10.0.2.2:8000/install.sh | sudo HERMES_HOME_SOURCE=http://10.0.2.2:8000 bash 2>&1" >third.log || tail -30 third.log
check "second run works" 'grep -q "runs" third.log'
check "secret is kept" '[[ "$(vm "sudo grep ^VOICE_SECRET= /root/hermes-home/.env")" == "$SECRET" ]]'
check "backup exists" 'vm "sudo ls /root/hermes-home/backup" | grep -q tgz'
vm "sudo rm /usr/local/bin/lspci; curl -fsSL http://10.0.2.2:8000/install.sh | sudo HERMES_HOME_SOURCE=http://10.0.2.2:8000 bash 2>&1" >fourth.log || tail -30 fourth.log
check "without a card" 'grep -q "runs" fourth.log'
check "CPU image then" 'vm "sudo docker inspect -f {{.Config.Image}} hermes-home" | grep -q "$VERSION$"'
exit "$FAILED"
