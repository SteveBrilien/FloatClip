#!/usr/bin/env bash
set -euo pipefail
unit=$(cd "$(dirname "$0")" && pwd)/systemd/floatclip-linux.service
check(){ grep -Eq "$1" "$unit" || { echo "FAIL service config: $2" >&2; exit 1; }; }
check '^WantedBy=default\.target$' 'autostart must use default.target on XFCE user managers'
check '^Restart=on-failure$' 'service must recover after X11/network startup races'
check '^NoNewPrivileges=yes$' 'NoNewPrivileges hardening missing'
check '^ProtectSystem=strict$' 'ProtectSystem hardening missing'
check '^ProtectHome=read-only$' 'ProtectHome hardening missing'
check '^PrivateTmp=no$' 'real X11 socket must remain visible'
check '^ReadWritePaths=%h/\.local/share/floatclip$' 'state write scope must remain narrow'
echo 'PASS Linux systemd service config: 7 checks; default.target autostart + X11 visibility + filesystem hardening'
