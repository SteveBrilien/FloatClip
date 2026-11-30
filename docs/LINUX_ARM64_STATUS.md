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
- First Linux desktop control surface (`floatclip-linux-desktop`): clipboard history/search with provenance, trusted device/endpoints, Hub start/stop/restart, copy-back to X11, and first P2P pairing with SAS confirmation. It uses the same encrypted state as the background Hub and can be closed without stopping sync.

## Latest verification (2026-11-30)

| Check | Result |
|---|---:|
| Direct TCP | 12 passed |
| Direct pairing | 6 passed |
| Dynamic endpoint provider | 6 passed |
| Peer registry | 11 passed |
| Hub lifecycle | 4 passed |
| Linux peer text/PNG, retry, persistence | 45 passed |
| Multi-peer fan-out and per-peer ACK | 23 passed |
| systemd service configuration | 7 passed |
| **Linux regression total** | **114 passed** |


### Real cross-network acceptance

A real Windows 10/11 workstation and the Orange Pi were on different networks. Windows had no working Tailscale service and could not reach the Orange Pi LAN address directly. Two FloatClip-specific BondProxy tunnels were created: pairing (`127.0.0.1:29123` -> Linux `24583`) and sync (`127.0.0.1:29124` -> Linux `24582`). Both selected `PATH_SELECTED=direct`, not relay.

- Windows -> Linux: `FC-WIN-LINUX-DIRECT-20261130-1853` was sent by the real Windows `NativeClipboardSync`, accepted by the Linux Hub, persisted in encrypted history, and acknowledged. Linux history reports `source=ADMINISTRATOR platform=windows`.
- Linux -> Windows: a real X11 clipboard marker `FC-LINUX-WIN-DIRECT-20261130-1900` was sampled by the Linux Hub and delivered to Windows; the Windows receiver reported `SOURCE=OrangePi/linux`.
- This is the first verified **bidirectional real-device FloatClip sync** for Linux over a cross-network BondProxy direct path.

Real-device QA also found and fixed three distribution/reconnect defects:

1. The trimmed jlink runtime lacked `jdk.crypto.ec`, so P-256 first pairing failed only in the packaged runtime. `jdk.crypto.ec` is now bundled and `RuntimeCryptoCheck` executes against the packaged runtime at build time.
2. Windows persistent Direct sessions send a file-catalog frame after HELLO; Linux had disabled catalog negotiation and therefore closed the session before clipboard frames. Linux now negotiates the capability and safely ignores catalog contents until Linux shared-file UI is implemented.
3. A half-open NAT/BondProxy TCP stream could block a newer authenticated connection for the same relation. A new authenticated idle session now supersedes the old one (active file transfers remain protected). Regression coverage exercises this replacement.

`./linux/build.sh` succeeded on aarch64. The generated runtime binary is ELF 64-bit ARM aarch64. `linux/qa/physical-x11-qa.sh selftest` also succeeded on the real host LightDM session (`DISPLAY=:0`, `/home/orangepi/.Xauthority`): text and PNG clipboard round-trips passed and the previous clipboard contents were restored.

## Next work, in priority order

1. Install the latest Android build once the vivo device is unlocked; pair Android <-> Linux and verify text/PNG in both directions.
2. Keep developing the Linux desktop client toward the FloatClip visual design, then add shared-file management and diagnostics.
3. Run sustained Windows <-> Linux reconnect/offline tests and measure clipboard latency/RTT on BondProxy Direct.
4. Enable persistent user-service autostart only after the real-device routes are finalized; validate reboot and network transitions.
5. Implement the protocol-wide origin identity / dedupe / relay-loop model in GitHub issue #5 before enabling general multi-hop forwarding.
6. Add Wayland support after X11 acceptance; relay fallback remains a separate later stage.

## Related tracking

- [Linux ARM64 + Direct-Reachable sync](ISSUE_LINUX_ARM64_DIRECT_REACHABLE_SYNC.md) / GitHub issue #4
- GitHub issue #5: immutable original source and cross-device dedupe
- GitHub issue #6: Android 11 background clipboard receive/history behavior
- GitHub issue #7: compact floating clipboard sort/search controls
