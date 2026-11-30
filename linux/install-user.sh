#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
"$root/linux/build.sh"
install -d -m 700 "$HOME/.local/lib/floatclip" "$HOME/.local/share/floatclip" "$HOME/.config/floatclip" "$HOME/.config/systemd/user" "$HOME/.local/bin" "$HOME/.local/share/applications"
install -m 600 "$root/linux/build/dist/floatclip-linux.jar" "$HOME/.local/lib/floatclip/floatclip-linux.jar"
rm -rf "$HOME/.local/lib/floatclip/runtime"
cp -a "$root/linux/build/runtime" "$HOME/.local/lib/floatclip/runtime"
install -m 700 "$root/linux/bin/floatclip-linux" "$root/linux/bin/floatclip-linux-cli" "$root/linux/bin/floatclip-linux-service" "$root/linux/bin/floatclip-linux-desktop" "$HOME/.local/bin/"
install -m 600 "$root/linux/systemd/floatclip-linux.service" "$HOME/.config/systemd/user/floatclip-linux.service"
cat > "$HOME/.local/share/applications/floatclip.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=FloatClip
Comment=Cross-device clipboard
Exec=$HOME/.local/bin/floatclip-linux-desktop
Icon=edit-paste
Terminal=false
Categories=Utility;
StartupNotify=true
DESKTOP
chmod 600 "$HOME/.local/share/applications/floatclip.desktop"
if [[ ! -f "$HOME/.config/floatclip/linux.env" ]]; then
  cat > "$HOME/.config/floatclip/linux.env" <<'CFG'
FLOATCLIP_MODE=hub
FLOATCLIP_NAME=OrangePi
# Hub accepts already-trusted inbound sessions here.
FLOATCLIP_LISTEN_ENDPOINT=0.0.0.0:24582
# Optional per-peer BondProxy feeds: <relation>.endpoint
FLOATCLIP_ENDPOINT_DIR=
# Set only when deliberately selecting one relation instead of hub mode.
FLOATCLIP_PEER_RELATION=
FLOATCLIP_ENDPOINT=127.0.0.1:24582
CFG
  chmod 600 "$HOME/.config/floatclip/linux.env"
fi
if [[ ${FLOATCLIP_SKIP_SYSTEMD:-0} != 1 ]]; then
  systemctl --user daemon-reload
  systemctl --user enable floatclip-linux.service
  printf '%s\n' 'Installed and enabled. Add at least one trusted peer (peer-generate/peer-add) or keep a legacy peer.key before starting the service.'
else
  printf '%s\n' 'Installed files only (systemd step skipped).'
fi
