# FloatClip Linux ARM64 — current development status

Updated: 2026-11-30  
Working branch: `codex/floatclip-direct-integration-20261130`  
Target: Orange Pi AIpro / Ubuntu 22.04 aarch64 / X11 first

## What is implemented

- Headless `floatclip-linux` daemon and `floatclip-linux-cli`.
- Shared Java protocol core (`ClipboardSync`, `ShareSession`, `TransportCrypto`, `DirectTcp`) rather than a Linux-only wire protocol.
- X11 clipboard backend with text and PNG image read/write.
- Multi-peer Linux hub with up to 8 encrypted trusted relations, concurrent direct sessions, inbound listener and per-peer outbound reconnect.
- Per-peer outbox/ACK tracking and offline retry for text and PNG.
- Encrypted local state/history/peer registry, private 0700 directories and 0600 files, atomic persistence, legacy peer-key migration.
- Manual and BondProxy/E2E dynamic endpoint feeds; endpoint metadata does not grant trust.
- First pairing over reachable IP with SAS confirmation, ephemeral P-256 ECDH and AES-GCM token exchange. Pairing port 24583; authenticated sync port 24582.
- ARM64 jlink runtime bundled with the package; no system JRE is required after installation.
- User systemd service and install script; autostart uses `default.target` (the Orange Pi user manager has no active `graphical-session.target`), and the launcher retries until X11 is available. Installer enables but does not immediately start the service before credentials/configuration are ready.

## Latest verification (2026-11-30)

| Check | Result |
|---|---:|
| Direct TCP | 12 passed |
| Direct pairing | 6 passed |
| Dynamic endpoint provider | 6 passed |
| Peer registry | 10 passed |
| Hub lifecycle | 4 passed |
| Linux peer text/PNG, retry, persistence | 39 passed |
| Multi-peer fan-out and per-peer ACK | 23 passed |
| systemd service configuration | 7 passed |
| **Linux regression total** | **107 passed** |

`./linux/build.sh` succeeded on aarch64. The generated runtime binary is ELF 64-bit ARM aarch64. `linux/qa/physical-x11-qa.sh selftest` also succeeded on the real host LightDM session (`DISPLAY=:0`, `/home/orangepi/.Xauthority`): text and PNG clipboard round-trips passed and the previous clipboard contents were restored.

## Next work, in priority order

1. Pair the real vivo Android device with Linux through the new P2P flow; verify text and PNG in both directions.
2. Pair Windows and verify three-platform direct sync, reconnect and offline catch-up.
3. Enable/start the installed user service after trusted peers are provisioned; validate default.target autostart, restart and network transitions.
4. Measure actual LAN/Tailscale/BondProxy handshake and clipboard RTT with the real devices.
5. Implement the protocol-wide origin identity / dedupe / relay-loop model in GitHub issue #5. The current shared core authenticates the immediate peer; it does not yet implement general multi-hop event forwarding.
6. Add Wayland support after X11 service acceptance; relay fallback remains a separate later stage.

## Related tracking

- [Linux ARM64 + Direct-Reachable sync](ISSUE_LINUX_ARM64_DIRECT_REACHABLE_SYNC.md) / GitHub issue #4
- GitHub issue #5: immutable original source and cross-device dedupe
- GitHub issue #6: Android 11 background clipboard receive/history behavior
- GitHub issue #7: compact floating clipboard sort/search controls
