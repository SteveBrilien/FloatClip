#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
case ${1:-} in
  inventory)
    echo "user=$(id -un) uid=$(id -u)"
    ls -la /tmp/.X11-unix 2>/dev/null || true
    ps -eo pid,user,args | grep -E '[X]org|[X]wayland|[l]ightdm' | head -30 || true
    ;;
  selftest)
    if [[ -z ${DISPLAY:-} ]]; then
      for socket in /tmp/.X11-unix/X*; do [[ -S $socket ]] || continue; export DISPLAY=":${socket##*X}"; break; done
    fi
    if [[ -z ${XAUTHORITY:-} ]]; then
      for auth in "$HOME/.Xauthority" "${XDG_RUNTIME_DIR:-/run/user/$UID}/gdm/Xauthority" /run/lightdm/root/:0; do
        if [[ -r $auth ]]; then export XAUTHORITY=$auth; break; fi
      done
    fi
    echo "display=${DISPLAY:-unset} xauthority=${XAUTHORITY:-unset}"
    test -n "${DISPLAY:-}"
    exec "$root/linux/build/runtime/bin/java" -Djava.awt.headless=false -jar "$root/linux/build/dist/floatclip-linux.jar" x11-selftest
    ;;
  *) echo 'usage: physical-x11-qa.sh inventory|selftest' >&2; exit 64;;
esac
