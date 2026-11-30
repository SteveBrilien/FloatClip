# Issue: Linux ARM64 client + Direct-Reachable clipboard sync

## Goal

Extend FloatClip beyond Android/Windows with a first-class Linux `aarch64` client for Orange Pi-class always-on devices, and generalize LAN sync into **Direct-Reachable Sync**: whenever peers can reach each other directly at the IP layer, FloatClip should prefer peer-to-peer clipboard transfer without depending on the public cloud.

This includes:
- same Wi-Fi / Ethernet LAN;
- phone hotspot;
- routable private subnets;
- manually configured peer IPs;
- Tailscale/other overlay networks;
- automatic local discovery when available.

Cloud/relay remains fallback rather than a prerequisite.

## Linux ARM64 MVP

Target initially:
- Ubuntu 22.04 aarch64;
- Orange Pi AIpro;
- X11/XFCE first, Wayland later.

Deliver:
- `floatclip-linux` headless daemon;
- `floatclip-linux-cli`;
- systemd user service with auto-start/restart;
- text clipboard read/write;
- PNG/image clipboard transfer;
- peer discovery + known-address connection;
- persistent trusted peer identities;
- diagnostics showing path and RTT.

Clipboard backend must be abstracted so X11 is not baked into the sync core.

## Direct-Reachable transport model

Discovery and transport must be decoupled.

Each trusted peer keeps:
- stable device ID / public identity;
- display name and capabilities;
- observed/discovered/manual addresses;
- last successful direct endpoint;
- path type and RTT;
- protocol version.

Connection order:
1. reuse active direct channel;
2. try last-known successful direct endpoint;
3. probe known addresses quickly/in parallel;
4. add mDNS/UDP-discovered candidates;
5. use direct connection when reachable;
6. only then use existing relay/cloud fallback.

Discovery failure must **not** imply direct failure. This is important on campus Wi-Fi with client isolation.

Expose actual path explicitly:
- `DIRECT-LAN`
- `DIRECT-TAILSCALE`
- `RELAY`
- `OFFLINE`

## Sync semantics

Use a stable clipboard item identity, not only current clipboard contents, e.g.:
`device_id + monotonic sequence + content hash`.

Must prevent:
- A -> B -> A loops;
- duplicate fan-out in 3+ peer topologies;
- duplicate delivery over multiple transports;
- loss of intermediate items during rapid consecutive copies;
- blocking direct sync while cloud/relay is unavailable.

Support short offline catch-up using the existing history/vault model where possible.

## Security

Do not trust arbitrary LAN hosts.

Require:
- persistent device identity;
- explicit pairing/trust;
- authenticated encrypted direct transport;
- replay protection;
- device revocation;
- bounded payload sizes / resource limits.

## Orange Pi role

Orange Pi can be an always-on peer and optional history/bridge node:

Android <-> Orange Pi <-> Windows

but must never become a mandatory hub; Android <-> Windows should still connect directly when possible.

Potential optional roles:
- always-on clipboard peer;
- persistent history;
- LAN bridge;
- diagnostics node;
- future relay/hub.

## Acceptance criteria

1. Linux ARM64 daemon installs and runs as a systemd user service on Orange Pi.
2. Android, Windows and Linux ARM64 can pair as trusted peers.
3. Android -> Orange Pi text sync works in real time.
4. Orange Pi -> Windows text sync works in real time.
5. Rapid Windows -> Android multi-copy does not lose intermediate clipboard items.
6. PNG image sync works at least Windows <-> Linux for MVP.
7. Direct LAN sync continues with Internet disconnected.
8. Tailscale-reachable peers can use direct transport without public relay.
9. Campus Wi-Fi discovery isolation can be bypassed with known/manual peer addresses.
10. Switching direct/fallback transports does not duplicate items.
11. CLI/UI reports actual path and measured RTT.

## Performance targets

- text direct sync: target <100 ms on LAN;
- small image direct sync: target <300 ms;
- no cloud lookup on the critical path when a direct peer channel is already active;
- relay outage must not stall LAN sync.

## Implementation direction

Prefer extracting/reusing the existing Android/Windows protocol and model into a cross-platform core rather than implementing a Linux-only protocol.

Candidate reusable layers:
- item model / serialization;
- identity and pairing;
- transport abstraction;
- deduplication;
- discovery;
- persistence;
- capability negotiation.

Linux ARM64 should be the third-platform validation that FloatClip's sync core is actually cross-platform.

## Implementation status — 2026-11-30

Implemented on branch `codex/floatclip-direct-integration-20261130`:

- Protocol device identity accepts `linux` consistently in Java core, Android persistence validation and Windows persistence/protocol validation.
- `DirectTcp` provides authenticated TCP over an explicitly supplied unicast endpoint. Discovery is not on the authentication path; possession of the existing trusted relation token is still required.
- `DirectEndpoint` persists and reports route type independently from peer identity: `DIRECT-LAN`, `DIRECT-P2P`, `DIRECT-TAILSCALE`, `DIRECT-MANUAL`. `DIRECT-P2P` is the integration point for the future BondProxy/E2E punched network.
- Linux ARM64 text-peer prototype reuses the existing `ClipboardSync`, `ShareSession` and `TransportCrypto` core, with a `ClipboardBackend` abstraction and an X11 implementation.
- Linux private state uses 0700 directories, 0600 files, atomic replacement and AES-GCM for sync/history state. Pre-existing clipboard contents are not published when the daemon starts.
- User-local build/wrappers/systemd service are present; the service is enabled by the installer but deliberately not started until a trusted credential and endpoint are configured.

Verification on Orange Pi aarch64:

- Direct TCP checks: 12 passed (authenticated handshake, unknown-token rejection, timeout, literal endpoint validation, Linux identity).
- Linux peer checks: 19 passed (two-way encrypted text, no startup leak/echo, latest offline state, encrypted durable state).
- Existing Java core checks remain green: 122 share checks, 57 clipboard-sync checks, 16 transport-crypto checks, 5 discovery checks.
- Existing C# interoperability remains green: Java persistent socket peer + C#↔Java loopback restart/ACK checks and 59 C# clipboard-sync checks.

### 2026-11-30 interactive pairing + physical X11 acceptance

Implemented:

- Linux `pair-connect` and `pair-listen` commands perform first pairing over reachable IP on TCP 24583.
- Both ends verify the same short authentication string (SAS) before accepting the relation.
- Pairing uses ephemeral P-256 ECDH + AES-GCM; the resulting relation token is saved in the encrypted Linux peer registry. A route never grants trust by itself.
- Android now exposes a managed P2P/reachable-IP first-pair flow from the device page; it connects to the Linux/Windows pairing listener on 24583 and remembers the authenticated endpoint for sync on 24582.
- Windows device panel has a P2P/reachable-IP entry and the matching C# pairing protocol implementation; latest Windows-host checkout/compile still needs a successful fetch of this integration branch.
- Linux regression suite: **100 checks passed** (Direct TCP 12, direct pairing 6, endpoint provider 6, peer registry 10, hub lifecycle 4, Linux peer text/PNG 39, multi-peer fan-out 23).
- `linux/build.sh` completed on Orange Pi aarch64 and produced a bundled ARM64 `jlink` runtime (`linux/build/runtime/bin/java`, ELF aarch64) plus `floatclip-linux.jar`.
- Physical host X11 acceptance passed on the actual LightDM display `:0` using `/home/orangepi/.Xauthority`: text and PNG clipboard round-trips succeeded and the prior clipboard head was restored.
- The built package was installed into the Orange Pi user's `~/.local` directories with systemd autostart intentionally disabled. The installed launcher passed X11 QA, and a transient user-systemd smoke test launched the installed hub, observed `127.0.0.1:24582` listening, and stopped it cleanly. No persistent service was enabled or left running.

Still open / not yet claimed complete:

- Complete a live first-pair + bidirectional text/PNG transfer between the real vivo Android 11 device, Windows desktop and Orange Pi Linux service.
- Install/enable/start the user service on the target Orange Pi session and verify restart/reconnect behavior after reboot and network changes.
- Verify LAN/Tailscale/BondProxy direct paths with Internet disconnected and confirm measured latency/RTT on real devices.
- Finish latest-branch WPF build and Windows C#↔Java pairing interop on the Windows host (GitHub fetch has recently hit TLS errors).
- Implement the cross-platform immutable origin/message identity and multi-hop duplicate suppression tracked in GitHub issue #5; this is a protocol-wide follow-up, not silently claimed by the current Linux hub.
- Wayland clipboard backend remains future work; current desktop acceptance target is X11/XFCE.
- Relay fallback remains intentionally separate from direct transport and is not yet wired into the Linux daemon.

### 2026-11-30 Linux clipboard milestone

- Linux X11 backend now supports both UTF-8 text and PNG clipboard images.
- Linux clipboard images reuse the existing authenticated `floatclip-clip-v1` transfer used by Android/Windows; PNG size, dimensions and SHA-256 are verified before applying.
- Latest image copied while offline is retained in-process and sent after reconnect; remote image application is marked locally to prevent echo. Pre-existing text/images still do not leak at daemon startup.
- Linux peer regression now has **29 checks** covering bidirectional text + PNG, offline latest image/text, no startup leak, no echo and encrypted durable text-sync state. Direct TCP checks remain **12/12**.
- `probe DIR IP:PORT` measures both authenticated handshake duration and an encrypted protocol PING/PONG RTT, without UDP discovery.
- The user service launcher now discovers the current user's local X11 display/Xauthority when LightDM did not import them; it never uses `xhost +`.

Remaining high-priority work: interactive pairing UX, Android/Windows endpoint UI, real host-X11 acceptance outside Bubblewrap, and optional relay fallback. Multi-peer registry, concurrent hub mode, restart-safe pending PNG retry, real encrypted PING/PONG RTT, and dynamic BondProxy/P2P endpoint feeds are now implemented.

### 2026-11-30 concurrent hub milestone

- Encrypted peer registry now supports up to **8 trusted relations**, legacy `peer.key` migration, per-peer endpoint metadata, CLI add/list/remove/set-endpoint/probe commands, and a systemd-selectable relation.
- `FLOATCLIP_MODE=hub` is now the preferred Linux service mode. One Linux device identity/core can maintain multiple authenticated DirectTcp sessions concurrently.
- Multi-peer regression covers **23 checks** for two simultaneous trusted peers, text + PNG fan-out, offline-recipient retry and per-peer ACK completion. Additional suites remain green: DirectTcp 12, endpoint provider 6, peer registry 10, hub lifecycle 4, Linux peer 39.
- Hub accepts authenticated inbound peers and independently reconnects outbound peers with bounded backoff. Removing a relation disconnects/forgets that peer without disturbing other sessions.
- `FLOATCLIP_ENDPOINT_DIR` supports per-relation BondProxy/E2E route feeds (`<relation>.endpoint`); single-peer `FLOATCLIP_ENDPOINT_FILE` remains supported. Endpoint data is routing only and never grants trust.
- Linux package now includes a compact ARM64 `jlink` Java runtime, so installed service does not depend on a system JRE/JDK.


### 2026-11-30 real cross-network bidirectional sync milestone

Windows and Orange Pi were on different networks and could not directly reach each other over LAN/Tailscale. FloatClip-specific BondProxy pairing/sync tunnels both selected the UDP Direct path. The real Windows sync engine paired with Linux and then completed bidirectional clipboard delivery:

- Windows -> Linux marker `FC-WIN-LINUX-DIRECT-20261130-1853` persisted in Linux encrypted history with Windows provenance and was ACKed.
- Linux X11 -> Windows marker `FC-LINUX-WIN-DIRECT-20261130-1900` arrived at Windows with `OrangePi/linux` provenance.

This uncovered and fixed packaged-runtime EC provider omission, persistent-session catalog negotiation mismatch, and stale same-relation session replacement after NAT/proxy reconnect. Linux regression is now 114 checks plus a packaged-runtime crypto smoke check.
