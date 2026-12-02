#!/usr/bin/env bash
# Creates a Hermes Home VM on a Proxmox VE host: Ubuntu 26.04, graphics card passed through, everything installed by
# install.sh on the first boot. Changes nothing on the host itself; it only tells you what is missing.
#   bash proxmox-vm.sh --ssh-key ~/.ssh/id_ed25519.pub [--gpu 01:00] [--vmid 120] [--storage local-lvm] [--bridge vmbr0]
#                      [--cores 4] [--memory 6144] [--disk 40] [--ip 192.168.1.60/24,gw=192.168.1.1] [--version v0.6.1]
set -Eeuo pipefail
[[ ${EUID} -eq 0 ]] || { echo "[FATAL] run as root on the Proxmox host" >&2; exit 1; }
command -v qm >/dev/null && command -v pvesm >/dev/null || { echo "[FATAL] this is not a Proxmox VE host" >&2; exit 1; }

VERSION="v0.6.1" VMID="" NAME="hermes-home" CORES=4 MEMORY=6144 DISK=40 STORAGE="local-lvm" BRIDGE="vmbr0" GPU="" KEY="" IP="dhcp" SNIPPETS="local"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --version) VERSION="$2" ;; --vmid) VMID="$2" ;; --name) NAME="$2" ;; --cores) CORES="$2" ;; --memory) MEMORY="$2" ;; --disk) DISK="$2" ;;
    --storage) STORAGE="$2" ;; --bridge) BRIDGE="$2" ;; --gpu) GPU="$2" ;; --ssh-key) KEY="$2" ;; --ip) IP="$2" ;; --snippets) SNIPPETS="$2" ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
  shift 2
done
fail() { echo "[FATAL] $*" >&2; exit 1; }
ok()   { echo "[OK] $*"; }
[[ "$VERSION" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "bad version"
[[ -n "$KEY" && -f "$KEY" ]] || fail "--ssh-key FILE.pub is needed (the VM has no password)"
VMID="${VMID:-$(pvesh get /cluster/nextid)}"
qm status "$VMID" >/dev/null 2>&1 && fail "VM $VMID already exists"
pvesm status --storage "$STORAGE" >/dev/null 2>&1 || fail "storage $STORAGE not found (see: pvesm status)"
pvesm status --content snippets 2>/dev/null | awk 'NR>1{print $1}' | grep -qx "$SNIPPETS" || fail "storage $SNIPPETS does not allow snippets. Datacenter > Storage > $SNIPPETS > Content: add Snippets"

# ---- graphics card ----
if [[ -z "$GPU" ]]; then
  mapfile -t CARDS < <(lspci -D -nn -d 10de: | grep -E 'VGA|3D' || true)
  if [[ ${#CARDS[@]} -eq 1 ]]; then GPU="$(cut -d' ' -f1 <<<"${CARDS[0]}" | sed 's/\.[0-9]$//')"; echo "[INFO] using ${CARDS[0]}"
  elif [[ ${#CARDS[@]} -gt 1 ]]; then printf '%s\n' "${CARDS[@]}"; fail "several NVIDIA cards: choose with --gpu 01:00"
  else echo "[WARN] no NVIDIA card found, creating the VM without one"; fi
fi
if [[ -n "$GPU" && "$GPU" != none ]]; then
  [[ "$GPU" == *:*:* ]] || GPU="0000:$GPU"
  [[ -d "/sys/bus/pci/devices/${GPU}.0" ]] || fail "no PCI device $GPU"
  if [[ -z "$(ls -A /sys/kernel/iommu_groups 2>/dev/null)" ]]; then
    cat >&2 <<'EOF'
[FATAL] IOMMU is off. On this host (once, then reboot):
  1. BIOS: enable VT-d (Intel) or AMD-Vi / IOMMU (AMD)
  2. Intel only: add intel_iommu=on iommu=pt to the kernel command line
     (GRUB: /etc/default/grub, then update-grub; systemd-boot: /etc/kernel/cmdline, then proxmox-boot-tool refresh)
  3. echo -e "vfio\nvfio_iommu_type1\nvfio_pci" >> /etc/modules && update-initramfs -u -k all
EOF
    exit 1
  fi
  GROUP="$(basename "$(readlink "/sys/bus/pci/devices/${GPU}.0/iommu_group")")"
  for p in "/sys/kernel/iommu_groups/$GROUP/devices/"*; do
    d="$(basename "$p")"
    [[ "$d" == "$GPU".* || "$(cat "$p/class")" == 0x0604* ]] || fail "the card shares IOMMU group $GROUP with $d. Use another slot; passing it through would take $d from the host"
  done
  DRV="$(basename "$(readlink "/sys/bus/pci/devices/${GPU}.0/driver" 2>/dev/null)" 2>/dev/null || true)"
  if [[ "$DRV" == nvidia || "$DRV" == nouveau ]]; then
    echo "[WARN] the host uses the card with '$DRV'. If the VM does not start: echo -e 'blacklist nouveau\nblacklist nvidia' > /etc/modprobe.d/hermes-home.conf && update-initramfs -u -k all && reboot"
  fi
  ok "card $GPU, IOMMU group $GROUP"
fi

# ---- image ----
CACHE=/var/lib/vz/template/cache; mkdir -p "$CACHE"
IMG="$CACHE/resolute-server-cloudimg-amd64.img"; BASE=https://cloud-images.ubuntu.com/releases/resolute/release
SUM="$(curl -fsSL --retry 5 "$BASE/SHA256SUMS" | grep -E '[ *]ubuntu-24\.04-server-cloudimg-amd64\.img$' | cut -d' ' -f1)"
[[ ${#SUM} -eq 64 ]] || fail "checksum of the Ubuntu image not found"
if [[ ! -f "$IMG" ]] || ! echo "$SUM  $IMG" | sha256sum -c --quiet 2>/dev/null; then
  curl -fL --retry 5 -o "$IMG.part" "$BASE/ubuntu-26.04-server-cloudimg-amd64.img"
  echo "$SUM  $IMG.part" | sha256sum -c --quiet || fail "Ubuntu image: checksum mismatch"
  mv "$IMG.part" "$IMG"
fi
ok "Ubuntu 26.04 image"

SNIP_DIR="$(dirname "$(pvesm path "$SNIPPETS:snippets/x.yaml")")"; mkdir -p "$SNIP_DIR"
cat >"$SNIP_DIR/hermes-home-$VMID.yaml" <<EOF
#cloud-config
package_update: true
packages: [qemu-guest-agent, curl]
write_files:
  - path: /etc/systemd/system/hermes-home-install.service
    content: |
      [Unit]
      Description=Hermes Home installation
      After=network-online.target
      Wants=network-online.target
      ConditionPathExists=!/root/.hermes-home-installed
      [Service]
      Type=oneshot
      ExecStart=/bin/bash -c 'curl -fsSL --retry 10 https://raw.githubusercontent.com/Elias02345/Hermes-Home/$VERSION/install.sh -o /root/install.sh && bash /root/install.sh --version $VERSION && touch /root/.hermes-home-installed'
      ExecStartPost=/bin/bash -c 'lspci -d 10de: | grep -q . && ! nvidia-smi >/dev/null 2>&1 && systemctl reboot || true'
      TimeoutStartSec=3600
      Restart=on-failure
      RestartSec=60
      [Install]
      WantedBy=multi-user.target
runcmd:
  - systemctl enable --now qemu-guest-agent
  - systemctl daemon-reload
  - systemctl enable --now --no-block hermes-home-install.service
EOF

# ---- VM ----
# Secure Boot stays off (pre-enrolled-keys=0): the closed NVIDIA module for older cards is not signed.
qm create "$VMID" --name "$NAME" --ostype l26 --machine q35 --bios ovmf --cpu host --cores "$CORES" --memory "$MEMORY" --balloon 0 \
  --scsihw virtio-scsi-single --net0 "virtio,bridge=$BRIDGE" --agent enabled=1 --onboot 1 --serial0 socket --tags hermes-home
trap 'echo "[FATAL] failed; remove the unfinished VM with: qm destroy $VMID" >&2' ERR
qm set "$VMID" --efidisk0 "$STORAGE:0,efitype=4m,pre-enrolled-keys=0" >/dev/null
qm set "$VMID" --scsi0 "$STORAGE:0,import-from=$IMG,discard=on,ssd=1,iothread=1" >/dev/null
qm disk resize "$VMID" scsi0 "${DISK}G" >/dev/null
qm set "$VMID" --ide2 "$STORAGE:cloudinit" --boot order=scsi0 --ciuser ubuntu --sshkeys "$KEY" \
  --ipconfig0 "$([[ $IP == dhcp ]] && echo ip=dhcp || echo "ip=$IP")" --cicustom "vendor=$SNIPPETS:snippets/hermes-home-$VMID.yaml" >/dev/null
[[ -z "$GPU" || "$GPU" == none ]] || qm set "$VMID" --hostpci0 "$GPU,pcie=1" >/dev/null
qm start "$VMID"
trap - ERR
ok "VM $VMID ($NAME) is starting"
cat <<EOF
The installation takes 10 to 30 minutes and may reboot the VM once for the graphics driver.
Watch:       qm terminal $VMID     (or in the VM: journalctl -fu hermes-home-install)
Address:     qm guest cmd $VMID network-get-interfaces | grep '"ip-address"'
Web UI:      http://ADDRESS:8657
Setup code:  ssh ubuntu@ADDRESS "sudo sh -c 'cd /root/hermes-home && docker compose exec -T server python main.py setup-code'"
EOF
