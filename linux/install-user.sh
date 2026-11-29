#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
"$root/linux/build.sh"
install -d -m 700 "$HOME/.local/lib/floatclip" "$HOME/.local/share/floatclip" "$HOME/.config/floatclip" "$HOME/.config/systemd/user" "$HOME/.local/bin"
install -m 600 "$root/linux/build/dist/floatclip-linux.jar" "$HOME/.local/lib/floatclip/floatclip-linux.jar"
install -m 700 "$root/linux/bin/floatclip-linux" "$root/linux/bin/floatclip-linux-cli" "$HOME/.local/bin/"
install -m 600 "$root/linux/systemd/floatclip-linux.service" "$HOME/.config/systemd/user/floatclip-linux.service"
if [[ ! -f "$HOME/.config/floatclip/linux.env" ]]; then
  cat > "$HOME/.config/floatclip/linux.env" <<'CFG'
FLOATCLIP_MODE=connect
FLOATCLIP_NAME=OrangePi
FLOATCLIP_ENDPOINT=127.0.0.1:24582
CFG
  chmod 600 "$HOME/.config/floatclip/linux.env"
fi
systemctl --user daemon-reload
systemctl --user enable floatclip-linux.service
printf '%s\n' 'Installed and enabled. Configure endpoint + trusted peer.key before starting the service.'
